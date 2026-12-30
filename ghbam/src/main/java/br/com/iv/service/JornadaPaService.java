package br.com.iv.service;

import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

import org.jboss.logging.Logger;

import br.com.iv.entity.Avaliacao;
import br.com.iv.entity.Bam;
import br.com.iv.entity.ConformidadePendenciaBaixa;
import br.com.iv.entity.Pacientes;
import br.com.iv.entity.PedidoMedico2;
import br.com.iv.entity.PrescricaoItemCicloEvento;
import br.com.iv.entity.PrescricaoItemEstruturado;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

@ApplicationScoped
public class JornadaPaService implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Duration RESUMO_EXECUTIVO_CACHE_TTL = Duration.ofSeconds(90);
    private static final long RESUMO_EXECUTIVO_LENTO_MS = 800L;
    private static final Logger LOG = Logger.getLogger(JornadaPaService.class);

    private final Map<String, CacheEntry> resumoExecutivoCache = new ConcurrentHashMap<>();

    @Inject
    EntityManager entityManager;

    @Inject
    BamService bamService;

    @Inject
    TemposPaService temposPaService;

    @Inject
    ConformidadePendenciaBaixaService pendenciaBaixaService;

    @Inject
    ConfiguracaoConformidadeSlaService configuracaoConformidadeSlaService;

    @Inject
    PedidoMedico2Service pedidoMedico2Service;

    @Inject
    PrescricaoItemEstruturadoService prescricaoItemEstruturadoService;

    @Inject
    PrescricaoItemCicloEventoService prescricaoItemCicloEventoService;

    @Inject
    ProntuarioClinicoItemService prontuarioClinicoItemService;

    @Inject
    AssinaturaConformidadeService assinaturaConformidadeService;

    @Inject
    ConformidadePendenciaBaixaService conformidadePendenciaBaixaService;

    @Inject
    br.com.iv.cdss.service.ResultadoCriticoService resultadoCriticoService;

    @Inject
    br.com.iv.cdss.service.ReconciliacaoMedicamentosService reconciliacaoService;

    public Map<String, Object> montarPorBam(int idbam) {
        Bam bam = bamService.filtarPorUnicoBam(idbam);
        if (bam == null || bam.getIdbam() <= 0) {
            return Map.of("idbam", idbam, "encontrado", false);
        }

        List<PrescricaoItemEstruturado> prescricaoItens = prescricaoItemEstruturadoService.listarPorBam(idbam, false);
        List<PedidoMedico2> pedidosMedicos = pedidoMedico2Service.filtarBam(idbam);
        Map<String, Object> conformidade = assinaturaConformidadeService.conformidadePorBam(idbam);
        List<Map<String, Object>> eventos = listarEventos(idbam);
        eventos.addAll(listarApoioCirurgico(bam.getPaciente().getIdpaciente()));
        eventos.sort(Comparator.comparing(this::chaveOrdenacao).reversed());
        List<Map<String, Object>> faturamentoItens = listarFaturamentoBam(idbam);
        List<PrescricaoItemCicloEvento> cicloMedicacaoEventos = prescricaoItemCicloEventoService.listarPorBam(idbam);
        List<Map<String, Object>> pendenciasBaixas = pendenciaBaixaService.listarPorBam(idbam).stream()
                .map(pendenciaBaixaService::toMap)
                .toList();

        Map<String, Object> historico = new LinkedHashMap<>();
        historico.put("paciente", bam.getPaciente());
        historico.put("ultimoBam", resumoBam(bam));
        historico.put("bams", List.of(resumoBam(bam)));
        historico.put("eventos", eventos);
        historico.put("resumo", resumoEventos(eventos, prescricaoItens, pedidosMedicos));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("idbam", idbam);
        response.put("encontrado", true);
        response.put("bam", bam);
        response.put("paciente", bam.getPaciente());
        response.put("historico", Map.of("historico", historico, "pacientes", List.of(bam.getPaciente())));
        response.put("prescricaoItens", prescricaoItens);
        response.put("pedidosMedicos", pedidosMedicos);
        response.put("faturamentoItens", faturamentoItens);
        response.put("cicloMedicacaoEventos", cicloMedicacaoEventos);
        response.put("pendenciasBaixas", pendenciasBaixas);
        response.put("conformidade", conformidade);
        response.put("timeline", eventos);
        response.put("resumoOperacional", montarResumoOperacional(bam, prescricaoItens, pedidosMedicos, conformidade, faturamentoItens));
        LocalDate dataBam = toLocalDate(bam.getData());
        TemposPaService.TempoPa tempo = dataBam == null ? null
                : temposPaService.carregar(List.of(bam.getIdbam()), dataBam, dataBam, bam.getUnidade()).get(bam.getIdbam());
        response.put("indicadoresTempo", montarIndicadoresTempo(tempo));
        return response;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> montarPepPorBam(int idbam) {
        Map<String, Object> jornada = montarPorBam(idbam);
        if (Boolean.FALSE.equals(jornada.get("encontrado"))) {
            return jornada;
        }

        Bam bam = (Bam) jornada.get("bam");
        List<Map<String, Object>> timeline =
                (List<Map<String, Object>>) jornada.getOrDefault("timeline", List.of());
        List<PrescricaoItemEstruturado> prescricaoItens =
                (List<PrescricaoItemEstruturado>) jornada.getOrDefault("prescricaoItens", List.of());
        List<PedidoMedico2> pedidosMedicos =
                (List<PedidoMedico2>) jornada.getOrDefault("pedidosMedicos", List.of());
        List<Map<String, Object>> faturamentoItens =
                (List<Map<String, Object>>) jornada.getOrDefault("faturamentoItens", List.of());
        List<PrescricaoItemCicloEvento> cicloMedicacaoEventos =
                (List<PrescricaoItemCicloEvento>) jornada.getOrDefault("cicloMedicacaoEventos", List.of());
        Map<String, Object> resumoOperacional =
                (Map<String, Object>) jornada.getOrDefault("resumoOperacional", Map.of());
        Map<String, Object> conformidade =
                (Map<String, Object>) jornada.getOrDefault("conformidade", Map.of());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("idbam", idbam);
        response.put("encontrado", true);
        response.put("conceito", "PEP integrado do atendimento: paciente/prontuario + atendimento/BAM + registros assistenciais.");
        response.put("paciente", resumoPacientePep(bam));
        response.put("atendimento", resumoAtendimentoPep(bam));
        response.put("sinaisVitais", resumoSinaisVitaisPep(bam));
        response.put("mews", resumoMewsPep(bam));
        response.put("avaliacaoInicial", secao("Avaliacao inicial", List.of(resumoAvaliacaoInicialPep(bam))));
        response.put("evolucao", secao("Evolucao", filtrarEventosPep(timeline, "ATENDIMENTO", "EVOLUCAO_MEDICA", "EVOLUCAO_ENF", "ANAMNESE")));
        response.put("enfermagem", secao("Enfermagem", filtrarEventosPep(timeline, "EVOLUCAO_ENF", "ANOTACAO_ENFERMAGEM")));
        response.put("prescricao", secao("Prescricao medica", prescricaoPep(timeline, prescricaoItens)));
        response.put("exames", secao("Exames e resultados", examesPep(timeline, pedidosMedicos)));
        response.put("medicacao", medicacaoPep(prescricaoItens, cicloMedicacaoEventos, resumoOperacional));
        response.put("internacao", secao("Internacao, leito, alta e transferencia", filtrarEventosPep(timeline, "INTERNACAO", "NIR", "RESUMO_ALTA")));
        response.put("cirurgia", secao("Cirurgia e apoio assistencial", filtrarEventosPep(timeline, "CIRURGIA", "APOIO_CIRURGICO")));
        response.put("faturamento", secao("Faturamento", faturamentoItens));
        response.put("pendencias", resumoOperacional.getOrDefault("pendencias", List.of()));
        response.put("conformidade", conformidade);
        response.put("timeline", timeline);
        response.put("links", List.of(
                Map.of("label", "Jornada completa", "to", "/base2/jornada-pa?bam=" + idbam),
                Map.of("label", "Historico do paciente", "to", "/base2/historico-paciente?bam=" + idbam),
                Map.of("label", "Prontuario completo", "to", "/base2/prontuario-completo?bam=" + idbam),
                Map.of("label", "Ciclo de medicacao", "to", "/base2/ciclo-medicacao?bam=" + idbam)
        ));
        return response;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> montarConformidadeAtendimento(int idbam) {
        return montarConformidadeAtendimento(idbam, null);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> montarConformidadeAtendimento(int idbam, String unidadeLogada) {
        Map<String, Object> jornada = montarPorBam(idbam);
        if (Boolean.FALSE.equals(jornada.get("encontrado"))) {
            return jornada;
        }

        Bam bam = (Bam) jornada.get("bam");
        if (!unidadePermitida(bam, unidadeLogada)) {
            Map<String, Object> bloqueio = new LinkedHashMap<>();
            bloqueio.put("idbam", idbam);
            bloqueio.put("encontrado", false);
            bloqueio.put("bloqueado", true);
            bloqueio.put("mensagem", "BAM nao pertence a unidade logada.");
            bloqueio.put("unidadeLogada", unidadeNormalizada(unidadeLogada));
            return bloqueio;
        }

        Map<String, Object> resumo = (Map<String, Object>) jornada.getOrDefault("resumoOperacional", Map.of());
        Map<String, Object> conformidade = (Map<String, Object>) jornada.getOrDefault("conformidade", Map.of());
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) jornada.getOrDefault("timeline", List.of());
        List<?> pedidosMedicos = (List<?>) jornada.getOrDefault("pedidosMedicos", List.of());
        List<?> prescricaoItens = (List<?>) jornada.getOrDefault("prescricaoItens", List.of());
        List<String> pendenciasOperacionais = (List<String>) resumo.getOrDefault("pendencias", List.of());
        List<Map<String, Object>> pendenciasAssinatura =
                (List<Map<String, Object>>) conformidade.getOrDefault("pendencias", List.of());
        Map<String, ConformidadePendenciaBaixa> baixas =
                conformidadePendenciaBaixaService.ultimasPorChave(idbam);
        List<Map<String, Object>> pendenciasAssinaturaAtivas = assinaturasAtivas(pendenciasAssinatura, baixas);
        List<Map<String, Object>> pendenciasOperacionaisAtivas =
                operacionaisAtivas(pendenciasOperacionais, pendenciasAssinaturaAtivas.size(), baixas);
        List<Map<String, Object>> pendenciasTratadas = baixas.values().stream()
                .filter(baixa -> conformidadePendenciaBaixaService.estaBaixada(baixas, baixa.getChavePendencia()))
                .map(conformidadePendenciaBaixaService::toMap)
                .toList();

        List<Map<String, Object>> cards = new ArrayList<>();
        cards.add(card("assinatura", "Assinaturas", numeroResumo(resumo, "assinaturasPendentes"),
                numeroResumo(resumo, "assinaturasPendentes") == 0 ? "OK" : "PENDENTE",
                "Documento clinico pendente compromete nao repudio."));
        cards.add(card("exames", "Exames e pedidos", numeroResumo(resumo, "pedidosPendentes"),
                numeroResumo(resumo, "pedidosPendentes") == 0 ? "OK" : "PENDENTE",
                "Pedido sem conclusao operacional."));
        cards.add(card("medicacao", "Medicacao", numeroResumo(resumo, "medicacoesPendentes")
                        + numeroResumo(resumo, "medicacoesPendentesFarmacia")
                        + numeroResumo(resumo, "medicacoesPendentesRecebimento"),
                numeroResumo(resumo, "medicacoesPendentes")
                        + numeroResumo(resumo, "medicacoesPendentesFarmacia")
                        + numeroResumo(resumo, "medicacoesPendentesRecebimento") == 0 ? "OK" : "PENDENTE",
                "Fluxo de prescricao, dispensacao, recebimento e checagem."));
        cards.add(card("faturamento", "Faturamento", numeroResumo(resumo, "faturamentoReal"),
                numeroResumo(resumo, "faturamentoPendentes") == 0 ? "OK" : "PENDENTE",
                "Procedimento SUS/BPA real vinculado ao BAM."));
        cards.add(card("prontuario", "Prontuario", timeline.size(),
                timeline.isEmpty() ? "ATENCAO" : "OK",
                "Eventos clinicos e operacionais encontrados no BAM."));

        int pendencias = pendenciasOperacionaisAtivas.size() + pendenciasAssinaturaAtivas.size();
        int checks = cards.size();
        long cardsPendentes = cards.stream().filter(item -> !"OK".equals(item.get("status"))).count();
        int score = (int) Math.max(0, Math.round(((checks - cardsPendentes) * 100.0) / checks));

        Map<String, Object> pacienteResumo = new LinkedHashMap<>();
        pacienteResumo.put("idpaciente", bam.getPaciente() == null ? null : bam.getPaciente().getIdpaciente());
        pacienteResumo.put("nome", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());

        Map<String, Object> atendimento = new LinkedHashMap<>();
        atendimento.put("idbam", bam.getIdbam());
        atendimento.put("data", bam.getData());
        atendimento.put("hora", bam.getHora());
        atendimento.put("unidade", bam.getUnidade());
        atendimento.put("risco", rotuloRisco(bam));
        atendimento.put("internar", bam.isInternar());
        atendimento.put("darAlta", bam.isDarAlta());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("idbam", idbam);
        response.put("encontrado", true);
        response.put("status", pendencias == 0 ? "CONFORME" : "PENDENTE");
        response.put("score", score);
        response.put("paciente", pacienteResumo);
        response.put("atendimento", atendimento);
        response.put("cards", cards);
        response.put("pendencias", pendenciasOperacionaisAtivas);
        response.put("pendenciasAssinatura", pendenciasAssinaturaAtivas);
        response.put("pendenciasTratadas", pendenciasTratadas);
        // Informativo: nao entra no score/status (a fila calcula por outro caminho
        // e ficaria divergente). Resolve-se no atendimento, nao por "dar baixa".
        response.put("pendenciasSeguranca", pendenciasSegurancaPaciente(bam));
        response.put("resumoOperacional", resumo);
        response.put("conformidadeAssinatura", conformidade);
        response.put("totalEventos", timeline.size());
        response.put("totalPedidos", pedidosMedicos.size());
        response.put("totalPrescricoes", prescricaoItens.size());
        response.put("links", List.of(
                Map.of("label", "Jornada completa", "to", "/base2/jornada-pa?bam=" + idbam),
                Map.of("label", "Historico do paciente", "to", "/base2/historico-paciente?bam=" + idbam),
                Map.of("label", "Ciclo de medicacao", "to", "/base2/ciclo-medicacao?bam=" + idbam)
        ));
        return response;
    }

    /**
     * Valor critico de exame sem ciencia e medicamento de uso continuo sem decisao
     * de reconciliacao. Falha aqui nunca derruba a conformidade.
     */
    List<Map<String, Object>> pendenciasSegurancaPaciente(Bam bam) {
        List<Map<String, Object>> lista = new ArrayList<>();
        if (bam == null) return lista;
        try {
            if (resultadoCriticoService != null) {
                resultadoCriticoService.listarPorBam(bam.getIdbam()).stream()
                        .filter(c -> !c.ciente())
                        .forEach(c -> lista.add(pendenciaSeguranca(
                                "Valor critico sem ciencia: " + c.exame() + " " + c.valor()
                                        + (c.unidadeMedida() == null ? "" : " " + c.unidadeMedida()),
                                "Registrar ciencia e conduta pelo selo de valor critico no atendimento.")));
            }
            Integer idpaciente = bam.getPaciente() == null ? null : bam.getPaciente().getIdpaciente();
            if (reconciliacaoService != null && idpaciente != null && idpaciente > 0) {
                reconciliacaoService.listar(bam.getIdbam(), idpaciente).stream()
                        .filter(r -> r.get("decisao") == null)
                        .forEach(r -> lista.add(pendenciaSeguranca(
                                "Reconciliacao pendente: " + r.get("medicamento"),
                                "Decidir manter, suspender ou substituir na prescricao estruturada.")));
            }
        } catch (RuntimeException e) {
            LOG.warnf("Nao foi possivel montar pendencias de seguranca do BAM %d: %s", bam.getIdbam(), e.getMessage());
        }
        return lista;
    }

    List<Map<String, Object>> assinaturasAtivas(List<Map<String, Object>> documentos,
            Map<String, ConformidadePendenciaBaixa> baixas) {
        return documentos.stream()
                .map(item -> {
                    Map<String, Object> pendencia = new LinkedHashMap<>(item);
                    String titulo = String.valueOf(item.getOrDefault("titulo", item.getOrDefault("tipo", "Documento clinico")));
                    pendencia.put("titulo", titulo);
                    pendencia.put("tipoPendencia", "Assinatura");
                    pendencia.put("chavePendencia", chavePendencia("Assinatura", titulo));
                    return pendencia;
                })
                .filter(item -> !conformidadePendenciaBaixaService.assinaturaBaixada(baixas, item))
                .toList();
    }

    // O total de assinaturas conta so os documentos que continuam na lista depois das baixas.
    List<Map<String, Object>> operacionaisAtivas(List<String> titulos, int assinaturasAtivas,
            Map<String, ConformidadePendenciaBaixa> baixas) {
        List<Map<String, Object>> ativas = new ArrayList<>();
        for (String titulo : titulos) {
            if (titulo != null && titulo.endsWith(TITULO_TOTAL_ASSINATURAS)) {
                if (assinaturasAtivas > 0) ativas.add(pendencia("Operacional", assinaturasAtivas + TITULO_TOTAL_ASSINATURAS));
                continue;
            }
            Map<String, Object> item = pendencia("Operacional", titulo);
            if (!conformidadePendenciaBaixaService.estaBaixada(baixas, String.valueOf(item.get("chavePendencia")))) {
                ativas.add(item);
            }
        }
        return ativas;
    }

    private Map<String, Object> pendenciaSeguranca(String titulo, String orientacao) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("titulo", titulo);
        item.put("tipoPendencia", "Seguranca do paciente");
        item.put("orientacao", orientacao);
        return item;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> montarConformidadeAtendimentoFila(Bam bam, long totalEventos,
            List<Map<String, Object>> faturamentoItens) {
        int idbam = bam.getIdbam();
        List<PrescricaoItemEstruturado> prescricaoItens = prescricaoItemEstruturadoService.listarPorBam(idbam, false);
        List<PedidoMedico2> pedidosMedicos = pedidoMedico2Service.filtarBam(idbam);
        Map<String, Object> conformidade = assinaturaConformidadeService.conformidadePorBam(idbam);
        Map<String, Object> resumo = montarResumoOperacional(bam, prescricaoItens, pedidosMedicos, conformidade, faturamentoItens);

        List<String> pendenciasOperacionais = (List<String>) resumo.getOrDefault("pendencias", List.of());
        List<Map<String, Object>> pendenciasAssinatura =
                (List<Map<String, Object>>) conformidade.getOrDefault("pendencias", List.of());
        Map<String, ConformidadePendenciaBaixa> baixas =
                conformidadePendenciaBaixaService.ultimasPorChave(idbam);
        List<Map<String, Object>> pendenciasAssinaturaAtivas = assinaturasAtivas(pendenciasAssinatura, baixas);
        List<Map<String, Object>> pendenciasOperacionaisAtivas =
                operacionaisAtivas(pendenciasOperacionais, pendenciasAssinaturaAtivas.size(), baixas);

        List<Map<String, Object>> cards = new ArrayList<>();
        cards.add(card("assinatura", "Assinaturas", numeroResumo(resumo, "assinaturasPendentes"),
                numeroResumo(resumo, "assinaturasPendentes") == 0 ? "OK" : "PENDENTE",
                "Documento clinico pendente compromete nao repudio."));
        cards.add(card("exames", "Exames e pedidos", numeroResumo(resumo, "pedidosPendentes"),
                numeroResumo(resumo, "pedidosPendentes") == 0 ? "OK" : "PENDENTE",
                "Pedido sem conclusao operacional."));
        cards.add(card("medicacao", "Medicacao", numeroResumo(resumo, "medicacoesPendentes")
                        + numeroResumo(resumo, "medicacoesPendentesFarmacia")
                        + numeroResumo(resumo, "medicacoesPendentesRecebimento"),
                numeroResumo(resumo, "medicacoesPendentes")
                        + numeroResumo(resumo, "medicacoesPendentesFarmacia")
                        + numeroResumo(resumo, "medicacoesPendentesRecebimento") == 0 ? "OK" : "PENDENTE",
                "Fluxo de prescricao, dispensacao, recebimento e checagem."));
        cards.add(card("faturamento", "Faturamento", numeroResumo(resumo, "faturamentoReal"),
                numeroResumo(resumo, "faturamentoPendentes") == 0 ? "OK" : "PENDENTE",
                "Procedimento SUS/BPA real vinculado ao BAM."));
        cards.add(card("prontuario", "Prontuario", totalEventos,
                totalEventos == 0 ? "ATENCAO" : "OK",
                "Eventos clinicos e operacionais encontrados no BAM."));

        int pendencias = pendenciasOperacionaisAtivas.size() + pendenciasAssinaturaAtivas.size();
        int checks = cards.size();
        long cardsPendentes = cards.stream().filter(item -> !"OK".equals(item.get("status"))).count();
        int score = (int) Math.max(0, Math.round(((checks - cardsPendentes) * 100.0) / checks));

        Map<String, Object> pacienteResumo = new LinkedHashMap<>();
        pacienteResumo.put("idpaciente", bam.getPaciente() == null ? null : bam.getPaciente().getIdpaciente());
        pacienteResumo.put("nome", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());

        Map<String, Object> atendimento = new LinkedHashMap<>();
        atendimento.put("idbam", bam.getIdbam());
        atendimento.put("data", bam.getData());
        atendimento.put("hora", bam.getHora());
        atendimento.put("unidade", bam.getUnidade());
        atendimento.put("risco", rotuloRisco(bam));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("idbam", idbam);
        response.put("encontrado", true);
        response.put("status", pendencias == 0 ? "CONFORME" : "PENDENTE");
        response.put("score", score);
        response.put("paciente", pacienteResumo);
        response.put("atendimento", atendimento);
        response.put("pendencias", pendenciasOperacionaisAtivas);
        response.put("pendenciasAssinatura", pendenciasAssinaturaAtivas);
        response.put("links", List.of(
                Map.of("label", "Jornada completa", "to", "/base2/jornada-pa?bam=" + idbam),
                Map.of("label", "Historico do paciente", "to", "/base2/historico-paciente?bam=" + idbam),
                Map.of("label", "Ciclo de medicacao", "to", "/base2/ciclo-medicacao?bam=" + idbam)
        ));
        return response;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> montarFilaConformidade(
            LocalDate inicio,
            LocalDate fim,
            String unidade,
            String risco,
            String status,
            int limite) {
        LocalDate dataInicio = inicio == null ? LocalDate.now() : inicio;
        LocalDate dataFim = fim == null ? dataInicio : fim;
        if (dataFim.isBefore(dataInicio)) {
            LocalDate temp = dataInicio;
            dataInicio = dataFim;
            dataFim = temp;
        }

        String filtroStatus = status == null || status.isBlank() ? "TODOS" : status.trim().toUpperCase();
        String filtroRisco = risco == null || risco.isBlank() ? "TODOS" : risco.trim();
        boolean filtrarRisco = !"TODOS".equalsIgnoreCase(filtroRisco);

        List<Map<String, Object>> itens = new ArrayList<>();
        // Pendencia se procura no periodo inteiro; olhar so os ultimos BAMs escondia as mais antigas.
        int maximo = normalizarLimite(limite);
        List<Integer> ids = "PENDENTE".equals(filtroStatus) || "ATENCAO".equals(filtroStatus)
                ? listarBamsComPossivelPendencia(dataInicio, dataFim, unidade)
                : listarBamsLimitados(dataInicio, dataFim, unidade, limite).stream().map(Bam::getIdbam).toList();
        int examinados = 0;
        int conformes = 0;
        int pendentes = 0;
        int atencao = 0;

        for (int pos = 0; pos < ids.size() && itens.size() < maximo; pos += LOTE_FILA) {
            List<Integer> bamIds = ids.subList(pos, Math.min(ids.size(), pos + LOTE_FILA));
            List<Bam> bams = carregarBams(bamIds);
            Map<Integer, Long> eventosPorBam = contarEventosEmLote(bamIds);
            // Uma leitura para a fila toda: "afaturar" tem milhoes de linhas.
            Map<Integer, List<Map<String, Object>>> faturamentoPorBam = listarFaturamentoBams(bamIds).stream()
                    .collect(java.util.stream.Collectors.groupingBy(item -> (int) numero(item.get("bam"))));
            for (Bam bam : bams) {
                if (itens.size() >= maximo) break;
                examinados++;
                try {
                    if (filtrarRisco && !riscoCorresponde(bam, filtroRisco)) continue;

                    Map<String, Object> conformidade = montarConformidadeAtendimentoFila(
                            bam,
                            eventosPorBam.getOrDefault(bam.getIdbam(), 0L),
                            faturamentoPorBam.getOrDefault(bam.getIdbam(), List.of()));
                    if (Boolean.FALSE.equals(conformidade.get("encontrado"))) continue;

                    String statusBam = String.valueOf(conformidade.getOrDefault("status", "PENDENTE")).toUpperCase();
                    int score = (int) numero(conformidade.get("score"));
                    if ("CONFORME".equals(statusBam)) conformes++;
                    else if (score >= 75) atencao++;
                    else pendentes++;

                    if (!"TODOS".equals(filtroStatus)) {
                        boolean manter = filtroStatus.equals(statusBam)
                                || ("ATENCAO".equals(filtroStatus) && score >= 75 && !"CONFORME".equals(statusBam))
                                || ("PENDENTE".equals(filtroStatus) && !"CONFORME".equals(statusBam));
                        if (!manter) continue;
                    }

                    Map<String, Object> atendimento = (Map<String, Object>) conformidade.getOrDefault("atendimento", Map.of());
                    Map<String, Object> paciente = (Map<String, Object>) conformidade.getOrDefault("paciente", Map.of());
                    List<?> pendenciasOperacionais = (List<?>) conformidade.getOrDefault("pendencias", List.of());
                    List<?> pendenciasAssinatura = (List<?>) conformidade.getOrDefault("pendenciasAssinatura", List.of());

                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("idbam", bam.getIdbam());
                    item.put("paciente", paciente.getOrDefault("nome", ""));
                    item.put("idpaciente", paciente.get("idpaciente"));
                    item.put("data", atendimento.get("data"));
                    item.put("hora", atendimento.get("hora"));
                    item.put("unidade", atendimento.get("unidade"));
                    item.put("risco", atendimento.get("risco"));
                    item.put("status", statusBam);
                    item.put("score", score);
                    item.put("pendencias", pendenciasOperacionais.size() + pendenciasAssinatura.size());
                    item.put("pendenciasOperacionais", pendenciasOperacionais.size());
                    item.put("pendenciasAssinatura", pendenciasAssinatura.size());
                    Map<String, Integer> contagem = contarPendenciasPorTitulo(pendenciasOperacionais, pendenciasAssinatura);
                    item.put("resumoPendencias", contagem.keySet().stream().limit(4).toList());
                    item.put("contagemPendencias", contagem);
                    item.put("links", conformidade.getOrDefault("links", List.of()));
                    itens.add(item);
                } catch (Exception e) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("idbam", bam.getIdbam());
                    item.put("paciente", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());
                    item.put("data", bam.getData());
                    item.put("hora", bam.getHora());
                    item.put("unidade", bam.getUnidade());
                    item.put("risco", rotuloRisco(bam));
                    item.put("status", "ATENCAO");
                    item.put("score", 0);
                    item.put("pendencias", 1);
                    item.put("resumoPendencias", List.of("Falha ao consolidar conformidade do BAM"));
                    itens.add(item);
                    atencao++;
                }
            }
        }

        itens.sort(Comparator
                .comparingLong((Map<String, Object> item) -> prioridadeConformidade(item)).reversed()
                .thenComparing(item -> String.valueOf(item.getOrDefault("data", "")), Comparator.reverseOrder())
                .thenComparing(item -> String.valueOf(item.getOrDefault("hora", "")), Comparator.reverseOrder()));

        Map<String, Object> filtros = new LinkedHashMap<>();
        filtros.put("inicio", dataInicio);
        filtros.put("fim", dataFim);
        filtros.put("unidade", unidade == null || unidade.isBlank() ? "TODAS" : unidade);
        filtros.put("risco", filtroRisco);
        filtros.put("status", filtroStatus);
        filtros.put("limite", normalizarLimite(limite));

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("temMais", examinados < ids.size());
        resumo.put("total", itens.size());
        resumo.put("conformes", conformes);
        resumo.put("pendentes", pendentes);
        resumo.put("atencao", atencao);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filtros", filtros);
        response.put("resumo", resumo);
        response.put("itens", itens);
        return response;
    }

    public Map<String, Object> montarFilaPendenciasRapida(
            LocalDate inicio,
            LocalDate fim,
            String unidade,
            String risco,
            String status,
            int limite) {
        return montarFilaPendenciasRapida(inicio, fim, unidade, risco, status, limite, null);
    }

    // Com "busca" (BAM, prontuario ou nome) o periodo e ignorado: procura em todo o
    // historico da unidade, para achar o atendimento antigo de um paciente.
    public Map<String, Object> montarFilaPendenciasRapida(
            LocalDate inicio,
            LocalDate fim,
            String unidade,
            String risco,
            String status,
            int limite,
            String busca) {
        LocalDate dataInicio = inicio == null ? LocalDate.now() : inicio;
        LocalDate dataFim = fim == null ? dataInicio : fim;
        if (dataFim.isBefore(dataInicio)) {
            LocalDate temp = dataInicio;
            dataInicio = dataFim;
            dataFim = temp;
        }

        String filtroStatus = status == null || status.isBlank() ? "PENDENTE" : status.trim().toUpperCase();
        String filtroRisco = risco == null || risco.isBlank() ? "TODOS" : risco.trim();
        boolean filtrarRisco = !"TODOS".equalsIgnoreCase(filtroRisco);
        String termoBusca = busca == null ? "" : busca.trim();

        List<Bam> bams = termoBusca.isEmpty()
                ? listarBamsLimitados(dataInicio, dataFim, unidade, limite)
                : listarBamsPorBusca(termoBusca, unidade, limite);
        return montarFilaRapidaDeBams(bams, dataInicio, dataFim, unidade, filtroRisco, filtroStatus, limite, termoBusca);
    }

    private Map<String, Object> montarFilaRapidaDeBams(
            List<Bam> bams,
            LocalDate dataInicio,
            LocalDate dataFim,
            String unidade,
            String filtroRisco,
            String filtroStatus,
            int limite,
            String termoBusca) {
        boolean filtrarRisco = !"TODOS".equalsIgnoreCase(filtroRisco);
        List<Integer> bamIds = bams.stream().map(Bam::getIdbam).toList();
        // Pendencia ja baixada nao volta para a fila (igual ao detalhe do BAM e ao painel executivo).
        Map<Integer, Map<String, ConformidadePendenciaBaixa>> baixasPorBam = bamIds.isEmpty() ? Map.of()
                : conformidadePendenciaBaixaService.ultimasPorChaveEmLote(bamIds);
        Map<Integer, Long> eventosPorBam = contarEventosEmLote(bamIds);
        Map<Integer, Long> pedidosPorBam = new LinkedHashMap<>();
        Map<Integer, Long> dosesPorBam = new LinkedHashMap<>();
        if (!bamIds.isEmpty()) {
            somarEventos(SQL_PEDIDOS_PENDENTES, bamIds, pedidosPorBam);
            somarEventos(SQL_DOSES_PENDENTES, bamIds, dosesPorBam);
        }
        Map<Integer, Long> faturamentoPorBam = contarFaturamentoPorBam(bamIds);

        List<Map<String, Object>> itens = new ArrayList<>();
        int conformes = 0;
        int pendentes = 0;
        int atencao = 0;
        long somaScore = 0;

        for (Bam bam : bams) {
            if (filtrarRisco && !riscoCorresponde(bam, filtroRisco)) continue;

            long eventos = eventosPorBam.getOrDefault(bam.getIdbam(), 0L);
            Map<String, ConformidadePendenciaBaixa> baixasDoBam = baixasPorBam.getOrDefault(bam.getIdbam(), Map.of());
            List<String> resumoPendencias = resumoPendenciasRapido(bam, eventos,
                    pedidosPorBam.getOrDefault(bam.getIdbam(), 0L), dosesPorBam.getOrDefault(bam.getIdbam(), 0L),
                    faturamentoPorBam.getOrDefault(bam.getIdbam(), 0L)).stream()
                    .filter(titulo -> !conformidadePendenciaBaixaService.estaBaixada(baixasDoBam, chavePendencia("Operacional", titulo)))
                    .toList();
            String statusBam = resumoPendencias.isEmpty() ? "CONFORME" : "PENDENTE";
            int score = scoreRapido(resumoPendencias.size(), eventos == 0);
            somaScore += score;

            if ("CONFORME".equals(statusBam)) conformes++;
            else if (score >= 75) atencao++;
            else pendentes++;

            if (!"TODOS".equals(filtroStatus)) {
                boolean manter = filtroStatus.equals(statusBam)
                        || ("ATENCAO".equals(filtroStatus) && score >= 75 && !"CONFORME".equals(statusBam))
                        || ("PENDENTE".equals(filtroStatus) && !"CONFORME".equals(statusBam));
                if (!manter) continue;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("idbam", bam.getIdbam());
            item.put("paciente", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());
            item.put("idpaciente", bam.getPaciente() == null ? null : bam.getPaciente().getIdpaciente());
            item.put("data", bam.getData());
            item.put("hora", bam.getHora());
            item.put("unidade", bam.getUnidade());
            item.put("risco", rotuloRisco(bam));
            item.put("status", statusBam);
            item.put("score", score);
            item.put("pendencias", resumoPendencias.size());
            item.put("pendenciasOperacionais", resumoPendencias.size());
            item.put("pendenciasAssinatura", 0);
            item.put("resumoPendencias", resumoPendencias);
            item.put("links", List.of(
                    Map.of("label", "Jornada completa", "to", "/base2/jornada-pa?bam=" + bam.getIdbam()),
                    Map.of("label", "Historico do paciente", "to", "/base2/historico-paciente?bam=" + bam.getIdbam()),
                    Map.of("label", "Ciclo de medicacao", "to", "/base2/ciclo-medicacao?bam=" + bam.getIdbam())
            ));
            itens.add(item);
        }

        itens.sort(Comparator
                .comparingLong((Map<String, Object> item) -> prioridadeConformidade(item)).reversed()
                .thenComparing(item -> String.valueOf(item.getOrDefault("data", "")), Comparator.reverseOrder())
                .thenComparing(item -> String.valueOf(item.getOrDefault("hora", "")), Comparator.reverseOrder()));

        Map<String, Object> filtros = new LinkedHashMap<>();
        filtros.put("inicio", dataInicio);
        filtros.put("fim", dataFim);
        filtros.put("unidade", unidade == null || unidade.isBlank() ? "TODAS" : unidade);
        filtros.put("risco", filtroRisco);
        filtros.put("status", filtroStatus);
        filtros.put("limite", normalizarLimite(limite));
        filtros.put("modo", "RAPIDO");
        filtros.put("busca", termoBusca);

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("total", itens.size());
        int analisados = conformes + pendentes + atencao;
        resumo.put("analisados", analisados);
        // Media de TODOS os BAMs analisados (a lista traz so os pendentes). Arredonda para baixo: 100% so sem pendencia.
        resumo.put("scoreMedio", analisados == 0 ? null : somaScore / analisados);
        resumo.put("conformes", conformes);
        resumo.put("pendentes", pendentes);
        resumo.put("atencao", atencao);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filtros", filtros);
        response.put("resumo", resumo);
        response.put("itens", itens);
        return response;
    }

    public Map<String, Object> montarResumoExecutivoConformidade(
            LocalDate inicio,
            LocalDate fim,
            String unidade,
            int limitePendencias,
            int limiteBaixas) {
        return montarResumoExecutivoConformidade(inicio, fim, unidade, limitePendencias, limiteBaixas, false);
    }

    public Map<String, Object> montarResumoExecutivoConformidade(
            LocalDate inicio,
            LocalDate fim,
            String unidade,
            int limitePendencias,
            int limiteBaixas,
            boolean refresh) {
        long inicioGeral = System.nanoTime();
        Map<String, Object> desempenho = new LinkedHashMap<>();
        LocalDate dataInicio = inicio == null ? LocalDate.now() : inicio;
        LocalDate dataFim = fim == null ? dataInicio : fim;
        if (dataFim.isBefore(dataInicio)) {
            LocalDate temp = dataInicio;
            dataInicio = dataFim;
            dataFim = temp;
        }
        int limitePendenciasNormalizado = normalizarLimite(limitePendencias);
        // Teto de 200 como no relatorio de baixas: com 50 faltava baixa em "Sem baixa" e "Baixas hoje".
        int limiteBaixasNormalizado = limiteBaixas <= 0 ? 50 : Math.min(limiteBaixas, 200);
        String unidadeNormalizada = unidade == null || unidade.isBlank() ? "TODAS" : unidade.split(":")[0].trim();
        String cacheKey = String.join("|",
                "executivo",
                String.valueOf(dataInicio),
                String.valueOf(dataFim),
                unidadeNormalizada.toUpperCase(),
                String.valueOf(limitePendenciasNormalizado),
                String.valueOf(limiteBaixasNormalizado));

        if (!refresh) {
            CacheEntry cached = resumoExecutivoCache.get(cacheKey);
            if (cached != null && !cached.expirado()) {
                return respostaCache(cached, true);
            }
        }

        long inicioEtapa = System.nanoTime();
        // Analisa o periodo inteiro (consulta leve). Antes eram so os 30 BAMs mais
        // recentes, e por isso Hoje, 7 ou 30 dias davam o mesmo resultado.
        Map<String, Object> pendencias = montarFilaRapidaDeBams(
                listarBamsExecutivo(dataInicio, dataFim, unidadeNormalizada),
                dataInicio,
                dataFim,
                unidadeNormalizada,
                "TODOS",
                "PENDENTE",
                limitePendenciasNormalizado,
                "");
        desempenho.put("bamsAnalisados", numero(((Map<?, ?>) pendencias.getOrDefault("resumo", Map.of())).get("analisados")));
        desempenho.put("pendenciasMs", msDesde(inicioEtapa));

        inicioEtapa = System.nanoTime();
        Map<String, Object> baixas = pendenciaBaixaService.relatorio(dataInicio, dataFim, unidadeNormalizada, limiteBaixasNormalizado);
        desempenho.put("baixasMs", msDesde(inicioEtapa));

        inicioEtapa = System.nanoTime();
        List<Map<String, Object>> fila = listaMap(pendencias.get("itens"));
        List<Map<String, Object>> registrosBaixas = listaMap(baixas.get("itens"));
        LocalDate hoje = LocalDate.now();

        long pendenciasAbertas = 0;
        List<Long> idades = new ArrayList<>();
        Map<String, Map<String, Object>> regrasSla = new LinkedHashMap<>();
        long foraPrazo = 0;
        Map<String, Long> porCategoria = new LinkedHashMap<>();
        Map<String, Long> porResponsavelSla = new LinkedHashMap<>();
        List<Map<String, Object>> criticos = new ArrayList<>();
        List<Map<String, Object>> pendentes = new ArrayList<>();

        for (Map<String, Object> item : fila) {
            long totalPendencias = numero(item.get("pendencias"));
            long score = numero(item.get("score"));
            long idadeMinutos = idadeAbertaMinutos(item);
            Map<String, Object> sla = slaAtendimento(item, idadeMinutos, unidade, regrasSla);
            idades.add(idadeMinutos);
            item.put("sla", sla);
            pendenciasAbertas += totalPendencias;

            if (Boolean.TRUE.equals(sla.get("foraPrazo"))) {
                foraPrazo++;
            }
            String responsavelSla = String.valueOf(sla.getOrDefault("responsavel", "Coordenacao PA"));
            if (totalPendencias > 0) {
                porResponsavelSla.put(responsavelSla, porResponsavelSla.getOrDefault(responsavelSla, 0L) + 1L);
            }

            if (totalPendencias > 0) {
                pendentes.add(item);
            }
            if (score < 75 || totalPendencias >= 3) {
                criticos.add(item);
            }

            for (Object pendencia : lista(item.get("resumoPendencias"))) {
                String categoria = categoriaDaPendencia(String.valueOf(pendencia));
                porCategoria.put(categoria, porCategoria.getOrDefault(categoria, 0L) + 1L);
            }
        }

        List<Map<String, Object>> semBaixa = criticos.stream()
                .filter(item -> registrosBaixas.stream().noneMatch(baixa -> numero(baixa.get("idbam")) == numero(item.get("idbam"))))
                .toList();
        List<Map<String, Object>> baixasHoje = registrosBaixas.stream()
                .filter(item -> hoje.equals(dataCriacao(item.get("criadoEm"))))
                .sorted(Comparator.comparing(item -> String.valueOf(((Map<String, Object>) item).getOrDefault("criadoEm", ""))).reversed())
                .toList();
        List<Map<String, Object>> foraSla = fila.stream()
                .filter(item -> {
                    Object slaValue = item.get("sla");
                    return slaValue instanceof Map<?, ?> sla && Boolean.TRUE.equals(sla.get("foraPrazo"));
                })
                .sorted(Comparator
                        .comparingLong((Map<String, Object> item) -> prioridadeSla(item)).reversed()
                        .thenComparing(Comparator.comparingLong((Map<String, Object> item) -> numero(item.get("pendencias"))).reversed()))
                .toList();

        pendentes.sort(Comparator
                .comparingLong((Map<String, Object> item) -> prioridadeSla(item)).reversed()
                .thenComparing(Comparator.comparingLong((Map<String, Object> item) -> numero(item.get("pendencias"))).reversed())
                .thenComparing(item -> numero(item.get("score"))));
        criticos.sort(Comparator
                .comparingLong((Map<String, Object> item) -> prioridadeSla(item)).reversed()
                .thenComparingLong(item -> numero(item.get("score"))));
        List<Map<String, Object>> semBaixaOrdenados = new ArrayList<>(semBaixa);
        semBaixaOrdenados.sort(Comparator
                .comparingLong((Map<String, Object> item) -> prioridadeSla(item)).reversed()
                .thenComparingLong(item -> numero(item.get("score"))));

        Map<String, Long> porResponsavel = contarPorCampo(registrosBaixas, "responsavel", "Sem responsavel");
        Map<String, Long> porStatus = contarPorCampo(registrosBaixas, "status", "Sem status");

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("scoreMedio", ((Map<?, ?>) pendencias.get("resumo")).get("scoreMedio"));
        kpis.put("pendenciasAbertas", pendenciasAbertas);
        kpis.put("casosCriticos", criticos.size());
        kpis.put("semBaixa", semBaixa.size());
        kpis.put("baixasHoje", baixasHoje.size());
        // Mediana: um unico BAM antigo puxava a media para varios dias.
        Long idadeTipica = TemposPaService.resumir(idades).mediana();
        kpis.put("tempoMedioAberto", idadeTipica == null ? 0 : idadeTipica);
        kpis.put("foraPrazo", foraPrazo);

        Map<String, Object> listas = new LinkedHashMap<>();
        listas.put("pendencias", limitar(pendentes, 8));
        listas.put("foraSla", limitar(foraSla, 8));
        listas.put("criticos", limitar(criticos, 8));
        listas.put("semBaixa", limitar(semBaixaOrdenados, 8));
        listas.put("baixasHoje", limitar(baixasHoje, 8));

        Map<String, Object> analise = new LinkedHashMap<>();
        analise.put("kpis", kpis);
        analise.put("porCategoria", ordenarContagem(porCategoria));
        analise.put("porResponsavel", limitarEntradas(ordenarContagem(porResponsavel), 5));
        analise.put("porResponsavelSla", ordenarContagem(porResponsavelSla));
        analise.put("porStatus", ordenarContagem(porStatus));
        analise.put("listas", listas);

        Map<String, Object> filtros = new LinkedHashMap<>();
        filtros.put("inicio", dataInicio);
        filtros.put("fim", dataFim);
        filtros.put("unidade", unidadeNormalizada);
        filtros.put("limitePendencias", limitePendenciasNormalizado);
        filtros.put("limiteBaixas", limiteBaixasNormalizado);

        long totalMs = msDesde(inicioGeral);
        desempenho.put("analiseMs", msDesde(inicioEtapa));
        desempenho.put("totalMs", totalMs);
        desempenho.put("limiarLentoMs", RESUMO_EXECUTIVO_LENTO_MS);
        desempenho.put("geradoEm", LocalDateTime.now());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filtros", filtros);
        response.put("pendencias", pendencias);
        response.put("baixas", baixas);
        response.put("analise", analise);
        response.put("desempenho", desempenho);
        response.put("cache", cacheInfo(false, 0));
        resumoExecutivoCache.put(cacheKey, new CacheEntry(response, Instant.now()));
        if (totalMs > RESUMO_EXECUTIVO_LENTO_MS) {
            LOG.warnf("Resumo executivo de conformidade lento: %dms unidade=%s inicio=%s fim=%s etapas=%s",
                    totalMs,
                    unidadeNormalizada,
                    dataInicio,
                    dataFim,
                    desempenho);
        }
        return response;
    }

    public void limparCacheConformidade() {
        resumoExecutivoCache.clear();
    }

    private Map<String, Object> respostaCache(CacheEntry cached, boolean hit) {
        Map<String, Object> response = new LinkedHashMap<>(cached.response());
        response.put("cache", cacheInfo(hit, Duration.between(cached.criadoEm(), Instant.now()).toSeconds()));
        return response;
    }

    private Map<String, Object> cacheInfo(boolean hit, long idadeSegundos) {
        Map<String, Object> cache = new LinkedHashMap<>();
        cache.put("hit", hit);
        cache.put("ttlSegundos", RESUMO_EXECUTIVO_CACHE_TTL.toSeconds());
        cache.put("idadeSegundos", idadeSegundos);
        cache.put("geradoEm", LocalDateTime.now());
        return cache;
    }

    private long msDesde(long inicioNano) {
        return Math.max(0L, Duration.ofNanos(System.nanoTime() - inicioNano).toMillis());
    }

    private record CacheEntry(Map<String, Object> response, Instant criadoEm) {
        boolean expirado() {
            return Duration.between(criadoEm, Instant.now()).compareTo(RESUMO_EXECUTIVO_CACHE_TTL) > 0;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listaMap(Object value) {
        if (value instanceof List<?> list) {
            return list.stream()
                    .filter(Map.class::isInstance)
                    .map(item -> (Map<String, Object>) item)
                    .toList();
        }
        return List.of();
    }

    private List<?> lista(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private long idadeAbertaMinutos(Map<String, Object> item) {
        String dataTexto = String.valueOf(item.getOrDefault("data", ""));
        String horaTexto = String.valueOf(item.getOrDefault("hora", "00:00"));
        if (dataTexto.isBlank() || "null".equalsIgnoreCase(dataTexto)) return 0;
        try {
            LocalDate data = LocalDate.parse(dataTexto.substring(0, Math.min(10, dataTexto.length())));
            LocalTime hora = LocalTime.parse(horaTexto.substring(0, Math.min(5, horaTexto.length())));
            return Math.max(0, Duration.between(LocalDateTime.of(data, hora), LocalDateTime.now()).toMinutes());
        } catch (Exception e) {
            return 0;
        }
    }

    private LocalDate dataCriacao(Object value) {
        if (value instanceof LocalDateTime dataHora) return dataHora.toLocalDate();
        if (value instanceof LocalDate data) return data;
        String texto = String.valueOf(value);
        if (texto.length() < 10) return null;
        try {
            return LocalDate.parse(texto.substring(0, 10));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String categoriaDaPendencia(String pendencia) {
        String value = pendencia == null ? "" : pendencia.toUpperCase();
        if (value.contains("ASSINATURA") || value.contains("DOCUMENTO")) return "Assinatura";
        // Prescricao parada e do fluxo de medicacao (medico/enfermagem), nao "Operacional".
        if (value.contains("MEDICACAO") || value.contains("CHECAGEM") || value.contains("RECEBIMENTO")
                || value.contains("PRESCRICAO")) return "Medicacao";
        if (value.contains("FARMACIA") || value.contains("DISPENSACAO")) return "Farmacia";
        if (value.contains("FATURAMENTO") || value.contains("PROCEDIMENTO")) return "Faturamento";
        if (value.contains("PEDIDO") || value.contains("EXAME")) return "Pedidos";
        if (value.contains("TRIAGEM") || value.contains("RISCO")) return "Triagem";
        return "Operacional";
    }

    private Map<String, Object> slaAtendimento(Map<String, Object> item, long idadeMinutos, String unidade,
            Map<String, Map<String, Object>> regrasSla) {
        List<?> pendencias = lista(item.get("resumoPendencias"));
        Map<String, Object> pior = null;
        long maiorAtraso = Long.MIN_VALUE;

        if (pendencias.isEmpty() && numero(item.get("pendencias")) > 0) {
            pendencias = List.of("Pendencia operacional");
        }

        for (Object pendencia : pendencias) {
            Map<String, Object> regra = regraSlaPendencia(String.valueOf(pendencia), unidade, regrasSla);
            long slaMinutos = numero(regra.get("slaMinutos"));
            long atraso = idadeMinutos - slaMinutos;
            if (pior == null || atraso > maiorAtraso) {
                maiorAtraso = atraso;
                pior = new LinkedHashMap<>(regra);
                pior.put("titulo", String.valueOf(pendencia));
            }
        }

        if (pior == null) {
            pior = regraSlaPendencia("Pendencia operacional", unidade, regrasSla);
            pior.put("titulo", "Sem pendencia aberta");
        }

        long slaMinutos = numero(pior.get("slaMinutos"));
        long atrasoMinutos = Math.max(0, idadeMinutos - slaMinutos);
        pior.put("idadeMinutos", idadeMinutos);
        pior.put("atrasoMinutos", atrasoMinutos);
        pior.put("foraPrazo", atrasoMinutos > 0 && numero(item.get("pendencias")) > 0);
        pior.put("status", Boolean.TRUE.equals(pior.get("foraPrazo")) ? "FORA_PRAZO" : "NO_PRAZO");
        return pior;
    }

    private Map<String, Object> regraSlaPendencia(String pendencia, String unidade, Map<String, Map<String, Object>> regrasSla) {
        String categoria = categoriaDaPendencia(pendencia);
        Map<String, Object> regra = new LinkedHashMap<>(regrasSla.computeIfAbsent(categoria,
                chave -> configuracaoConformidadeSlaService.regraPara(unidade, chave)));
        regra.put("categoria", categoria);
        return regra;
    }

    @SuppressWarnings("unchecked")
    private long prioridadeSla(Map<String, Object> item) {
        Object slaValue = item.get("sla");
        if (!(slaValue instanceof Map<?, ?> sla)) return 0;
        long atraso = numero(((Map<String, Object>) sla).get("atrasoMinutos"));
        return Boolean.TRUE.equals(sla.get("foraPrazo")) ? atraso + 100_000 : 0;
    }

    private Map<String, Long> contarPorCampo(List<Map<String, Object>> itens, String campo, String padrao) {
        Map<String, Long> result = new LinkedHashMap<>();
        for (Map<String, Object> item : itens) {
            String chave = String.valueOf(item.getOrDefault(campo, "")).trim();
            if (chave.isBlank() || "null".equalsIgnoreCase(chave)) chave = padrao;
            result.put(chave, result.getOrDefault(chave, 0L) + 1L);
        }
        return result;
    }

    private List<Map<String, Object>> limitar(List<Map<String, Object>> itens, int limite) {
        return itens.stream().limit(Math.max(0, limite)).toList();
    }

    private List<Map<String, Object>> ordenarContagem(Map<String, Long> contagem) {
        return contagem.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("label", entry.getKey());
                    item.put("total", entry.getValue());
                    return item;
                })
                .toList();
    }

    private List<Map<String, Object>> limitarEntradas(List<Map<String, Object>> itens, int limite) {
        return itens.stream().limit(Math.max(0, limite)).toList();
    }

    // Mesmo criterio e mesmos textos do detalhe do BAM (montarResumoOperacional): a baixa e casada pelo titulo.
    // prescricao.feito nao serve: nenhum fluxo grava a coluna, e toda prescricao virava pendencia para sempre.
    private static final String SQL_PEDIDOS_PENDENTES = "SELECT bam, count(*) FROM pedidomedico2 WHERE bam IN (:bamIds) "
            + "AND efetuado = false AND COALESCE(confirmado, false) = false GROUP BY bam";
    private static final String SQL_DOSES_PENDENTES = "SELECT idbam, count(*) FROM prescricao_aprazamento_checagem "
            + "WHERE idbam IN (:bamIds) AND checado = false GROUP BY idbam";

    private List<String> resumoPendenciasRapido(Bam bam, long eventos, long pedidosPendentes, long dosesPendentes, long faturamentoReal) {
        List<String> pendencias = new ArrayList<>();
        if (eventos == 0) pendencias.add("Atendimento sem eventos clinicos/operacionais localizados");
        if (pedidosPendentes > 0) pendencias.add(pedidosPendentes + " pedido(s) sem conclusao operacional");
        if (dosesPendentes > 0) pendencias.add(dosesPendentes + " dose(s) de medicacao pendente(s) de checagem");
        if (bam.getTratamento() != null && faturamentoReal == 0) {
            pendencias.add("Atendimento sem procedimento real de faturamento localizado");
        }
        return pendencias;
    }

    private int scoreRapido(int pendencias, boolean semEventos) {
        int base = semEventos ? 70 : 100;
        return Math.max(0, base - (pendencias * 15));
    }

    private Map<Integer, Long> contarFaturamentoPorBam(List<Integer> bamIds) {
        if (bamIds == null || bamIds.isEmpty()) return Map.of();
        try {
            List<?> rows = entityManager.createNativeQuery("""
                    SELECT bam, count(*)
                    FROM afaturar
                    WHERE bam IN (:bamIds)
                    GROUP BY bam
                    """)
                    .setParameter("bamIds", bamIds)
                    .getResultList();
            Map<Integer, Long> result = new LinkedHashMap<>();
            for (Object row : rows) {
                Object[] cols = (Object[]) row;
                result.put((int) numero(cols[0]), numero(cols[1]));
            }
            return result;
        } catch (Exception e) {
            return Map.of();
        }
    }

    // Varios documentos sem assinatura tem o mesmo titulo: uma entrada por titulo, com a quantidade.
    static Map<String, Integer> contarPendenciasPorTitulo(List<?> operacionais, List<?> assinaturas) {
        Map<String, Integer> contagem = new LinkedHashMap<>();
        somarTitulos(contagem, operacionais, "Pendencia operacional");
        somarTitulos(contagem, assinaturas, "Documento clinico sem assinatura");
        return contagem;
    }

    private static void somarTitulos(Map<String, Integer> contagem, List<?> itens, String padrao) {
        for (Object item : itens) {
            Object titulo = item instanceof Map<?, ?> map ? map.get("titulo") : item;
            if (titulo == null && !(item instanceof Map<?, ?>)) continue;
            contagem.merge(titulo == null ? padrao : String.valueOf(titulo), 1, Integer::sum);
        }
    }

    private long prioridadeConformidade(Map<String, Object> item) {
        long pendencias = numero(item.get("pendencias"));
        long scoreInvertido = 100 - numero(item.get("score"));
        return pendencias * 1000 + scoreInvertido;
    }

    public Map<String, Object> montarBi(LocalDate inicio, LocalDate fim, String unidade, String risco, int limite) {
        LocalDate dataInicio = inicio == null ? LocalDate.now() : inicio;
        LocalDate dataFim = fim == null ? dataInicio : fim;
        if (dataFim.isBefore(dataInicio)) {
            LocalDate temp = dataInicio;
            dataInicio = dataFim;
            dataFim = temp;
        }

        // Todos os BAMs do periodo entram nos tempos medios; "limite" so corta a lista de
        // gargalos. Antes eram so os 50 BAMs mais recentes, e mudar a data nao mudava nada.
        List<Bam> bams = listarBamsBi(dataInicio, dataFim, unidade);
        Map<Integer, TemposPaService.TempoPa> temposPorBam = temposPaService.carregar(
                bams.stream().map(Bam::getIdbam).toList(), dataInicio, dataFim, unidade);
        Map<String, AcumuladorTempo> tempos = acumuladoresTempo();
        String filtroRisco = risco == null ? "" : risco.trim();
        boolean filtrarRisco = !filtroRisco.isBlank() && !"TODOS".equalsIgnoreCase(filtroRisco);
        long totalBamsFiltrados = 0;
        Map<String, Long> porDia = new LinkedHashMap<>();
        Map<String, Long> porRisco = new LinkedHashMap<>();
        Map<String, Long> porUnidade = new LinkedHashMap<>();
        List<Map<String, Object>> gargalos = new ArrayList<>();

        for (Bam bam : bams) {
            try {
                String riscoBam = rotuloRisco(bam);
                porRisco.merge(riscoBam, 1L, Long::sum);
                if (filtrarRisco && !riscoCorresponde(bam, filtroRisco)) continue;

                totalBamsFiltrados++;
                LocalDate dataBam = toLocalDate(bam.getData());
                if (dataBam != null) porDia.merge(String.valueOf(dataBam), 1L, Long::sum);
                porUnidade.merge(valorOuPadrao(bam.getUnidade(), "Sem unidade"), 1L, Long::sum);

                TemposPaService.TempoPa tempo = temposPorBam.get(bam.getIdbam());
                List<Map<String, Object>> indicadores = montarIndicadoresTempo(tempo);
                for (Map<String, Object> indicador : indicadores) {
                    String key = String.valueOf(indicador.get("key"));
                    AcumuladorTempo acumulador = tempos.get(key);
                    if (acumulador != null) acumulador.adicionar(indicador.get("minutos"), indicador.get("status"));
                }

                indicadores.stream()
                        .filter(item -> "warn".equals(String.valueOf(item.get("status"))))
                        .forEach(item -> gargalos.add(gargalo(bam, item, tempo)));
            } catch (Exception e) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("idbam", bam.getIdbam());
                item.put("paciente", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());
                item.put("data", String.valueOf(bam.getData()));
                item.put("unidade", bam.getUnidade());
                item.put("risco", rotuloRisco(bam));
                item.put("indicador", "Falha ao consolidar BAM");
                item.put("minutos", 0);
                item.put("tempo", "verificar registro");
                gargalos.add(item);
            }
        }

        gargalos.sort(Comparator.comparingLong(item -> -numero(item.get("minutos"))));
        // "limite" casos por indicador: com um corte geral, as etapas longas (finalizacao) ocupavam
        // a lista inteira e os outros motivos sumiam ou apareciam com contagem menor que a real.
        Map<String, Integer> listadosPorIndicador = new LinkedHashMap<>();
        gargalos.removeIf(item -> listadosPorIndicador.merge(String.valueOf(item.get("indicador")), 1, Integer::sum)
                > normalizarLimite(limite));

        Map<String, Object> filtros = new LinkedHashMap<>();
        filtros.put("inicio", dataInicio);
        filtros.put("fim", dataFim);
        filtros.put("unidade", unidade == null || unidade.isBlank() ? "TODAS" : unidade);
        filtros.put("risco", risco == null || risco.isBlank() ? "TODOS" : risco);
        filtros.put("limite", normalizarLimite(limite));

        long atendimentosNaBase = totalBamsFiltrados;
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filtros", filtros);
        response.put("totalBams", bams.size());
        response.put("bamsTruncados", bams.size() >= MAX_BAMS_BI);
        response.put("totalBamsFiltrados", totalBamsFiltrados);
        response.put("indicadoresTempo", tempos.values().stream().map(tempo -> tempo.toMap(atendimentosNaBase)).toList());
        response.put("porDia", mapaSerie(porDia, "data"));
        response.put("porRisco", mapaSerie(porRisco, "risco"));
        response.put("porUnidade", mapaSerie(porUnidade, "unidade"));
        response.put("gargalos", gargalos);
        return response;
    }
    // Entidades completas, so os "limite" BAMs mais recentes (telas de conformidade).
    private static final int LOTE_FILA = 50;

    /** BAMs do periodo com algo a conferir, do mais recente para o mais antigo. O detalhe confirma se ha pendencia. */
    private List<Integer> listarBamsComPossivelPendencia(LocalDate inicio, LocalDate fim, String unidade) {
        boolean filtrarUnidade = unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);
        Query query = entityManager.createNativeQuery("SELECT b.idbam FROM bam b WHERE b.data BETWEEN :inicio AND :fim"
                + (filtrarUnidade ? " AND upper(b.unidade) = upper(:unidade)" : "")
                + " AND (EXISTS (SELECT 1 FROM pedidomedico2 x WHERE x.bam = b.idbam AND x.efetuado = false AND COALESCE(x.confirmado, false) = false)"
                + " OR EXISTS (SELECT 1 FROM prescricao_aprazamento_checagem x WHERE x.idbam = b.idbam)"
                + " OR EXISTS (SELECT 1 FROM prescricao_item_estruturado x WHERE x.idbam = b.idbam)"
                + " OR EXISTS (SELECT 1 FROM evolucaopaciente x WHERE x.nbam = b.idbam)"
                + " OR EXISTS (SELECT 1 FROM evolucaopacienteenf x WHERE x.nbam = b.idbam)"
                + " OR EXISTS (SELECT 1 FROM anamneseinternacao x WHERE x.nbam = b.idbam)"
                + " OR EXISTS (SELECT 1 FROM resumodealta x WHERE x.bam = CAST(b.idbam AS text))"
                + " OR b.idbam IN (SELECT x.bam FROM laudoautorizacao x)"
                + " OR b.idbam IN (SELECT x.bam FROM listaanestesica x)"
                + " OR EXISTS (SELECT 1 FROM prontuario_clinico_item x WHERE x.idpaciente = b.paciente_idpaciente AND x.tipo = 'ALERGIA' AND x.status = 'ATIVO')"
                + " OR (b.tratamento_idtratamento IS NOT NULL AND NOT EXISTS (SELECT 1 FROM afaturar x WHERE x.bam = b.idbam)))"
                + " ORDER BY b.data DESC, b.hora DESC, b.idbam DESC")
                .setParameter("inicio", java.sql.Date.valueOf(inicio))
                .setParameter("fim", java.sql.Date.valueOf(fim))
                .setMaxResults(MAX_BAMS_EXECUTIVO);
        if (filtrarUnidade) query.setParameter("unidade", unidade);
        List<Integer> ids = new ArrayList<>();
        for (Object id : query.getResultList()) ids.add((int) numero(id));
        return ids;
    }

    private List<Bam> carregarBams(List<Integer> ids) {
        return entityManager.createQuery("select b from Bam b where b.idbam in :ids order by b.data desc, b.hora desc, b.idbam desc", Bam.class)
                .setParameter("ids", ids).getResultList();
    }

    private List<Bam> listarBamsLimitados(LocalDate inicio, LocalDate fim, String unidade, int limite) {
        StringBuilder jpql = new StringBuilder("select b from Bam b where b.data between :inicio and :fim");
        if (unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade)) {
            jpql.append(" and upper(b.unidade) = upper(:unidade)");
        }
        jpql.append(" order by b.data desc, b.hora desc, b.idbam desc");

        Query query = entityManager.createQuery(jpql.toString(), Bam.class)
                .setParameter("inicio", java.sql.Date.valueOf(inicio))
                .setParameter("fim", java.sql.Date.valueOf(fim))
                .setMaxResults(normalizarLimite(limite));
        if (unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade)) query.setParameter("unidade", unidade);
        return query.getResultList();
    }

    // Busca por nome ignora acento dos dois lados: translate() no banco (sem depender da
    // extensao unaccent) e Normalizer no termo digitado.
    private static final String ACENTOS_BUSCA = "ÁÀÂÃÄÉÈÊËÍÌÎÏÓÒÔÕÖÚÙÛÜÇÑ";
    private static final String SEM_ACENTOS_BUSCA = "AAAAAEEEEIIIIOOOOOUUUUCN";

    private static String termoSemAcento(String termo) {
        return java.text.Normalizer.normalize(termo.toUpperCase(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }

    // So numeros: BAM ou prontuario exato. Com "-" (ano-id): prontuario. Texto: parte do nome.
    private List<Bam> listarBamsPorBusca(String busca, String unidade, int limite) {
        String termo = busca.trim();
        boolean somenteNumeros = termo.matches("\\d{1,9}");
        boolean formatoProntuario = termo.matches("[\\d\\s./-]+");
        boolean filtrarUnidade = unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);

        StringBuilder jpql = new StringBuilder("select b from Bam b where ");
        if (somenteNumeros) {
            jpql.append("(b.idbam = :idbam or b.paciente.prontuario = :prontuario)");
        } else if (formatoProntuario) {
            jpql.append("b.paciente.prontuario = :prontuario");
        } else {
            if (termo.length() < 3) return List.of();
            jpql.append("function('translate', upper(b.paciente.nome), :acentos, :semAcentos) like :nome");
        }
        if (filtrarUnidade) jpql.append(" and upper(b.unidade) = upper(:unidade)");
        jpql.append(" order by b.data desc, b.hora desc, b.idbam desc");

        Query query = entityManager.createQuery(jpql.toString(), Bam.class)
                .setMaxResults(normalizarLimite(limite));
        if (somenteNumeros) {
            query.setParameter("idbam", Integer.parseInt(termo));
            query.setParameter("prontuario", termo);
        } else if (formatoProntuario) {
            query.setParameter("prontuario", termo.replaceAll("\\s", ""));
        } else {
            query.setParameter("nome", "%" + termoSemAcento(termo).replaceAll("\\s+", "%") + "%");
            query.setParameter("acentos", ACENTOS_BUSCA);
            query.setParameter("semAcentos", SEM_ACENTOS_BUSCA);
        }
        if (filtrarUnidade) query.setParameter("unidade", unidade);
        return query.getResultList();
    }

    // Nome: comeca com o termo (palavras seguintes em qualquer ponto). Numeros: BAM ou prontuario.
    public List<Map<String, Object>> sugestoesBuscaConformidade(String busca, String unidade) {
        String termo = busca == null ? "" : busca.trim();
        boolean somenteNumeros = termo.matches("\\d{1,9}");
        boolean formatoProntuario = termo.matches("[\\d\\s./-]+");
        if (termo.isEmpty() || (!formatoProntuario && termo.length() < 3)) return List.of();
        boolean filtrarUnidade = unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);

        StringBuilder sql = new StringBuilder("""
                SELECT b.idbam, b.data, b.hora, p.nome, p.prontuario
                FROM bam b
                JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                WHERE """);
        if (somenteNumeros) sql.append(" (b.idbam = :idbam OR p.prontuario = :prontuario)");
        else if (formatoProntuario) sql.append(" p.prontuario = :prontuario");
        else sql.append(" translate(upper(p.nome), :acentos, :semAcentos) LIKE :nome");
        if (filtrarUnidade) sql.append(" AND upper(b.unidade) = upper(:unidade)");
        sql.append(" ORDER BY b.data DESC, b.hora DESC, b.idbam DESC");

        Query query = entityManager.createNativeQuery(sql.toString()).setMaxResults(15);
        if (somenteNumeros) {
            query.setParameter("idbam", Integer.parseInt(termo));
            query.setParameter("prontuario", termo);
        } else if (formatoProntuario) {
            query.setParameter("prontuario", termo.replaceAll("\\s", ""));
        } else {
            query.setParameter("nome", termoSemAcento(termo).replaceAll("\\s+", "%") + "%");
            query.setParameter("acentos", ACENTOS_BUSCA);
            query.setParameter("semAcentos", SEM_ACENTOS_BUSCA);
        }
        if (filtrarUnidade) query.setParameter("unidade", unidade.split(":")[0].trim());

        List<Map<String, Object>> result = new ArrayList<>();
        for (Object row : query.getResultList()) {
            Object[] cols = (Object[]) row;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("idbam", (int) numero(cols[0]));
            item.put("data", toLocalDate(cols[1]));
            item.put("hora", cols[2] == null ? "" : String.valueOf(cols[2]));
            item.put("paciente", cols[3] == null ? "" : String.valueOf(cols[3]));
            item.put("prontuario", cols[4] == null ? "" : String.valueOf(cols[4]));
            result.add(item);
        }
        return result;
    }

    // So identifica o paciente do BAM (historico completo abre por BAM em qualquer unidade),
    // sem montar a analise de conformidade.
    public Map<String, Object> pacienteDoBam(int idbam) {
        List<?> linhas = entityManager.createNativeQuery("""
                SELECT p.idpaciente, p.nome
                FROM bam b
                JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                WHERE b.idbam = :idbam""")
                .setParameter("idbam", idbam)
                .setMaxResults(1)
                .getResultList();
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("idbam", idbam);
        if (linhas.isEmpty()) {
            resposta.put("encontrado", false);
            return resposta;
        }
        Object[] cols = (Object[]) linhas.get(0);
        Map<String, Object> paciente = new LinkedHashMap<>();
        paciente.put("idpaciente", cols[0] == null ? null : (int) numero(cols[0]));
        paciente.put("nome", cols[1] == null ? "" : String.valueOf(cols[1]));
        resposta.put("encontrado", true);
        resposta.put("paciente", paciente);
        return resposta;
    }

    // Detalhe da conformidade so para BAM da unidade da sessao. Sessao sem unidade (ou TODAS)
    // e BAM legado sem unidade gravada continuam liberados, como nas listas.
    public boolean bamPertenceUnidade(int idbam, String unidade) {
        String unidadeSessao = unidade == null ? "" : unidade.split(":")[0].trim();
        if (unidadeSessao.isEmpty() || "TODAS".equalsIgnoreCase(unidadeSessao)) return true;
        List<?> linhas = entityManager.createNativeQuery("SELECT unidade FROM bam WHERE idbam = :idbam")
                .setParameter("idbam", idbam)
                .getResultList();
        if (linhas.isEmpty() || linhas.get(0) == null) return true;
        String unidadeBam = String.valueOf(linhas.get(0)).split(":")[0].trim();
        return unidadeBam.isEmpty() || unidadeBam.equalsIgnoreCase(unidadeSessao);
    }

    private static final int MAX_BAMS_EXECUTIVO = 20000;

    // Como listarBamsBi, com o que a analise rapida precisa (tratamento e idpaciente).
    // Bam transitorio, nunca persistido.
    private List<Bam> listarBamsExecutivo(LocalDate inicio, LocalDate fim, String unidade) {
        boolean filtrarUnidade = unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);
        StringBuilder sql = new StringBuilder("""
                SELECT b.idbam, b.data, b.hora, b.unidade, b.cor, b.internar, a.risco, p.nome,
                       p.idpaciente, b.tratamento_idtratamento
                FROM bam b
                LEFT JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao
                LEFT JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                WHERE b.data BETWEEN :inicio AND :fim
                """);
        if (filtrarUnidade) sql.append(" AND upper(b.unidade) = upper(:unidade)");
        sql.append(" ORDER BY b.data DESC, b.hora DESC, b.idbam DESC");

        Query query = entityManager.createNativeQuery(sql.toString())
                .setParameter("inicio", java.sql.Date.valueOf(inicio))
                .setParameter("fim", java.sql.Date.valueOf(fim))
                .setMaxResults(MAX_BAMS_EXECUTIVO);
        if (filtrarUnidade) query.setParameter("unidade", unidade);

        List<Bam> result = new ArrayList<>();
        for (Object row : query.getResultList()) {
            Object[] cols = (Object[]) row;
            Bam bam = new Bam();
            bam.setIdbam((int) numero(cols[0]));
            LocalDate data = toLocalDate(cols[1]);
            bam.setData(data == null ? null : java.sql.Date.valueOf(data));
            bam.setHora(cols[2] == null ? null : String.valueOf(cols[2]));
            bam.setUnidade(cols[3] == null ? null : String.valueOf(cols[3]));
            bam.setCor((int) numero(cols[4]));
            bam.setInternar(Boolean.TRUE.equals(cols[5]));
            Avaliacao avaliacao = new Avaliacao();
            avaliacao.setRisco(cols[6] == null ? null : String.valueOf(cols[6]));
            bam.setAvaliacao(avaliacao);
            Pacientes paciente = new Pacientes();
            paciente.setNome(cols[7] == null ? "" : String.valueOf(cols[7]));
            if (cols[8] != null) paciente.setIdpaciente((int) numero(cols[8]));
            bam.setPaciente(paciente);
            // A regra de faturamento olha so se ha tratamento; o construtor cria um vazio.
            if (cols[9] == null) bam.setTratamento(null);
            result.add(bam);
        }
        return result;
    }

    private static final int MAX_BAMS_BI = TemposPaService.MAX_BAMS;

    // Consulta nativa so com os campos do BI: carregar a entidade Bam (6 relacoes EAGER)
    // para milhares de BAMs dispararia centenas de selects. Os Bam montados aqui sao
    // transitorios, nunca persistidos.
    private List<Bam> listarBamsBi(LocalDate inicio, LocalDate fim, String unidade) {
        boolean filtrarUnidade = unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);
        StringBuilder sql = new StringBuilder("""
                SELECT b.idbam, b.data, b.hora, b.unidade, b.cor, b.internar,
                       CASE WHEN %s THEN a.risco ELSE '%s' END, p.nome
                FROM bam b
                LEFT JOIN registro r ON r.idregistro = b.registro_idregistro
                LEFT JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao
                LEFT JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                WHERE b.data BETWEEN :inicio AND :fim AND """.formatted(TemposPaService.SQL_TRIAGEM_FEITA, TemposPaService.SEM_TRIAGEM));
        // Consulta marcada (ambulatorio) nao e pronto atendimento: distorcia volume e tempos do hospital.
        sql.append(' ').append(TemposPaService.SQL_FORA_AMBULATORIO);
        if (filtrarUnidade) sql.append(" AND upper(b.unidade) = upper(:unidade)");
        sql.append(" ORDER BY b.data DESC, b.hora DESC, b.idbam DESC");

        Query query = entityManager.createNativeQuery(sql.toString())
                .setParameter("inicio", java.sql.Date.valueOf(inicio))
                .setParameter("fim", java.sql.Date.valueOf(fim))
                .setMaxResults(MAX_BAMS_BI);
        if (filtrarUnidade) query.setParameter("unidade", unidade);

        List<Bam> result = new ArrayList<>();
        for (Object row : query.getResultList()) {
            Object[] cols = (Object[]) row;
            Bam bam = new Bam();
            bam.setIdbam((int) numero(cols[0]));
            LocalDate data = toLocalDate(cols[1]);
            bam.setData(data == null ? null : java.sql.Date.valueOf(data));
            bam.setHora(cols[2] == null ? null : String.valueOf(cols[2]));
            bam.setUnidade(cols[3] == null ? null : String.valueOf(cols[3]));
            bam.setCor((int) numero(cols[4]));
            bam.setInternar(Boolean.TRUE.equals(cols[5]));
            Avaliacao avaliacao = new Avaliacao();
            avaliacao.setRisco(cols[6] == null ? null : String.valueOf(cols[6]));
            bam.setAvaliacao(avaliacao);
            Pacientes paciente = new Pacientes();
            paciente.setNome(cols[7] == null ? "" : String.valueOf(cols[7]));
            bam.setPaciente(paciente);
            result.add(bam);
        }
        return result;
    }

    private boolean ehInteiro(String value) {
        try {
            Integer.parseInt(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private boolean riscoCorresponde(Bam bam, String risco) {
        if (risco == null || risco.isBlank() || "TODOS".equalsIgnoreCase(risco)) return true;
        if (ehInteiro(risco)) return bam.getCor() == Integer.parseInt(risco);
        return rotuloRisco(bam).equalsIgnoreCase(risco);
    }
    private int normalizarLimite(int limite) {
        if (limite <= 0) return 50;
        return Math.min(limite, 50);
    }

    public List<String> listarRiscos() {
        try {
            return entityManager.createQuery(
                    "select distinct b.avaliacao.risco from Bam b where b.avaliacao.risco is not null and b.avaliacao.risco <> '' order by b.avaliacao.risco",
                    String.class).getResultList();
        } catch (Exception e) {
            return List.of("VERMELHO", "LARANJA", "AMARELO", "VERDE", "AZUL");
        }
    }

    private Map<String, AcumuladorTempo> acumuladoresTempo() {
        Map<String, AcumuladorTempo> result = new LinkedHashMap<>();
        result.put("porta-triagem", new AcumuladorTempo("porta-triagem", "Porta -> triagem"));
        result.put("triagem-medico", new AcumuladorTempo("triagem-medico", "Triagem -> medico"));
        result.put("porta-medico", new AcumuladorTempo("porta-medico", "Entrada -> medico"));
        result.put("medico-pedido", new AcumuladorTempo("medico-pedido", "Medico -> pedido"));
        result.put("pedido-resultado", new AcumuladorTempo("pedido-resultado", "Pedido -> resultado"));
        result.put("entrada-finalizacao", new AcumuladorTempo("entrada-finalizacao", "Entrada -> finalizacao medica"));
        return result;
    }

    private Map<String, Object> gargalo(Bam bam, Map<String, Object> indicador, TemposPaService.TempoPa tempo) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("idbam", bam.getIdbam());
        item.put("paciente", bam.getPaciente() == null ? "" : bam.getPaciente().getNome());
        item.put("data", toLocalDate(bam.getData()));
        item.put("unidade", bam.getUnidade());
        item.put("risco", rotuloRisco(bam));
        item.put("internado", bam.isInternar());
        item.put("indicador", indicador.get("label"));
        item.put("minutos", indicador.get("minutos"));
        item.put("tempo", indicador.get("value"));
        Long permanencia = tempo == null ? null : tempo.entradaFinalizacao();
        LocalDateTime finalizadoEm = permanencia == null ? null : tempo.finalizado();
        item.put("permanenciaMinutos", permanencia);
        item.put("permanencia", formatarDuracao(permanencia));
        item.put("finalizadoEm", finalizadoEm == null ? null : String.valueOf(finalizadoEm));
        item.put("destino", tempo == null || tempo.destino() == null ? "" : tempo.destino());
        return item;
    }

    private List<Map<String, Object>> mapaSerie(Map<String, Long> mapa, String chave) {
        return mapa.entrySet().stream()
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put(chave, entry.getKey());
                    item.put("total", entry.getValue());
                    return item;
                })
                .toList();
    }

    private String rotuloRisco(Bam bam) {
        if (bam.getAvaliacao() != null && bam.getAvaliacao().getRisco() != null && !bam.getAvaliacao().getRisco().isBlank()) {
            return bam.getAvaliacao().getRisco();
        }
        return String.valueOf(bam.getCor());
    }

    private String valorOuPadrao(String value, String padrao) {
        return value == null || value.isBlank() ? padrao : value;
    }

    private LocalDate toLocalDate(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDate localDate) return localDate;
        if (value instanceof java.sql.Date sqlDate) return sqlDate.toLocalDate();
        if (value instanceof java.util.Date date) return date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    private static class AcumuladorTempo {
        private final String key;
        private final String label;
        private final List<Long> minutos = new ArrayList<>();
        private long ok;
        private long atencao;
        private long critico;

        private AcumuladorTempo(String key, String label) {
            this.key = key;
            this.label = label;
        }

        private void adicionar(Object minutosValue, Object statusValue) {
            if (!(minutosValue instanceof Number number)) return;
            minutos.add(number.longValue());

            String status = String.valueOf(statusValue);
            if ("ok".equals(status)) ok++;
            else if ("warn".equals(status)) critico++;
            else atencao++;
        }

        private Map<String, Object> toMap(long atendimentos) {
            TemposPaService.Resumo resumo = TemposPaService.resumir(minutos);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("label", label);
            item.put("mediana", formatarDuracao(resumo.mediana()));
            item.put("medianaMinutos", resumo.mediana());
            item.put("p90", formatarDuracao(resumo.p90()));
            item.put("p90Minutos", resumo.p90());
            item.put("mediaMinutos", resumo.media());
            item.put("media", formatarDuracao(resumo.media()));
            item.put("amostras", resumo.amostras());
            item.put("ok", ok);
            item.put("atencao", atencao);
            item.put("critico", critico);
            // Cor pelo tempo tipico: antes, um unico caso critico em mil pintava o card de vermelho.
            boolean pequena = TemposPaService.amostraPequena(resumo.amostras(), atendimentos);
            item.put("amostraPequena", pequena);
            item.put("status", pequena ? "neutral" : statusTempo(key, resumo.mediana()));
            return item;
        }
    }

    /** Limites em minutos: ate o primeiro = dentro da meta; acima do segundo = critico. */
    private static final Map<String, long[]> LIMITES_TEMPO = Map.of(
            "porta-triagem", new long[] { 10, 30 },
            "triagem-medico", new long[] { 30, 90 },
            "porta-medico", new long[] { 30, 60 },
            "medico-pedido", new long[] { 20, 60 },
            "pedido-resultado", new long[] { 60, 180 },
            "entrada-finalizacao", new long[] { 240, 720 });

    private static String statusTempo(String key, Long minutos) {
        long[] limites = LIMITES_TEMPO.get(key);
        if (minutos == null || limites == null) return "neutral";
        return minutos <= limites[0] ? "ok" : minutos <= limites[1] ? "neutral" : "warn";
    }

    private List<Map<String, Object>> montarIndicadoresTempo(TemposPaService.TempoPa tempo) {
        if (tempo == null) return List.of();
        return List.of(
                indicadorTempo("porta-triagem", "Porta -> triagem", tempo.portaTriagem(), "Entrada ate classificacao"),
                indicadorTempo("triagem-medico", "Triagem -> medico", tempo.triagemMedico(), "Classificacao ate o primeiro ato medico"),
                indicadorTempo("porta-medico", "Entrada -> medico", tempo.portaMedico(), "Entrada ate o primeiro ato medico"),
                indicadorTempo("medico-pedido", "Medico -> pedido", tempo.medicoPedido(), "Atendimento ate solicitacao"),
                indicadorTempo("pedido-resultado", "Pedido -> resultado", tempo.pedidoResultado(), "Laboratorio: solicitacao ate resultado"),
                indicadorTempo("entrada-finalizacao", "Entrada -> finalizacao medica", tempo.entradaFinalizacao(), "Permanencia ate o medico finalizar o BAM"));
    }

    private Map<String, Object> indicadorTempo(String key, String label, Long minutos, String meta) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("value", formatarDuracao(minutos));
        item.put("minutos", minutos);
        item.put("meta", minutos == null ? "Aguardando dado" : meta);
        item.put("status", statusTempo(key, minutos));
        return item;
    }

    private static String formatarDuracao(Long minutos) {
        if (minutos == null) return "-";
        if (minutos < 60) return minutos + " min";
        long horas = minutos / 60;
        long resto = minutos % 60;
        return resto > 0 ? horas + "h " + resto + "min" : horas + "h";
    }

    private Map<String, Object> montarResumoOperacional(
            Bam bam,
            List<PrescricaoItemEstruturado> prescricaoItens,
            List<PedidoMedico2> pedidosMedicos,
            Map<String, Object> conformidade,
            List<Map<String, Object>> faturamentoItens) {
        int idpaciente = bam.getPaciente() == null ? 0 : bam.getPaciente().getIdpaciente();
        String unidade = bam.getUnidade() == null ? "" : bam.getUnidade();

        Map<String, Long> prontuario = new LinkedHashMap<>();
        if (idpaciente > 0) {
            prontuarioClinicoItemService.listar(idpaciente, unidade).stream()
                    .filter(item -> "ATIVO".equalsIgnoreCase(String.valueOf(item.getStatus())))
                    .forEach(item -> prontuario.merge(String.valueOf(item.getTipo()), 1L, Long::sum));
        }

        long prescricoesAtivas = prescricaoItens.stream()
                .filter(item -> {
                    String status = String.valueOf(item.getStatus()).toUpperCase();
                    return !status.contains("CANCEL") && !status.contains("SUSP") && !status.contains("INAT");
                })
                .count();
        long prescricoesSuspensas = prescricaoItens.stream()
                .filter(item -> String.valueOf(item.getStatus()).toUpperCase().contains("SUSP"))
                .count();
        Map<String, Long> medicacao = resumoMedicacaoPorBam(bam.getIdbam());
        long dosesAprazadas = medicacao.getOrDefault("aprazadas", 0L);
        long dosesChecadas = medicacao.getOrDefault("checadas", 0L);
        long itensDispensados = medicacao.getOrDefault("dispensadas", 0L);
        long itensRecebidos = medicacao.getOrDefault("recebidas", 0L);
        long pendentesFarmacia = Math.max(prescricoesAtivas - itensDispensados, 0);
        long pendentesRecebimento = Math.max(itensDispensados - itensRecebidos, 0);
        long dosesPendentes = Math.max(dosesAprazadas - dosesChecadas, 0);

        long pedidosPendentes = pedidosMedicos.stream()
                .filter(item -> !ativo(item.isEfetuado()) && !ativo(item.isConfirmado()))
                .count();
        long faturamentoReal = faturamentoItens == null ? 0L : faturamentoItens.size();
        long faturamentoPendentes = bam.getTratamento() != null && faturamentoReal == 0 ? 1L : 0L;

        int assinaturasPendentes = extrairTotalPendencias(conformidade);
        List<String> pendencias = new ArrayList<>();
        if (prontuario.getOrDefault("ALERGIA", 0L) > 0) pendencias.add("Paciente possui alergia ativa");
        if (pendentesFarmacia > 0) pendencias.add(pendentesFarmacia + " item(ns) pendente(s) de dispensacao pela farmacia");
        if (pendentesRecebimento > 0) pendencias.add(pendentesRecebimento + " item(ns) dispensado(s) pendente(s) de recebimento pela enfermagem");
        if (pedidosPendentes > 0) pendencias.add(pedidosPendentes + " pedido(s) sem conclusao operacional");
        if (dosesPendentes > 0) pendencias.add(dosesPendentes + " dose(s) de medicacao pendente(s) de checagem");
        if (faturamentoPendentes > 0) pendencias.add("Atendimento sem procedimento real de faturamento localizado");
        if (assinaturasPendentes > 0) pendencias.add(assinaturasPendentes + TITULO_TOTAL_ASSINATURAS);

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("alergias", prontuario.getOrDefault("ALERGIA", 0L));
        resumo.put("problemasAtivos", prontuario.getOrDefault("PROBLEMA_ATIVO", 0L));
        resumo.put("antecedentes", prontuario.getOrDefault("ANTECEDENTE", 0L));
        resumo.put("diagnosticos", prontuario.getOrDefault("DIAGNOSTICO", 0L));
        resumo.put("medicamentosContinuos", prontuario.getOrDefault("MEDICAMENTO_CONTINUO", 0L));
        resumo.put("prescricoesAtivas", prescricoesAtivas);
        resumo.put("medicacoesPrescritas", prescricaoItens.size());
        resumo.put("medicacoesDispensadas", itensDispensados);
        resumo.put("medicacoesRecebidas", itensRecebidos);
        resumo.put("medicacoesAprazadas", dosesAprazadas);
        resumo.put("medicacoesChecadas", dosesChecadas);
        resumo.put("medicacoesPendentes", dosesPendentes);
        resumo.put("medicacoesPendentesFarmacia", pendentesFarmacia);
        resumo.put("medicacoesPendentesRecebimento", pendentesRecebimento);
        resumo.put("medicacoesSuspensas", prescricoesSuspensas);
        resumo.put("pedidosPendentes", pedidosPendentes);
        resumo.put("faturamentoReal", faturamentoReal);
        resumo.put("faturamentoPendentes", faturamentoPendentes);
        resumo.put("assinaturasPendentes", assinaturasPendentes);
        resumo.put("pendencias", pendencias);
        resumo.put("status", pendencias.isEmpty() ? "OK" : "PENDENTE");
        return resumo;
    }

    private Map<String, Object> resumoPacientePep(Bam bam) {
        Map<String, Object> paciente = new LinkedHashMap<>();
        if (bam == null || bam.getPaciente() == null) return paciente;
        paciente.put("idpaciente", bam.getPaciente().getIdpaciente());
        paciente.put("nome", bam.getPaciente().getNome());
        paciente.put("prontuario", bam.getPaciente().getProntuario());
        paciente.put("idade", bam.getPaciente().getIdade());
        paciente.put("sexo", bam.getPaciente().getSexo());
        paciente.put("pacienteEspecial", bam.getPaciente().getPacienteespecial());
        return paciente;
    }

    private Map<String, Object> resumoAtendimentoPep(Bam bam) {
        Map<String, Object> atendimento = new LinkedHashMap<>();
        if (bam == null) return atendimento;
        atendimento.put("idbam", bam.getIdbam());
        atendimento.put("data", bam.getData());
        atendimento.put("hora", bam.getHora());
        atendimento.put("unidade", bam.getUnidade());
        atendimento.put("setor", bam.getRegistro() == null ? null : bam.getRegistro().getSetor());
        atendimento.put("especialidade", bam.getRegistro() == null ? null : bam.getRegistro().getEspecialidade());
        atendimento.put("tipoChegada", bam.getRegistro() == null ? null : bam.getRegistro().getTipochegada());
        atendimento.put("risco", bam.getAvaliacao() == null ? null : bam.getAvaliacao().getRisco());
        atendimento.put("internar", bam.isInternar());
        atendimento.put("darAlta", bam.isDarAlta());
        atendimento.put("emAtendimento", bam.isEmatendimento());
        atendimento.put("transferido", bam.isTransferido());
        atendimento.put("tipoAlta", bam.getTratamento() == null ? null : bam.getTratamento().getTipo_alta());
        atendimento.put("destino", bam.getTratamento() == null ? null : bam.getTratamento().getDestino());
        return atendimento;
    }

    private Map<String, Object> resumoSinaisVitaisPep(Bam bam) {
        Map<String, Object> sinais = new LinkedHashMap<>();
        if (bam == null || bam.getAvaliacao() == null) return sinais;
        sinais.put("paSistolica", bam.getAvaliacao().getPasist());
        sinais.put("paDiastolica", bam.getAvaliacao().getPadiast());
        sinais.put("frequenciaCardiaca", bam.getAvaliacao().getFc());
        sinais.put("frequenciaRespiratoria", bam.getAvaliacao().getFr());
        sinais.put("temperatura", bam.getAvaliacao().getTax());
        sinais.put("saturacaoOxigenio", bam.getAvaliacao().getSpo());
        sinais.put("peso", bam.getAvaliacao().getPeso());
        sinais.put("glasgow", bam.getAvaliacao().getGlasgow());
        sinais.put("nivelDor", bam.getAvaliacao().getNiveldor());
        sinais.put("data", bam.getAvaliacao().getData());
        sinais.put("hora", bam.getAvaliacao().getHora());
        return sinais;
    }

    private Map<String, Object> resumoMewsPep(Bam bam) {
        Map<String, Object> sinais = resumoSinaisVitaisPep(bam);
        int score = 0;
        score += pontoMews(numero(sinais.get("frequenciaCardiaca")), 40, 50, 100, 110, 129);
        score += pontoMews(numero(sinais.get("frequenciaRespiratoria")), 8, 14, 20, 29, 30);
        score += pontoMews(numero(sinais.get("paSistolica")), 70, 80, 100, 199, 200);
        score += pontoTemperaturaMews(valorDouble(sinais.get("temperatura")));

        Map<String, Object> mews = new LinkedHashMap<>();
        mews.put("scoreEstimado", score);
        mews.put("status", score >= 5 ? "ALERTA" : score >= 3 ? "ATENCAO" : "OK");
        mews.put("observacao", "Escore estimado para apoio visual; protocolo institucional deve prevalecer.");
        return mews;
    }

    private int pontoMews(long valor, long criticoBaixo, long baixo, long normalAlto, long alertaAlto, long criticoAlto) {
        if (valor <= 0) return 0;
        if (valor <= criticoBaixo || valor >= criticoAlto) return 3;
        if (valor <= baixo || valor >= alertaAlto) return 2;
        if (valor > normalAlto) return 1;
        return 0;
    }

    private int pontoTemperaturaMews(double valor) {
        if (valor <= 0) return 0;
        if (valor < 35.0 || valor >= 38.5) return 2;
        return 0;
    }

    private double valorDouble(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        if (value == null) return 0.0;
        try {
            return Double.parseDouble(String.valueOf(value).replace(",", "."));
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    private Map<String, Object> resumoAvaliacaoInicialPep(Bam bam) {
        Map<String, Object> avaliacao = new LinkedHashMap<>();
        if (bam == null) return avaliacao;
        if (bam.getRegistro() != null) {
            avaliacao.put("queixaPrincipal", bam.getRegistro().getQueixaprincipal());
            avaliacao.put("obsEntrada", bam.getRegistro().getObsentrada());
            avaliacao.put("tipoOcorrencia", bam.getRegistro().getTipoocorrencia());
        }
        if (bam.getAvaliacao() != null) {
            avaliacao.put("anamnese", bam.getAvaliacao().getAnamnese());
            avaliacao.put("hpp", bam.getAvaliacao().getHpp());
            avaliacao.put("comentario", bam.getAvaliacao().getComentario());
            avaliacao.put("risco", bam.getAvaliacao().getRisco());
        }
        if (bam.getTratamento() != null) {
            avaliacao.put("diagnosticoProvisorio", bam.getTratamento().getDiagnostico_provisorio());
            avaliacao.put("prescricaoInicial", bam.getTratamento().getPrescricao_inicial());
            avaliacao.put("examesSolicitados", bam.getTratamento().getExames_solicitados());
        }
        return avaliacao;
    }

    private Map<String, Object> secao(String titulo, List<?> itens) {
        List<?> lista = itens == null ? List.of() : itens;
        Map<String, Object> secao = new LinkedHashMap<>();
        secao.put("titulo", titulo);
        secao.put("total", lista.size());
        secao.put("itens", lista);
        return secao;
    }

    private List<Map<String, Object>> filtrarEventosPep(List<Map<String, Object>> eventos, String... tipos) {
        if (eventos == null || eventos.isEmpty()) return List.of();
        List<String> permitidos = List.of(tipos);
        return eventos.stream()
                .filter(item -> permitidos.contains(String.valueOf(item.get("tipo")).toUpperCase()))
                .toList();
    }

    private List<Map<String, Object>> prescricaoPep(List<Map<String, Object>> timeline, List<PrescricaoItemEstruturado> itens) {
        List<Map<String, Object>> prescricao = new ArrayList<>(filtrarEventosPep(timeline, "PRESCRICAO"));
        if (itens != null) {
            itens.forEach(item -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", item.getIditem());
                row.put("tipo", "PRESCRICAO_ESTRUTURADA");
                row.put("titulo", item.getMedicamento());
                row.put("tipoItem", item.getTipoItem());
                row.put("dose", item.getDose());
                row.put("via", item.getVia());
                row.put("frequencia", item.getFrequencia());
                row.put("duracao", item.getDuracao());
                row.put("status", item.getStatus());
                row.put("criadoEm", item.getCriadoEm());
                row.put("profissional", item.getPrescritoPor());
                prescricao.add(row);
            });
        }
        return prescricao;
    }

    private List<Map<String, Object>> examesPep(List<Map<String, Object>> timeline, List<PedidoMedico2> pedidos) {
        List<Map<String, Object>> exames = new ArrayList<>(filtrarEventosPep(timeline, "PEDIDO", "RESULTADO_LAB", "RESULTADO_RX", "RESULTADO_TOMO"));
        if (pedidos != null) {
            pedidos.forEach(item -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", item.getIdpedidomedico());
                row.put("tipo", "PEDIDO_MEDICO");
                row.put("titulo", item.getPedido());
                row.put("data", item.getDt());
                row.put("hora", item.getHr());
                row.put("profissional", item.getMedico());
                row.put("local", item.getLocal());
                row.put("efetuado", item.isEfetuado());
                row.put("confirmado", item.isConfirmado());
                exames.add(row);
            });
        }
        return exames;
    }

    private Map<String, Object> medicacaoPep(
            List<PrescricaoItemEstruturado> itens,
            List<PrescricaoItemCicloEvento> eventos,
            Map<String, Object> resumoOperacional) {
        Map<String, Object> medicacao = new LinkedHashMap<>();
        medicacao.put("resumo", resumoOperacional == null ? Map.of() : resumoOperacional);
        medicacao.put("itens", itens == null ? List.of() : prescricaoPep(List.of(), itens));
        medicacao.put("eventosCiclo", eventos == null ? List.of() : eventos);
        return medicacao;
    }

    private Map<String, Long> resumoMedicacaoPorBam(int idbam) {
        Map<String, Long> eventos = resumoEventosMedicacaoPorBam(idbam);
        String sql = """
                select count(*) as aprazadas,
                       sum(case when checado = true then 1 else 0 end) as checadas
                from prescricao_aprazamento_checagem
                where idbam = :idbam
                """;
        try {
            Object[] row = (Object[]) entityManager.createNativeQuery(sql)
                    .setParameter("idbam", idbam)
                    .getSingleResult();
            Map<String, Long> result = new LinkedHashMap<>();
            result.put("aprazadas", Math.max(numero(row[0]), eventos.getOrDefault("aprazadas", 0L)));
            result.put("checadas", Math.max(numero(row[1]), eventos.getOrDefault("checadas", 0L)));
            result.put("dispensadas", eventos.getOrDefault("dispensadas", 0L));
            result.put("recebidas", eventos.getOrDefault("recebidas", 0L));
            return result;
        } catch (Exception e) {
            Map<String, Long> result = new LinkedHashMap<>();
            result.put("aprazadas", eventos.getOrDefault("aprazadas", 0L));
            result.put("checadas", eventos.getOrDefault("checadas", 0L));
            eventos.forEach(result::put);
            return result;
        }
    }

    private Map<String, Long> resumoEventosMedicacaoPorBam(int idbam) {
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("dispensadas", 0L);
        result.put("recebidas", 0L);
        result.put("aprazadas", 0L);
        result.put("checadas", 0L);
        try {
            List<PrescricaoItemCicloEvento> eventos = prescricaoItemCicloEventoService.listarPorBam(idbam);
            result.put("dispensadas", contarItensComEvento(eventos, "DISPENSACAO"));
            result.put("recebidas", contarItensComEvento(eventos, "RECEBIMENTO_ENFERMAGEM"));
            result.put("aprazadas", contarItensComEvento(eventos, "APRAZAMENTO"));
            result.put("checadas", contarItensComEvento(eventos, "CHECAGEM"));
        } catch (Exception e) {
            return result;
        }
        return result;
    }

    private long contarItensComEvento(List<PrescricaoItemCicloEvento> eventos, String tipoEvento) {
        return eventos.stream()
                .filter(evento -> tipoEvento.equalsIgnoreCase(String.valueOf(evento.getTipoEvento())))
                .map(PrescricaoItemCicloEvento::getIditem)
                .distinct()
                .count();
    }

    private long numero(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value == null) return 0L;
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private long numeroResumo(Map<String, Object> resumo, String key) {
        if (resumo == null) return 0L;
        return numero(resumo.get(key));
    }

    private Map<String, Object> card(String key, String label, long valor, String status, String detalhe) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("key", key);
        card.put("label", label);
        card.put("valor", valor);
        card.put("status", status);
        card.put("detalhe", detalhe);
        return card;
    }

    private static final String TITULO_TOTAL_ASSINATURAS = " documento(s) pendente(s) de assinatura";

    private Map<String, Object> pendencia(String tipo, String titulo) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("tipoPendencia", tipo);
        item.put("tipo", tipo);
        item.put("titulo", titulo == null || titulo.isBlank() ? "Pendencia operacional" : titulo);
        item.put("chavePendencia", chavePendencia(tipo, titulo));
        return item;
    }

    private String chavePendencia(String tipo, String titulo) {
        String chave = (String.valueOf(tipo) + ":" + String.valueOf(titulo))
                .trim()
                .replaceAll("\\s+", " ");
        return chave.length() > 220 ? chave.substring(0, 220) : chave;
    }

    private boolean unidadePermitida(Bam bam, String unidadeLogada) {
        String unidade = unidadeNormalizada(unidadeLogada);
        if (unidade.isBlank()) return true;
        return unidade.equals(unidadeNormalizada(bam == null ? null : bam.getUnidade()));
    }

    private String unidadeNormalizada(String unidade) {
        if (unidade == null) return "";
        return unidade
                .split(":")[0]
                .trim()
                .replaceAll("\\s+", " ")
                .toUpperCase();
    }

    @SuppressWarnings("unchecked")
    private int extrairTotalPendencias(Map<String, Object> conformidade) {
        if (conformidade == null) return 0;
        Object pendencias = conformidade.get("pendencias");
        if (pendencias instanceof List<?> lista) return lista.size();
        Object total = conformidade.get("totalPendencias");
        if (total instanceof Number number) return number.intValue();
        return 0;
    }

    private Map<String, Object> resumoBam(Bam bam) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("idbam", bam.getIdbam());
        result.put("data", bam.getData());
        result.put("hora", bam.getHora());
        result.put("unidade", bam.getUnidade());
        result.put("cor", bam.getCor());
        result.put("internar", bam.isInternar());
        result.put("ematendimento", bam.isEmatendimento());
        result.put("transferido", bam.isTransferido());

        if (bam.getRegistro() != null) {
            result.put("setor", bam.getRegistro().getSetor());
            result.put("especialidade", bam.getRegistro().getEspecialidade());
            result.put("tipochegada", bam.getRegistro().getTipochegada());
            result.put("tipoocorrencia", bam.getRegistro().getTipoocorrencia());
            result.put("queixaPrincipal", bam.getRegistro().getQueixaprincipal());
            result.put("obsentrada", bam.getRegistro().getObsentrada());
        }

        if (bam.getAvaliacao() != null) {
            result.put("risco", bam.getAvaliacao().getRisco());
            result.put("anamnese", bam.getAvaliacao().getAnamnese());
            result.put("comentario", bam.getAvaliacao().getComentario());
            result.put("hpp", bam.getAvaliacao().getHpp());
            result.put("pasist", bam.getAvaliacao().getPasist());
            result.put("padiast", bam.getAvaliacao().getPadiast());
            result.put("fc", bam.getAvaliacao().getFc());
            result.put("fr", bam.getAvaliacao().getFr());
            result.put("spo", bam.getAvaliacao().getSpo());
            result.put("tax", bam.getAvaliacao().getTax());
            result.put("peso", bam.getAvaliacao().getPeso());
            result.put("glasgow", bam.getAvaliacao().getGlasgow());
            result.put("niveldor", bam.getAvaliacao().getNiveldor());
        }

        if (bam.getTratamento() != null) {
            result.put("diagnosticoProvisorio", bam.getTratamento().getDiagnostico_provisorio());
            result.put("examesSolicitados", bam.getTratamento().getExames_solicitados());
            result.put("prescricaoInicial", bam.getTratamento().getPrescricao_inicial());
            result.put("destino", bam.getTratamento().getDestino());
            result.put("encaminhamento", bam.getTratamento().getEncaminhamento());
            result.put("tipoAlta", bam.getTratamento().getTipo_alta());
            result.put("tratado", bam.getTratamento().getTratado());
            result.put("obsSaida", bam.getTratamento().getObs_saida());
            result.put("medicoecrm", bam.getTratamento().getMedicoecrm());
        }

        return result;
    }

    private List<Map<String, Object>> listarFaturamentoBam(int bam) {
        return listarFaturamentoBams(List.of(bam));
    }

    private List<Map<String, Object>> listarFaturamentoBams(List<Integer> bams) {
        if (bams.isEmpty()) return List.of();
        String sql = """
                SELECT idafaturar, procedimento, descricao, local, localsolicitante,
                       matriculaservidor, nomeservidor, bam, data, dtatendimento,
                       cid10, cbo, obs, realizado, unidade, origeminfo, pa_tpreg
                FROM afaturar
                WHERE bam IN (:bams)
                ORDER BY COALESCE(dtatendimento, data) DESC, idafaturar DESC
                """;

        try {
            List<Map<String, Object>> rows = rows(
                    entityManager.createNativeQuery(sql).setParameter("bams", bams),
                    "idafaturar", "procedimento", "descricao", "local", "localsolicitante",
                    "matriculaservidor", "nomeservidor", "bam", "data", "dtatendimento",
                    "cid10", "cbo", "obs", "realizado", "unidade", "origeminfo", "pa_tpreg");

            return rows.stream().map(row -> {
                Map<String, Object> item = new LinkedHashMap<>();
                Object descricao = row.get("descricao");
                item.put("id", row.get("idafaturar"));
                item.put("idafaturar", row.get("idafaturar"));
                item.put("tipo", "FATURAMENTO");
                item.put("titulo", descricao == null || String.valueOf(descricao).isBlank()
                        ? "Procedimento SUS"
                        : String.valueOf(descricao));
                item.put("procedimento", row.get("procedimento"));
                item.put("descricao", row.get("descricao"));
                item.put("bam", row.get("bam"));
                item.put("data", row.get("data"));
                item.put("dtatendimento", row.get("dtatendimento"));
                item.put("profissional", row.get("nomeservidor"));
                item.put("nomeservidor", row.get("nomeservidor"));
                item.put("matriculaservidor", row.get("matriculaservidor"));
                item.put("local", row.get("local"));
                item.put("localsolicitante", row.get("localsolicitante"));
                item.put("cid10", row.get("cid10"));
                item.put("cbo", row.get("cbo"));
                item.put("origeminfo", row.get("origeminfo"));
                item.put("pa_tpreg", row.get("pa_tpreg"));
                item.put("detalhe", detalheFaturamento(row));
                item.put("status", ativo(row.get("realizado")) ? "Faturado" : "A faturar");
                item.put("faturamentoReal", true);
                return item;
            }).toList();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private String detalheFaturamento(Map<String, Object> row) {
        List<String> detalhes = new ArrayList<>();
        if (row.get("obs") != null && !String.valueOf(row.get("obs")).isBlank()) detalhes.add("Obs: " + row.get("obs"));
        if (row.get("cid10") != null && !String.valueOf(row.get("cid10")).isBlank()) detalhes.add("CID: " + row.get("cid10"));
        if (row.get("cbo") != null && !String.valueOf(row.get("cbo")).isBlank()) detalhes.add("CBO: " + row.get("cbo"));
        if (row.get("origeminfo") != null && !String.valueOf(row.get("origeminfo")).isBlank()) detalhes.add("Origem: " + row.get("origeminfo"));
        return String.join(" | ", detalhes);
    }

    private Map<String, Object> resumoEventos(
            List<Map<String, Object>> eventos,
            List<PrescricaoItemEstruturado> prescricaoItens,
            List<PedidoMedico2> pedidosMedicos) {
        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("totalBams", 1);
        resumo.put("totalAtendimentos", contarTipos(eventos, List.of("ATENDIMENTO", "EVOLUCAO_MEDICA", "EVOLUCAO_ENF")));
        resumo.put("totalPedidos", pedidosMedicos.size());
        resumo.put("totalPrescricoes", prescricaoItens.size() + contarTipos(eventos, List.of("PRESCRICAO")));
        resumo.put("totalInternacoes", contarTipos(eventos, List.of("INTERNACAO", "NIR", "RESUMO_ALTA")));
        return resumo;
    }

    private List<Map<String, Object>> listarEventos(int bam) {
        List<Map<String, Object>> eventos = new ArrayList<>();
        eventos.addAll(listarTriagem(bam));
        eventos.addAll(listarAtendimentos(bam));
        eventos.addAll(listarPrescricoes(bam));
        eventos.addAll(listarPedidos(bam));
        eventos.addAll(listarResultadosLaboratorio(bam));
        eventos.addAll(listarEvolucoesMedicas(bam));
        eventos.addAll(listarEvolucoesEnfermagem(bam));
        eventos.addAll(listarAnamneseInternacao(bam));
        eventos.addAll(listarInternacoes(bam));
        eventos.addAll(listarNir(bam));
        eventos.addAll(listarResumoAlta(bam));
        eventos.sort(Comparator.comparing(this::chaveOrdenacao).reversed());
        return eventos;
    }

    private List<Map<String, Object>> listarApoioCirurgico(int idpaciente) {
        String sql = "SELECT idevidencia, data_registro, NULL AS hora, responsavel, unidade, modulo, tipo, status, referencia, descricao "
                + "FROM evidencia_assistencial WHERE idpaciente = :idpaciente AND origemmodulo = 'CENTRO_CIRURGICO' "
                + "ORDER BY data_registro DESC";
        try {
            List<Map<String, Object>> registros = rows(entityManager.createNativeQuery(sql).setParameter("idpaciente", idpaciente),
                    "idevidencia", "data_registro", "hora", "responsavel", "unidade", "modulo", "tipo", "status", "referencia", "descricao");
            List<Map<String, Object>> eventos = new ArrayList<>();
            for (Map<String, Object> registro : registros) {
                Map<String, Object> evento = new LinkedHashMap<>();
                evento.put("tipo", "APOIO_CIRURGICO");
                evento.put("titulo", "Apoio cirurgico - " + registro.get("modulo"));
                evento.put("id", registro.get("idevidencia"));
                evento.put("bam", null);
                evento.put("data", registro.get("data_registro"));
                evento.put("hora", registro.get("hora"));
                evento.put("profissional", registro.get("responsavel"));
                evento.put("local", registro.get("unidade"));
                evento.put("detalhe", "Demanda: " + registro.get("tipo") + " | " + registro.get("referencia"));
                evento.put("conteudo", "<p>" + registro.get("descricao") + "</p>");
                evento.put("status", registro.get("status"));
                eventos.add(evento);
            }
            return eventos;
        } catch (Exception e) {
            LOG.warn("Falha ao carregar apoio cirurgico na Jornada PA", e);
            return new ArrayList<>();
        }
    }

    // Mesmas fontes de listarEventos, sem trazer conteudo clinico nem arquivos:
    // a fila de pendencias so precisa saber quantos eventos o BAM tem.
    private Map<Integer, Long> contarEventosEmLote(List<Integer> bamIds) {
        if (bamIds == null || bamIds.isEmpty()) return Map.of();
        Map<Integer, Long> total = new LinkedHashMap<>();
        List<String> bamIdsStr = bamIds.stream().map(String::valueOf).toList();

        somarEventos("SELECT b.idbam, count(*) FROM bam b JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao WHERE b.idbam IN (:bamIds) GROUP BY b.idbam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM atendimento WHERE bam IN (:bamIds) GROUP BY bam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM prescricao WHERE bam IN (:bamIds) GROUP BY bam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM pedidomedico2 WHERE bam IN (:bamIds) GROUP BY bam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM pedidoresultadolaboratorio WHERE bam IN (:bamIds) GROUP BY bam", bamIds, total);
        somarEventos("SELECT nbam, count(*) FROM evolucaopaciente WHERE nbam IN (:bamIds) GROUP BY nbam", bamIds, total);
        somarEventos("SELECT nbam, count(*) FROM evolucaopacienteenf WHERE nbam IN (:bamIds) GROUP BY nbam", bamIds, total);
        somarEventos("SELECT nbam, count(*) FROM anamneseinternacao WHERE nbam IN (:bamIds) GROUP BY nbam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM internacao WHERE bam IN (:bamIds) GROUP BY bam", bamIdsStr, total);
        somarEventos("SELECT nbam, count(*) FROM novointernado WHERE nbam IN (:bamIds) GROUP BY nbam", bamIds, total);
        somarEventos("SELECT bam, count(*) FROM resumodealta WHERE bam IN (:bamIds) GROUP BY bam", bamIdsStr, total);
        return total;
    }

    @SuppressWarnings("unchecked")
    private void somarEventos(String sql, Object bamIdsParam, Map<Integer, Long> total) {
        try {
            List<Object[]> rows = entityManager.createNativeQuery(sql).setParameter("bamIds", bamIdsParam).getResultList();
            for (Object[] row : rows) {
                total.merge((int) numero(row[0]), numero(row[1]), Long::sum);
            }
        } catch (Exception e) {
            LOG.warnf(e, "Falha ao contar eventos na fila de pendencias da PA: %s", sql);
        }
    }

    private List<Map<String, Object>> listarTriagem(int bam) {
        String sql = "SELECT a.idavaliacao, a.data, a.hora, NULL AS profissional, a.unidade AS local, a.risco, a.niveldor, a.glasgow "
                + "FROM bam b JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao WHERE b.idbam = :bam";
        return eventos(sql, bam, "TRIAGEM", "Classificacao de risco", "idavaliacao", "data", "hora", "profissional", "local", "risco", "niveldor", "glasgow");
    }

    private List<Map<String, Object>> listarAtendimentos(int bam) {
        String sql = "SELECT idatendimento, data, hora, nomedomedico, NULL AS local, relato, receita FROM atendimento WHERE bam = :bam ORDER BY data DESC, hora DESC";
        return eventos(sql, bam, "ATENDIMENTO", "Atendimento medico", "idatendimento", "data", "hora", "nomedomedico", "local", "relato", "receita");
    }

    private List<Map<String, Object>> listarPrescricoes(int bam) {
        String sql = "SELECT idprescricao, data, hora, medicoq, localsolicitante, prescricao, medicacao, feito, inativo FROM prescricao WHERE bam = :bam ORDER BY data DESC, hora DESC";
        return eventos(sql, bam, "PRESCRICAO", "Prescricao/medicamentos", "idprescricao", "data", "hora", "medicoq", "localsolicitante", "prescricao", "medicacao", "feito", "inativo");
    }

    private List<Map<String, Object>> listarPedidos(int bam) {
        String sql = "SELECT idpedidomedico, dt, hr, medico, local, pedido, obs, crm AS crm_solicitante, obs2 AS resposta_execucao, executado_por, to_char(executado_em, 'DD/MM/YYYY HH24:MI') AS executado_em, liberouexame, efetuado, coletar, confirmado, internado, emergencia, liberoucoleta FROM pedidomedico2 WHERE bam = :bam ORDER BY dt DESC, hr DESC";
        return eventos(sql, bam, "PEDIDO", "Pedido de exame/medicacao", "idpedidomedico", "dt", "hr", "medico", "local", "pedido", "obs", "crm_solicitante", "resposta_execucao", "executado_por", "executado_em", "liberouexame", "efetuado", "coletar", "confirmado", "internado", "emergencia", "liberoucoleta");
    }

    private List<Map<String, Object>> listarResultadosLaboratorio(int bam) {
        String sql = "SELECT idpedidoresultado, dt, hr, medico, local, descricao, grupopedidos, arquivo FROM pedidoresultadolaboratorio WHERE bam = :bam ORDER BY dt DESC, hr DESC";
        return eventos(sql, bam, "RESULTADO_LAB", "Resultado de laboratorio", "idpedidoresultado", "dt", "hr", "medico", "local", "descricao", "grupopedidos", "arquivo");
    }

    private List<Map<String, Object>> listarEvolucoesMedicas(int bam) {
        String sql = "SELECT idevolucao, data, horaev, medico, local, relato, pedido, pedidodomed, inativo FROM evolucaopaciente WHERE nbam = :bam ORDER BY data DESC, horaev DESC";
        return eventos(sql, bam, "EVOLUCAO_MEDICA", "Evolucao medica", "idevolucao", "data", "horaev", "medico", "local", "relato", "pedido", "pedidodomed", "inativo");
    }

    private List<Map<String, Object>> listarEvolucoesEnfermagem(int bam) {
        String sql = "SELECT idevolucao, data, hora, enfermeiro, local, relato, pedido, pedidodomed FROM evolucaopacienteenf WHERE nbam = :bam ORDER BY data DESC, hora DESC";
        return eventos(sql, bam, "EVOLUCAO_ENF", "Evolucao de enfermagem", "idevolucao", "data", "hora", "enfermeiro", "local", "relato", "pedido", "pedidodomed");
    }

    private List<Map<String, Object>> listarAnamneseInternacao(int bam) {
        String sql = "SELECT idanamneseinternacao, data, NULL AS hora, medico, NULL AS local, frente, verso, crm FROM anamneseinternacao WHERE nbam = :bam ORDER BY idanamneseinternacao DESC";
        return eventos(sql, bam, "ANAMNESE_INTERNACAO", "Anamnese de internacao", "idanamneseinternacao", "data", "hora", "medico", "local", "frente", "verso", "crm");
    }

    private List<Map<String, Object>> listarInternacoes(int bam) {
        String sql = "SELECT idninternado, datainternacao, NULL AS hora, medicoqueinternou, local, obs, cid, datasaida, motivodaalta, medicodeualta FROM internacao WHERE bam = CAST(:bam AS text) ORDER BY datainternacao DESC";
        return eventos(sql, bam, "INTERNACAO", "Internacao", "idninternado", "datainternacao", "hora", "medicoqueinternou", "local", "obs", "cid", "datasaida", "motivodaalta", "medicodeualta");
    }

    private List<Map<String, Object>> listarNir(int bam) {
        String sql = """
                SELECT n.idninternado, n.diainternacao, NULL AS hora, n.quemalocou,
                       COALESCE(s.setor, n.tipo) AS local, n.diagnostico, n.leitoocupado, n.alta, n.motivosaida, n.pendencia
                FROM novointernado n
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam = :bam
                ORDER BY n.diainternacao DESC
                """;
        return eventos(sql, bam, "NIR", "NIR/leito", "idninternado", "diainternacao", "hora", "quemalocou", "local", "diagnostico", "leitoocupado", "alta", "motivosaida", "pendencia");
    }

    private List<Map<String, Object>> listarResumoAlta(int bam) {
        String sql = "SELECT idresumoalta, dataalta, horaobito, nome, NULL AS local, relato, diagfinal, cid2 FROM resumodealta WHERE bam = CAST(:bam AS text) ORDER BY idresumoalta DESC";
        return eventos(sql, bam, "RESUMO_ALTA", "Resumo de alta", "idresumoalta", "dataalta", "horaobito", "nome", "local", "relato", "diagfinal", "cid2");
    }

    private List<Map<String, Object>> eventos(String sql, int bam, String tipo, String titulo, String... fields) {
        try {
            List<Map<String, Object>> rows = rows(entityManager.createNativeQuery(sql).setParameter("bam", bam), fields);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("tipo", tipo);
                event.put("titulo", titulo);
                event.put("id", row.get(fields[0]));
                event.put("bam", bam);
                event.put("data", row.get(fields.length > 1 ? fields[1] : fields[0]));
                event.put("hora", row.get(fields.length > 2 ? fields[2] : fields[0]));
                event.put("profissional", row.get(fields.length > 3 ? fields[3] : fields[0]));
                event.put("local", fields.length > 4 ? row.get(fields[4]) : null);
                event.put("detalhe", montarDetalhe(row, fields, 5));
                event.put("conteudo", montarConteudo(row, fields, 5));
                event.put("status", statusOperacional(tipo, row));
                result.add(event);
            }
            return result;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private String montarDetalhe(Map<String, Object> row, String[] fields, int start) {
        List<String> detalhes = new ArrayList<>();
        for (int i = start; i < fields.length; i++) {
            Object value = row.get(fields[i]);
            if (value != null && !String.valueOf(value).isBlank()) {
                detalhes.add(label(fields[i]) + ": " + value);
            }
        }
        return String.join(" | ", detalhes);
    }

    private String montarConteudo(Map<String, Object> row, String[] fields, int start) {
        StringBuilder builder = new StringBuilder();
        for (int i = start; i < fields.length; i++) {
            Object value = row.get(fields[i]);
            if (value != null && !String.valueOf(value).isBlank()) {
                builder.append("<p><strong>").append(label(fields[i])).append(":</strong> ").append(value).append("</p>");
            }
        }
        return builder.length() == 0 ? "<p>Sem detalhe registrado.</p>" : builder.toString();
    }

    // As colunas de texto vem '' (nao null) quando ninguem preencheu.
    private static boolean preenchido(Object value) {
        return value != null && !String.valueOf(value).isBlank();
    }

    private String statusOperacional(String tipo, Map<String, Object> row) {
        if (ativo(row.get("inativo"))) return "Cancelado";
        if ("RESULTADO_LAB".equals(tipo) || preenchido(row.get("arquivo"))) return "Feito";
        if (ativo(row.get("efetuado")) || ativo(row.get("feito")) || ativo(row.get("alta"))) return "Feito";
        if (ativo(row.get("confirmado")) || preenchido(row.get("liberoucoleta"))) return "Coletado";
        if (ativo(row.get("coletar"))) return "Aguardando coleta";
        if (List.of("TRIAGEM", "ATENDIMENTO", "EVOLUCAO_MEDICA", "EVOLUCAO_ENF", "ANAMNESE_INTERNACAO", "INTERNACAO", "NIR", "RESUMO_ALTA").contains(tipo)) {
            return "Feito";
        }
        return "Solicitado";
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rows(Query query, String... keys) {
        List<Object[]> records = query.getResultList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : records) {
            Object[] values = keys.length == 1 ? new Object[] { item } : (Object[]) item;
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < keys.length; i++) {
                row.put(keys[i], i < values.length ? normalizarValor(values[i]) : null);
            }
            result.add(row);
        }
        return result;
    }

    private Object normalizarValor(Object value) {
        if (value == null) return null;
        if (value instanceof Number || value instanceof Boolean) return value;
        return String.valueOf(value);
    }

    private long contarTipos(List<Map<String, Object>> eventos, List<String> tipos) {
        return eventos.stream().filter(item -> tipos.contains(String.valueOf(item.get("tipo")))).count();
    }

    private boolean ativo(Object value) {
        if (value == null) return false;
        if (value instanceof Boolean bool) return bool;
        String normalizado = String.valueOf(value).trim();
        return "true".equalsIgnoreCase(normalizado) || "1".equals(normalizado) || "S".equalsIgnoreCase(normalizado) || "SIM".equalsIgnoreCase(normalizado);
    }

    private String chaveOrdenacao(Map<String, Object> item) {
        return String.valueOf(item.getOrDefault("data", "")) + " " + String.valueOf(item.getOrDefault("hora", ""));
    }

    private String label(String field) {
        return switch (field) {
            case "relato" -> "Relato";
            case "receita" -> "Receita";
            case "prescricao" -> "Prescricao";
            case "medicacao" -> "Medicacao";
            case "pedido" -> "Pedido";
            case "obs" -> "Observacao";
            case "crm_solicitante" -> "CRM do solicitante";
            case "resposta_execucao" -> "Resposta de quem realizou";
            case "executado_por" -> "Realizado por";
            case "executado_em" -> "Realizado em";
            case "liberouexame" -> "Liberou exame";
            case "efetuado" -> "Efetuado";
            case "coletar" -> "Coletar";
            case "confirmado" -> "Confirmado";
            case "internado" -> "Internado";
            case "emergencia" -> "Emergencia";
            case "liberoucoleta" -> "Liberou coleta";
            case "grupopedidos" -> "Grupo de pedidos";
            case "arquivo" -> "Arquivo";
            case "cid", "cid2" -> "CID";
            case "datasaida" -> "Data de saida";
            case "motivodaalta" -> "Motivo da alta";
            case "medicodeualta" -> "Medico da alta";
            case "leitoocupado" -> "Leito";
            case "pendencia" -> "Pendencia";
            case "diagfinal" -> "Diagnostico final";
            case "risco" -> "Risco";
            case "niveldor" -> "Nivel de dor";
            case "glasgow" -> "Glasgow";
            default -> field;
        };
    }
}
