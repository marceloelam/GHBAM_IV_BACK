package br.com.iv.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Function;

import br.com.iv.dto.BiExecutivoDto;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import br.com.iv.repository.ConfiguracaoUnidadeRepository;

@ApplicationScoped
public class BiExecutivoService {
	/** Leito em uso no calculo: cadastrado, nao excluido e livre para uso; bloqueado so conta se houver paciente nele. */
	private static final String LEITO_OPERACIONAL = "COALESCE(l.excluido, false) = false AND (l.disponivel = true OR EXISTS "
			+ "(SELECT 1 FROM novointernado o WHERE o.local_idsetorlocalcenso = l.idsetorlocalcenso AND o.alta = false))";

	/** Saida de paciente de verdade: '-' e movimentacao desfeita e LEITO BLOQUEADO nao e paciente. */
	private static final String SAIDA_VALIDA = "COALESCE(TRIM(n.motivosaida), '') NOT IN ('-', 'LEITO BLOQUEADO')";

	/** Internacao em aberto tambem fica com motivo '-': o filtro de saida so vale para a encerrada. */
	private static final String ADMISSAO_VALIDA = "(n.alta = false OR " + SAIDA_VALIDA + ")";

	/** Laboratorio (SIGTAP 0202) pedido e nao concluido, sem resultado no BAM. registro.temlabo quase nunca e marcado. */
	private static final String LAB_PENDENTE = "EXISTS (SELECT 1 FROM pedidomedico2 pm WHERE pm.bam = b.idbam "
			+ "AND pm.efetuado = false AND TRIM(pm.cod) LIKE '0202%') "
			+ "AND NOT EXISTS (SELECT 1 FROM pedidoresultadolaboratorio pr WHERE pr.bam = b.idbam)";

	// Retorno = novo BAM de 2 a 72 horas depois do anterior, na mesma unidade. Antes contava qualquer segunda passagem,
	// e o numero crescia so por aumentar o periodo. Menos de 2 h e BAM refeito ou troca de setor; ambulatorio e consulta
	// marcada. Le 3 dias antes do inicio para nao perder o retorno dos primeiros dias.
	static final String CTE_RETORNO = "WITH passagens AS (SELECT b.idbam, b.paciente_idpaciente AS idpaciente, "
			+ "CAST(b.data AS DATE) AS dia, CAST(b.data AS DATE) + CAST(b.hora AS TIME) AS entrada "
			+ "FROM bam b LEFT JOIN registro r ON r.idregistro = b.registro_idregistro "
			+ "WHERE b.unidade = :unidade AND b.data BETWEEN CAST(:inicio AS DATE) - 3 AND :fim "
			+ "AND b.hora ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$' AND " + TemposPaService.SQL_FORA_AMBULATORIO + "), "
			+ "sequencia AS (SELECT p.*, entrada - LAG(entrada) OVER (PARTITION BY idpaciente ORDER BY entrada, idbam) AS intervalo, "
			+ "LAG(idbam) OVER (PARTITION BY idpaciente ORDER BY entrada, idbam) AS bam_anterior FROM passagens p), "
			+ "periodo AS (SELECT s.*, (intervalo >= INTERVAL '2 hours' AND intervalo <= INTERVAL '72 hours') AS retorno "
			+ "FROM sequencia s WHERE dia >= :inicio) ";

	static final String SQL_TAXA_RETORNO = CTE_RETORNO + "SELECT CASE WHEN COUNT(*) = 0 THEN NULL "
			+ "ELSE ROUND(COUNT(DISTINCT idpaciente) FILTER (WHERE retorno) * 100.0 / COUNT(DISTINCT idpaciente), 2) END FROM periodo";

	@Inject
	EntityManager entityManager;
	@Inject
	TemposPaService temposPaService;
	@Inject
	ConfiguracaoUnidadeRepository configuracaoUnidadeRepository;

	public Map<String, Object> montarPainelMunicipal(LocalDate inicio, LocalDate fim, String unidadeUsuario) {
		Set<String> permitidas = unidadesDoMunicipio(unidadeUsuario);
		String municipio = configuracaoUnidadeRepository.buscarMunicipioPorSigla(unidadeUsuario);
		List<Map<String, Object>> unidades = filtrarPorUnidade(agregadosPorUnidade(inicio, fim), permitidas);
		Map<String, Object> painel = new LinkedHashMap<>();
		painel.put("inicio", inicio.toString());
		painel.put("fim", fim.toString());
		painel.put("municipio", municipio == null || municipio.isBlank() ? unidadeUsuario : municipio);
		painel.put("unidades", unidades);
		painel.put("especialidades", filtrarPorUnidade(demandaPorEspecialidade(inicio, fim), permitidas));
		painel.put("territorios", filtrarPorUnidade(demandaPorTerritorio(inicio, fim), permitidas));
		painel.put("totais", totaisDasUnidades(unidades));
		return painel;
	}

	private Set<String> unidadesDoMunicipio(String unidadeUsuario) {
		String municipio = configuracaoUnidadeRepository.buscarMunicipioPorSigla(unidadeUsuario);
		Set<String> permitidas = new HashSet<>();
		configuracaoUnidadeRepository.listAll().stream()
				.filter(u -> municipio != null && municipio.equalsIgnoreCase(u.getMunicipioPadrao()))
				.map(u -> normalizar(u.getSigla())).filter(s -> !s.isBlank()).forEach(permitidas::add);
		if (permitidas.isEmpty()) permitidas.add(normalizar(unidadeUsuario));
		return permitidas;
	}

	private List<Map<String, Object>> filtrarPorUnidade(List<Map<String, Object>> itens, Set<String> permitidas) {
		return itens.stream().filter(item -> permitidas.contains(normalizar(String.valueOf(item.get("unidade"))))).toList();
	}

	private String normalizar(String valor) { return valor == null ? "" : valor.trim().toUpperCase(); }

	private Map<String, Object> totaisDasUnidades(List<Map<String, Object>> unidades) {
		Map<String, Object> totais = new LinkedHashMap<>();
		for (String campo : List.of("atendimentos", "pacientes", "internados", "examesPendentes")) {
			long soma = unidades.stream().mapToLong(u -> ((Number) u.getOrDefault(campo, 0)).longValue()).sum();
			totais.put(campo, soma);
		}
		return totais;
	}

	private List<Map<String, Object>> demandaPorTerritorio(LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(b.unidade, 'SEM UNIDADE'), COALESCE(NULLIF(p.bairro, ''), 'NAO INFORMADO'), "
				+ "COALESCE(NULLIF(p.municipio, ''), 'NAO INFORMADO'), COUNT(b.idbam), COUNT(DISTINCT p.idpaciente) "
				+ "FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
				+ "WHERE b.data BETWEEN :inicio AND :fim GROUP BY b.unidade, p.bairro, p.municipio "
				+ "ORDER BY b.unidade, COUNT(DISTINCT p.idpaciente) DESC, COUNT(b.idbam) DESC";
		List<Map<String, Object>> resultado = new java.util.ArrayList<>();
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("unidade", texto(row[0]));
				item.put("bairro", texto(row[1]));
				item.put("municipio", texto(row[2]));
				item.put("atendimentos", numero(row[3]));
				item.put("pacientes", numero(row[4]));
				resultado.add(item);
			}
		} catch (Exception ignored) { /* endereco legado incompleto nao bloqueia o painel */ }
		return resultado;
	}

	private List<Map<String, Object>> demandaPorEspecialidade(LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(b.unidade, 'SEM UNIDADE'), COALESCE(NULLIF(TRIM(BOTH '. ' FROM r.especialidade), ''), NULLIF(TRIM(BOTH '. ' FROM r.setor), ''), 'NAO INFORMADA'), "
				+ "COUNT(b.idbam), COUNT(DISTINCT b.paciente_idpaciente) "
				+ "FROM bam b JOIN registro r ON r.idregistro = b.registro_idregistro "
				+ "WHERE b.data BETWEEN :inicio AND :fim GROUP BY 1, 2 "
				+ "ORDER BY 1, 3 DESC, 2";
		List<Map<String, Object>> resultado = new java.util.ArrayList<>();
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("unidade", texto(row[0]));
				item.put("especialidade", texto(row[1]));
				item.put("atendimentos", numero(row[2]));
				item.put("pacientes", numero(row[3]));
				resultado.add(item);
			}
		} catch (Exception ignored) { /* registros legados sem especialidade nao bloqueiam o painel */ }
		return resultado;
	}

	private List<Map<String, Object>> agregadosPorUnidade(LocalDate inicio, LocalDate fim) {
		String sql = "SELECT b.unidade, COUNT(b.idbam), COUNT(DISTINCT b.paciente_idpaciente), "
				+ "COUNT(*) FILTER (WHERE " + LAB_PENDENTE + "), "
				+ "COALESCE((SELECT COUNT(*) FROM novointernado n WHERE n.unidade = b.unidade AND n.alta = false), 0) "
				+ "FROM bam b WHERE b.data BETWEEN :inicio AND :fim "
				+ "GROUP BY b.unidade ORDER BY COUNT(b.idbam) DESC, b.unidade";
		List<Map<String, Object>> resultado = linhas(sql, inicio, fim);
		Map<String, Map<String, Object>> porUnidade = new LinkedHashMap<>();
		for (Map<String, Object> item : resultado) {
			porUnidade.put(String.valueOf(item.get("unidade")), item);
		}
		adicionarFaturamento(porUnidade, inicio, fim);
		adicionarEstoque(porUnidade);
		adicionarVigilancia(porUnidade, inicio, fim);
		adicionarOperacao(porUnidade, inicio, fim);
		adicionarAgendamento(porUnidade, inicio, fim);
		return new java.util.ArrayList<>(porUnidade.values());
	}

	private void adicionarAgendamento(Map<String, Map<String, Object>> porUnidade, LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(unidade, 'SEM UNIDADE'), COUNT(*), "
				+ "COUNT(*) FILTER (WHERE status = 'FALTOU'), "
				+ "COUNT(*) FILTER (WHERE status = 'CANCELADO'), "
				+ "COUNT(*) FILTER (WHERE status = 'FINALIZADO') "
				+ "FROM consultorioagendastatus WHERE dataatendimento BETWEEN :inicio AND :fim GROUP BY unidade";
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = porUnidade.computeIfAbsent(texto(row[0]), this::novaUnidade);
				item.put("agendamentos", numero(row[1]));
				item.put("faltas", numero(row[2]));
				item.put("cancelamentos", numero(row[3]));
				item.put("agendamentosFinalizados", numero(row[4]));
			}
		} catch (Exception ignored) { /* agenda pode nao estar habilitada no municipio */ }
	}

	private void adicionarOperacao(Map<String, Map<String, Object>> porUnidade, LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(unidade, 'SEM UNIDADE'), "
				+ "COUNT(*) FILTER (WHERE ematendimento = true), "
				+ "COUNT(*) FILTER (WHERE internar = true), "
				+ "COUNT(*) FILTER (WHERE daralta = true) "
				+ "FROM bam WHERE data BETWEEN :inicio AND :fim GROUP BY unidade";
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = porUnidade.computeIfAbsent(texto(row[0]), this::novaUnidade);
				item.put("emAtendimento", numero(row[1]));
				item.put("solicitacoesInternacao", numero(row[2]));
				item.put("altas", numero(row[3]));
			}
		} catch (Exception ignored) { /* estrutura operacional legada pode variar */ }
	}

	private void adicionarVigilancia(Map<String, Map<String, Object>> porUnidade, LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(unidade, 'SEM UNIDADE'), COUNT(*), "
				+ "COUNT(*) FILTER (WHERE status IN ('RASCUNHO', 'PRONTO', 'ENCAMINHADO')) "
				+ "FROM notificacao_sinan WHERE CAST(datanotificacao AS DATE) BETWEEN :inicio AND :fim GROUP BY unidade";
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = porUnidade.computeIfAbsent(texto(row[0]), this::novaUnidade);
				item.put("notificacoesSinan", numero(row[1]));
				item.put("pendenciasVigilancia", numero(row[2]));
			}
		} catch (Exception ignored) { /* instalacoes anteriores podem nao ter SINAN */ }
	}

	private void adicionarFaturamento(Map<String, Map<String, Object>> porUnidade, LocalDate inicio, LocalDate fim) {
		String sql = "SELECT COALESCE(unidade, 'SEM UNIDADE'), COUNT(*), "
				+ "COUNT(*) FILTER (WHERE status IN ('PRODUCAO_COM_CRITICA', 'PENDENTE_CLASSIFICACAO', 'REVISAR')), "
				+ "COALESCE(SUM(CASE WHEN status IN ('PRODUCAO_COM_CRITICA', 'PENDENTE_CLASSIFICACAO', 'REVISAR') "
				+ "THEN COALESCE(pa_sa, 0) + COALESCE(pa_sp, 0) + COALESCE(pa_sh, 0) ELSE 0 END), 0) "
				+ "FROM afaturar WHERE CAST(COALESCE(dtatendimento, data) AS DATE) BETWEEN :inicio AND :fim "
				+ "GROUP BY unidade";
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql)
					.setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = porUnidade.computeIfAbsent(texto(row[0]), this::novaUnidade);
				item.put("producaoSus", numero(row[1]));
				item.put("pendenciasSus", numero(row[2]));
				item.put("valorRetidoSus", numero(row[3]));
			}
		} catch (Exception ignored) { /* base legada sem a coluna ou formato esperado */ }
	}

	private void adicionarEstoque(Map<String, Map<String, Object>> porUnidade) {
		String sql = "SELECT COALESCE(e.unidade_sigla, 'SEM UNIDADE'), "
				+ "COUNT(*) FILTER (WHERE e.ativo = true), "
				+ "COUNT(*) FILTER (WHERE e.ativo = true AND e.quantidade <= COALESCE(e.estoqueminimo, 0)), "
				+ "COUNT(*) FILTER (WHERE e.ativo = true AND l.datavalidade < CURRENT_DATE) "
				+ "FROM pharmacia_estoque e JOIN pharmacia_lote l ON l.id = e.lote_id "
				+ "GROUP BY e.unidade_sigla";
		try {
			@SuppressWarnings("unchecked") List<Object[]> rows = entityManager.createNativeQuery(sql).getResultList();
			for (Object[] row : rows) {
				Map<String, Object> item = porUnidade.computeIfAbsent(texto(row[0]), this::novaUnidade);
				item.put("itensEstoque", numero(row[1]));
				item.put("estoqueCritico", numero(row[2]));
				item.put("lotesVencidos", numero(row[3]));
			}
		} catch (Exception ignored) { /* modulo de farmacia pode nao estar instalado na unidade */ }
	}

	private Map<String, Object> novaUnidade(String unidade) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("unidade", unidade);
		item.put("atendimentos", 0);
		item.put("pacientes", 0);
		item.put("examesPendentes", 0);
		item.put("internados", 0);
		item.put("notificacoesSinan", 0);
		item.put("pendenciasVigilancia", 0);
		item.put("emAtendimento", 0);
		item.put("solicitacoesInternacao", 0);
		item.put("altas", 0);
		item.put("agendamentos", 0);
		item.put("faltas", 0);
		item.put("cancelamentos", 0);
		item.put("agendamentosFinalizados", 0);
		return item;
	}

	private List<Map<String, Object>> linhas(String sql, LocalDate inicio, LocalDate fim) {
		@SuppressWarnings("unchecked")
		List<Object[]> rows = entityManager.createNativeQuery(sql).setParameter("inicio", inicio)
				.setParameter("fim", fim).getResultList();
		List<Map<String, Object>> resultado = new java.util.ArrayList<>();
		for (Object[] row : rows) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("unidade", texto(row[0]));
			item.put("atendimentos", numero(row[1]));
			item.put("pacientes", numero(row[2]));
			item.put("examesPendentes", numero(row[3]));
			item.put("internados", numero(row[4]));
			resultado.add(item);
		}
		return resultado;
	}

	public BiExecutivoDto montarPainel(String unidade, LocalDate inicio, LocalDate fim) {
		BiExecutivoDto painel = new BiExecutivoDto();
		painel.setUnidade(unidade);
		painel.setInicio(inicio.toString());
		painel.setFim(fim.toString());

		BigDecimal leitos = scalar("SELECT COUNT(*) FROM localcenso l WHERE l.unidade = :unidade AND " + LEITO_OPERACIONAL,
				unidade, inicio, fim);
		BigDecimal internados = scalar(
				"SELECT COUNT(*) FROM novointernado WHERE unidade = :unidade AND alta = false", unidade, inicio, fim);
		BigDecimal altas = scalar(
				"SELECT COUNT(*) FROM novointernado n WHERE n.unidade = :unidade AND n.alta = true AND " + SAIDA_VALIDA
						+ " AND n.datadaacao BETWEEN :inicio AND :fim",
				unidade, inicio, fim);
		BigDecimal admissoes = scalar(
				"SELECT COUNT(*) FROM novointernado n WHERE n.unidade = :unidade AND " + ADMISSAO_VALIDA
						+ " AND n.diainternacao BETWEEN :inicio AND :fim",
				unidade, inicio, fim);
		// Permanencia = dias de quem JA saiu. Contar so quem ainda esta internado mostra os casos longos e esconde
		// as altas rapidas. As datas digitadas erradas (ano 1111, ano 20217) ficam fora.
		BigDecimal permanencia = scalar(
				"SELECT AVG(n.datadaacao - n.diainternacao) FROM novointernado n WHERE n.unidade = :unidade AND n.alta = true AND "
						+ SAIDA_VALIDA + " AND n.datadaacao BETWEEN :inicio AND :fim "
						+ "AND n.diainternacao BETWEEN DATE '2000-01-01' AND n.datadaacao",
				unidade, inicio, fim);
		BigDecimal diasInternadosAgora = scalar(
				"SELECT AVG(CURRENT_DATE - diainternacao) FROM novointernado WHERE unidade = :unidade AND alta = false "
						+ "AND diainternacao BETWEEN DATE '2000-01-01' AND CURRENT_DATE",
				unidade, inicio, fim);
		Map<Integer, TemposPaService.TempoPa> tempos = temposPaService.carregarPeriodo(inicio, fim, unidade);
		TemposPaService.Resumo portaMedico = TemposPaService.resumir(tempos.values(), TemposPaService.TempoPa::portaMedico);
		TemposPaService.Resumo tempoExames = TemposPaService.resumir(tempos.values(), TemposPaService.TempoPa::pedidoResultado);
		BigDecimal taxaRetorno = scalar(SQL_TAXA_RETORNO, unidade, inicio, fim);
		BigDecimal examesPendentes = scalar(
				"SELECT COUNT(*) FROM bam b WHERE b.unidade = :unidade AND b.data BETWEEN :inicio AND :fim AND " + LAB_PENDENTE,
				unidade, inicio, fim);
		BigDecimal consumoPorPaciente = scalar(
				"SELECT AVG(total_paciente) FROM (SELECT paciente_id, SUM(quantidade) total_paciente FROM pharmacia_dispensacao "
						+ "WHERE unidade_sigla = :unidade AND ativo = true AND CAST(data_hora AS DATE) BETWEEN :inicio AND :fim GROUP BY paciente_id) consumo",
				unidade, inicio, fim);
		BigDecimal infeccaoCcih = scalar(
				"SELECT COUNT(*) FROM resumodealta r JOIN bam b ON r.bam ~ '^[0-9]+$' AND CAST(r.bam AS INTEGER) = b.idbam "
						+ "WHERE r.infeccao = true AND b.unidade = :unidade AND CAST(r.dataalta AS DATE) BETWEEN :inicio AND :fim",
				unidade, inicio, fim);

		painel.getIndicadores().add(indicador("ocupacao", "Ocupacao", porcentagem(internados, leitos), "%",
				statusMaiorMelhor(porcentagem(internados, leitos), 85, 95), detalhe(internados, "internados de", leitos, "leitos")));
		painel.getIndicadores().add(indicador("giro_leito", "Giro de leito", dividir(altas, leitos), "altas/leito",
				"info", "Altas no periodo dividido pelos leitos em uso"));
		painel.getIndicadores().add(indicador("permanencia_media", "Permanencia media", permanencia, "dias",
				statusMenorMelhor(permanencia, 5, 8), "Dias de internacao de quem teve alta no periodo"
						+ (diasInternadosAgora == null ? "" : ". Internados agora: " + virgula(diasInternadosAgora) + " dias em media")));
		painel.getIndicadores().add(indicador("porta_medico", "Tempo porta-medico (BAM-medico)", mediana(portaMedico), "min",
				statusTempo(portaMedico, tempos.size(), 30, 60), detalheTempo(portaMedico, tempos.size())));
		painel.getIndicadores().add(indicador("taxa_retorno", "Retorno em ate 72 h", taxaRetorno, "%",
				statusMenorMelhor(taxaRetorno, 5, 10), "Pacientes que voltaram a unidade entre 2 e 72 horas depois"));
		painel.getIndicadores().add(indicador("consumo_paciente", "Consumo por paciente", consumoPorPaciente, "itens",
				"info", "Media de itens dispensados pela farmacia por paciente"));
		painel.getIndicadores().add(indicador("sla_exames", "Tempo do laboratorio (pedido-resultado)", mediana(tempoExames), "min",
				statusTempo(tempoExames, tempos.size(), 120, 240), detalheTempo(tempoExames, tempos.size())));
		painel.getIndicadores().add(indicador("ccih_infeccao", "CCIH infeccao", infeccaoCcih, "casos",
				statusMenorMelhor(infeccaoCcih, 1, 3), "Resumo de alta com infeccao marcada"));
		painel.getIndicadores().add(indicador("nir_admissoes", "Admissoes NIR", admissoes, "pacientes", "info",
				"Novas internacoes no periodo"));
		painel.getIndicadores().add(indicador("exames_pendentes", "Exames pendentes", examesPendentes, "pacientes",
				statusMenorMelhor(examesPendentes, 5, 15), "BAMs com laboratorio pedido e sem resultado"));

		painel.setOcupacaoPorSetor(series(
				"SELECT COALESCE(s.setor, 'SEM SETOR') label, COUNT(n.idninternado) ocupados, COUNT(l.idsetorlocalcenso) leitos "
						+ "FROM setorcenso s LEFT JOIN localcenso l ON l.setorcenso_idsetorcenso = s.idsetorcenso AND " + LEITO_OPERACIONAL + " "
						+ "LEFT JOIN novointernado n ON n.local_idsetorlocalcenso = l.idsetorlocalcenso AND n.alta = false AND n.unidade = :unidade "
						+ "WHERE s.unidade = :unidade AND s.excluido = false GROUP BY s.setor ORDER BY ocupados DESC, s.setor",
				unidade, inicio, fim, true));
		painel.setProdutividadePorSetor(series(
				"SELECT COALESCE(r.setor, 'SEM SETOR') label, COUNT(b.idbam) valor, 0 referencia "
						+ "FROM bam b JOIN registro r ON b.registro_idregistro = r.idregistro WHERE b.unidade = :unidade "
						+ "AND CAST(b.data AS DATE) BETWEEN :inicio AND :fim GROUP BY r.setor ORDER BY valor DESC LIMIT 12",
				unidade, inicio, fim, false));
		painel.setTendenciaAtendimentos(series(
				"SELECT TO_CHAR(CAST(b.data AS DATE), 'DD/MM') label, COUNT(b.idbam) valor, 0 referencia "
						+ "FROM bam b WHERE b.unidade = :unidade AND CAST(b.data AS DATE) BETWEEN :inicio AND :fim "
						+ "GROUP BY CAST(b.data AS DATE) ORDER BY CAST(b.data AS DATE)",
				unidade, inicio, fim, false));
		painel.setDetalhesCcih(detalhesCcih(unidade, inicio, fim));
		painel.setDetalhesIndicadores(detalhesIndicadores(unidade, inicio, fim, tempos));

		montarAlertas(painel);
		return painel;
	}

	private BiExecutivoDto.Indicador indicador(String chave, String titulo, BigDecimal valor, String unidadeMedida,
			String status, String detalhe) {
		if (valor == null) {
			return BiExecutivoDto.Indicador.indisponivel(chave, titulo, detalhe);
		}
		return new BiExecutivoDto.Indicador(chave, titulo, valor.setScale(1, RoundingMode.HALF_UP), unidadeMedida, status,
				detalhe);
	}

	private List<BiExecutivoDto.Serie> series(String sql, String unidade, LocalDate inicio, LocalDate fim,
			boolean calcularPercentual) {
		List<BiExecutivoDto.Serie> lista = new java.util.ArrayList<>();
		try {
			Query query = entityManager.createNativeQuery(sql);
			aplicarParametros(query, sql, unidade, inicio, fim);
			@SuppressWarnings("unchecked")
			List<Object[]> rows = query.getResultList();
			for (Object[] row : rows) {
				String label = String.valueOf(row[0]);
				BigDecimal valor = numero(row[1]);
				BigDecimal referencia = row.length > 2 ? numero(row[2]) : BigDecimal.ZERO;
				BigDecimal exibicao = calcularPercentual ? porcentagem(valor, referencia) : valor;
				lista.add(new BiExecutivoDto.Serie(label, exibicao, referencia,
						calcularPercentual ? detalhe(valor, "ocupados de", referencia, "leitos") : ""));
			}
		} catch (Exception e) {
			lista.add(new BiExecutivoDto.Serie("Dados indisponiveis", null, null, "Nao foi possivel calcular esta serie."));
		}
		return lista;
	}

	private BigDecimal scalar(String sql, String unidade, LocalDate inicio, LocalDate fim) {
		try {
			Query query = entityManager.createNativeQuery(sql);
			aplicarParametros(query, sql, unidade, inicio, fim);
			return numero(query.getSingleResult());
		} catch (Exception e) {
			return null;
		}
	}

	private List<BiExecutivoDto.DetalheCcih> detalhesCcih(String unidade, LocalDate inicio, LocalDate fim) {
		List<BiExecutivoDto.DetalheCcih> lista = new java.util.ArrayList<>();
		String sql = "SELECT r.bam, COALESCE(p.nome, r.nome), TO_CHAR(CAST(r.dataalta AS DATE), 'DD/MM/YYYY'), "
				+ "COALESCE(r.cid2, r.cid, ''), COALESCE(r.diagfinal, r.diaginicial, ''), "
				+ "COALESCE(r.germesiso, ''), COALESCE(r.antibioticoutil, '') "
				+ "FROM resumodealta r JOIN bam b ON r.bam ~ '^[0-9]+$' AND CAST(r.bam AS INTEGER) = b.idbam "
				+ "LEFT JOIN pacientes p ON b.paciente_idpaciente = p.idpaciente "
				+ "WHERE r.infeccao = true AND b.unidade = :unidade AND CAST(r.dataalta AS DATE) BETWEEN :inicio AND :fim "
				+ "ORDER BY CAST(r.dataalta AS DATE) DESC, r.bam DESC";
		try {
			Query query = entityManager.createNativeQuery(sql);
			aplicarParametros(query, sql, unidade, inicio, fim);
			@SuppressWarnings("unchecked")
			List<Object[]> rows = query.getResultList();
			for (Object[] row : rows) {
				lista.add(new BiExecutivoDto.DetalheCcih(texto(row[0]), texto(row[1]), texto(row[2]), texto(row[3]),
						texto(row[4]), texto(row[5]), texto(row[6])));
			}
		} catch (Exception e) {
			return lista;
		}
		return lista;
	}

	private List<BiExecutivoDto.DetalheIndicador> detalhesIndicadores(String unidade, LocalDate inicio, LocalDate fim,
			Map<Integer, TemposPaService.TempoPa> tempos) {
		List<BiExecutivoDto.DetalheIndicador> lista = new java.util.ArrayList<>();
		lista.addAll(detalhesGenericos(
				"Ocupacao",
				"SELECT n.nbam, p.nome, COALESCE(s.setor, ''), TO_CHAR(CAST(n.diainternacao AS DATE), 'DD/MM/YYYY'), "
						+ "CAST((CURRENT_DATE - CAST(n.diainternacao AS DATE)) AS TEXT) || ' dia(s)', COALESCE(l.local, '') "
						+ "FROM novointernado n JOIN pacientes p ON n.pacientes_idpaciente = p.idpaciente "
						+ "LEFT JOIN setorcenso s ON n.setor_idsetorcenso = s.idsetorcenso "
						+ "LEFT JOIN localcenso l ON n.local_idsetorlocalcenso = l.idsetorlocalcenso "
						+ "WHERE n.unidade = :unidade AND n.alta = false ORDER BY s.setor, l.local, p.nome",
				unidade, inicio, fim));
		lista.addAll(detalhesGenericos(
				"Giro de leito",
				"SELECT n.nbam, p.nome, COALESCE(s.setor, ''), TO_CHAR(CAST(n.datadaacao AS DATE), 'DD/MM/YYYY'), "
						+ "COALESCE(n.motivosaida, ''), COALESCE(l.local, '') "
						+ "FROM novointernado n JOIN pacientes p ON n.pacientes_idpaciente = p.idpaciente "
						+ "LEFT JOIN setorcenso s ON n.setor_idsetorcenso = s.idsetorcenso "
						+ "LEFT JOIN localcenso l ON n.local_idsetorlocalcenso = l.idsetorlocalcenso "
						+ "WHERE n.unidade = :unidade AND n.alta = true AND " + SAIDA_VALIDA + " AND n.datadaacao BETWEEN :inicio AND :fim "
						+ "ORDER BY CAST(n.datadaacao AS DATE) DESC, p.nome",
				unidade, inicio, fim));
		lista.addAll(detalhesGenericos(
				"Admissoes NIR",
				"SELECT n.nbam, p.nome, COALESCE(s.setor, ''), TO_CHAR(CAST(n.diainternacao AS DATE), 'DD/MM/YYYY'), "
						+ "COALESCE(n.tipo_alocacao, ''), COALESCE(l.local, '') "
						+ "FROM novointernado n JOIN pacientes p ON n.pacientes_idpaciente = p.idpaciente "
						+ "LEFT JOIN setorcenso s ON n.setor_idsetorcenso = s.idsetorcenso "
						+ "LEFT JOIN localcenso l ON n.local_idsetorlocalcenso = l.idsetorlocalcenso "
						+ "WHERE n.unidade = :unidade AND " + ADMISSAO_VALIDA + " AND n.diainternacao BETWEEN :inicio AND :fim "
						+ "ORDER BY CAST(n.diainternacao AS DATE) DESC, p.nome",
				unidade, inicio, fim));
		lista.addAll(detalhesTempo("Tempo porta-medico (BAM-medico)", tempos, TemposPaService.TempoPa::portaMedico,
				t -> "BAM " + DIA_HORA.format(t.entrada()) + " / medico " + DIA_HORA.format(t.medico())));
		lista.addAll(detalhesGenericos(
				"Retorno em ate 72 h",
				CTE_RETORNO + "SELECT CAST(s.idbam AS TEXT), p.nome, COALESCE(r.setor, ''), TO_CHAR(s.entrada, 'DD/MM/YYYY'), "
						+ "CAST(ROUND(EXTRACT(EPOCH FROM s.intervalo) / 3600) AS TEXT) || ' h depois', 'BAM anterior ' || s.bam_anterior "
						+ "FROM periodo s JOIN bam b ON b.idbam = s.idbam JOIN pacientes p ON p.idpaciente = s.idpaciente "
						+ "LEFT JOIN registro r ON r.idregistro = b.registro_idregistro WHERE s.retorno ORDER BY s.entrada DESC",
				unidade, inicio, fim));
		lista.addAll(detalhesGenericos(
				"Consumo por paciente",
				"SELECT '', COALESCE(paciente_nome, 'Paciente nao informado'), '', '', SUM(quantidade)::TEXT || ' item(ns)', "
						+ "STRING_AGG(DISTINCT produto_nome, ', ') "
						+ "FROM pharmacia_dispensacao WHERE unidade_sigla = :unidade AND ativo = true AND CAST(data_hora AS DATE) BETWEEN :inicio AND :fim "
						+ "GROUP BY paciente_id, paciente_nome ORDER BY SUM(quantidade) DESC LIMIT 200",
				unidade, inicio, fim));
		lista.addAll(detalhesTempo("Tempo do laboratorio (pedido-resultado)", tempos, TemposPaService.TempoPa::pedidoResultado,
				t -> "pedido " + DIA_HORA.format(t.pedidoLaboratorio()) + " / resultado " + DIA_HORA.format(t.resultadoLaboratorio())));
		lista.addAll(detalhesGenericos(
				"Exames pendentes",
				"SELECT b.idbam, p.nome, COALESCE(r.setor, ''), TO_CHAR(CAST(b.data AS DATE), 'DD/MM/YYYY'), "
						+ "COALESCE(b.hora, ''), 'Laboratorio solicitado sem resultado' "
						+ "FROM bam b JOIN registro r ON b.registro_idregistro = r.idregistro JOIN pacientes p ON b.paciente_idpaciente = p.idpaciente "
						+ "WHERE b.unidade = :unidade AND b.data BETWEEN :inicio AND :fim AND " + LAB_PENDENTE + " "
						+ "ORDER BY CAST(b.data AS DATE) DESC, b.hora DESC",
				unidade, inicio, fim));
		return lista;
	}

	private static final java.time.format.DateTimeFormatter DIA_HORA = java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm");
	private static final java.time.format.DateTimeFormatter DIA = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");

	// Os 200 tempos mais longos: sao os que o gestor precisa conferir.
	private List<BiExecutivoDto.DetalheIndicador> detalhesTempo(String indicador, Map<Integer, TemposPaService.TempoPa> tempos,
			Function<TemposPaService.TempoPa, Long> etapa, Function<TemposPaService.TempoPa, String> detalhe) {
		List<TemposPaService.TempoPa> maiores = tempos.values().stream().filter(t -> etapa.apply(t) != null)
				.sorted(java.util.Comparator.comparing(etapa).reversed()).limit(200).toList();
		if (maiores.isEmpty()) return List.of();
		Map<Integer, Object[]> pacientes = new LinkedHashMap<>();
		for (Object linha : entityManager.createNativeQuery("SELECT b.idbam, p.nome, r.setor FROM bam b "
				+ "JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
				+ "LEFT JOIN registro r ON r.idregistro = b.registro_idregistro WHERE b.idbam IN (:ids)")
				.setParameter("ids", maiores.stream().map(TemposPaService.TempoPa::idbam).toList()).getResultList()) {
			pacientes.put(((Number) ((Object[]) linha)[0]).intValue(), (Object[]) linha);
		}
		return maiores.stream().map(t -> {
			Object[] paciente = pacientes.getOrDefault(t.idbam(), new Object[] { null, null, null });
			return new BiExecutivoDto.DetalheIndicador(indicador, String.valueOf(t.idbam()), texto(paciente[1]),
					texto(paciente[2]), DIA.format(t.entrada()), etapa.apply(t) + " min", detalhe.apply(t));
		}).toList();
	}

	private static BigDecimal mediana(TemposPaService.Resumo resumo) {
		return resumo.mediana() == null ? null : BigDecimal.valueOf(resumo.mediana());
	}

	private String statusTempo(TemposPaService.Resumo resumo, int atendimentos, int atencao, int critico) {
		return TemposPaService.amostraPequena(resumo.amostras(), atendimentos) ? "info"
				: statusMenorMelhor(mediana(resumo), atencao, critico);
	}

	private static String detalheTempo(TemposPaService.Resumo resumo, int atendimentos) {
		if (resumo.amostras() == 0) return "Nenhum atendimento do periodo com as duas horas registradas";
		return "Tempo tipico (mediana). 9 em cada 10 em ate " + duracao(resumo.p90()) + "; media "
				+ duracao(resumo.media()) + " (" + resumo.amostras() + " de " + atendimentos + " atendimentos)"
				+ (TemposPaService.amostraPequena(resumo.amostras(), atendimentos) ? ". Amostra pequena" : "");
	}

	private static String duracao(long minutos) {
		return minutos < 60 ? minutos + " min" : minutos / 60 + "h" + (minutos % 60 == 0 ? "" : " " + minutos % 60 + "min");
	}

	private static String virgula(BigDecimal valor) {
		return valor.setScale(1, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
	}

	private List<BiExecutivoDto.DetalheIndicador> detalhesGenericos(String indicador, String sql, String unidade,
			LocalDate inicio, LocalDate fim) {
		List<BiExecutivoDto.DetalheIndicador> lista = new java.util.ArrayList<>();
		try {
			Query query = entityManager.createNativeQuery(sql);
			aplicarParametros(query, sql, unidade, inicio, fim);
			@SuppressWarnings("unchecked")
			List<Object[]> rows = query.getResultList();
			for (Object[] row : rows) {
				lista.add(new BiExecutivoDto.DetalheIndicador(indicador, texto(row[0]), texto(row[1]), texto(row[2]),
						texto(row[3]), texto(row[4]), texto(row[5])));
			}
		} catch (Exception e) {
			return lista;
		}
		return lista;
	}

	private void aplicarParametros(Query query, String sql, String unidade, LocalDate inicio, LocalDate fim) {
		if (sql.contains(":unidade")) {
			query.setParameter("unidade", unidade);
		}
		if (sql.contains(":inicio")) {
			query.setParameter("inicio", inicio);
		}
		if (sql.contains(":fim")) {
			query.setParameter("fim", fim);
		}
	}

	private BigDecimal numero(Object valor) {
		if (valor == null) {
			return null;
		}
		if (valor instanceof BigDecimal) {
			return (BigDecimal) valor;
		}
		if (valor instanceof Number) {
			return BigDecimal.valueOf(((Number) valor).doubleValue());
		}
		return new BigDecimal(String.valueOf(valor));
	}

	private String texto(Object valor) {
		return valor == null ? "" : String.valueOf(valor);
	}

	private BigDecimal porcentagem(BigDecimal parte, BigDecimal total) {
		if (parte == null || total == null || total.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return parte.multiply(BigDecimal.valueOf(100)).divide(total, 2, RoundingMode.HALF_UP);
	}

	private BigDecimal dividir(BigDecimal parte, BigDecimal total) {
		if (parte == null || total == null || total.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return parte.divide(total, 2, RoundingMode.HALF_UP);
	}

	private String statusMaiorMelhor(BigDecimal valor, int atencao, int critico) {
		if (valor == null) return "indisponivel";
		if (valor.compareTo(BigDecimal.valueOf(critico)) >= 0) return "critico";
		if (valor.compareTo(BigDecimal.valueOf(atencao)) >= 0) return "atencao";
		return "bom";
	}

	private String statusMenorMelhor(BigDecimal valor, int atencao, int critico) {
		if (valor == null) return "indisponivel";
		if (valor.compareTo(BigDecimal.valueOf(critico)) >= 0) return "critico";
		if (valor.compareTo(BigDecimal.valueOf(atencao)) >= 0) return "atencao";
		return "bom";
	}

	private String detalhe(BigDecimal a, String meio, BigDecimal b, String fim) {
		return (a == null ? "-" : a.setScale(0, RoundingMode.HALF_UP)) + " " + meio + " "
				+ (b == null ? "-" : b.setScale(0, RoundingMode.HALF_UP)) + " " + fim;
	}

	private void montarAlertas(BiExecutivoDto painel) {
		for (BiExecutivoDto.Indicador indicador : painel.getIndicadores()) {
			if ("critico".equals(indicador.getStatus())) {
				painel.getAlertas().add(new BiExecutivoDto.Alerta("critico", indicador.getTitulo(), indicador.getDetalhe()));
			} else if ("atencao".equals(indicador.getStatus())) {
				painel.getAlertas().add(new BiExecutivoDto.Alerta("atencao", indicador.getTitulo(), indicador.getDetalhe()));
			}
		}
		if (painel.getAlertas().isEmpty()) {
			painel.getAlertas().add(new BiExecutivoDto.Alerta("bom", "Sem alertas criticos",
					"Os indicadores disponiveis estao dentro das faixas configuradas."));
		}
	}
}
