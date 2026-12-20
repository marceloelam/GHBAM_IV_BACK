package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaCartaoPreferencia;
import br.com.iv.entity.CirurgiaChecklist;
import br.com.iv.entity.CirurgiaPreparo;
import br.com.iv.entity.CirurgiaProcedimento;
import br.com.iv.entity.CirurgiaSala;
import br.com.iv.entity.CirurgiaSrpa;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;
import br.com.iv.entity.CirurgiaSuspensao;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.repository.CirurgiaAgendamentoRepository;
import br.com.iv.repository.CirurgiaSalaRepository;
import br.com.iv.security.AuthenticatedUser;

/** Gestão do centro cirúrgico: painel ao vivo, duração prevista pelo histórico, cartões de preferência e indicadores. */
@ApplicationScoped
public class CirurgiaPainelService {

    static final int MINIMO_CASOS = 3;
    /** Atraso tolerado na primeira cirurgia do dia. */
    static final int TOLERANCIA_MIN = 15;
    /** Intervalo maior que isto entre duas cirurgias é sala ociosa, não troca de paciente. */
    static final int TURNOVER_MAXIMO_MIN = 120;
    /** Motivos que o preparo e a organização do serviço podem evitar. */
    static final Set<String> SUSPENSAO_EVITAVEL = Set.of("JEJUM_INADEQUADO", "EXAMES_PENDENTES", "FALTA_MATERIAL_OPME",
            "FALTA_VAGA_UTI", "FALTA_HEMOCOMPONENTE", "EQUIPE_INDISPONIVEL", "SALA_INDISPONIVEL", "ATRASO_MAPA",
            "FALHA_EQUIPAMENTO");

    @Inject
    EntityManager em;

    @Inject
    CirurgiaAgendamentoRepository agendamentos;

    @Inject
    CirurgiaSalaRepository salas;

    @Inject
    CirurgiaRastroService rastro;

    /* ------------------------------------------------------------ painel ao vivo */

    public Map<String, Object> painel(String unidade) {
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime hoje = agora.toLocalDate().atStartOfDay();
        // Cirurgia que virou a meia-noite continua na sala: olha também a véspera.
        List<CirurgiaAgendamento> lista = agendamentos.mapaDoDia(unidade, hoje.minusDays(1), hoje.plusDays(1).minusSeconds(1), null);
        Map<Integer, CirurgiaTempo> tempos = tempos(ids(lista));
        Map<Integer, String> procedimentos = procedimentos(ids(lista));

        List<Map<String, Object>> blocos = new ArrayList<>();
        for (CirurgiaSala sala : salas.listarPorUnidade(unidade, true)) {
            List<CirurgiaAgendamento> daSala = lista.stream().filter(c -> sala.getIdsala().equals(c.getIdsala()))
                    .sorted(Comparator.comparing(CirurgiaAgendamento::getDataPrevista)).toList();
            CirurgiaAgendamento atual = daSala.stream().filter(c -> naSala(tempos.get(c.getIdcirurgia()), c)).findFirst().orElse(null);
            CirurgiaAgendamento emLimpeza = atual != null ? null
                    : daSala.stream().filter(c -> limpando(tempos.get(c.getIdcirurgia()))).reduce((a, b) -> b).orElse(null);
            CirurgiaAgendamento proxima = daSala.stream()
                    .filter(c -> List.of("AGENDADA", "CONFIRMADA").contains(c.getStatus()) && !c.getDataPrevista().isBefore(hoje))
                    .findFirst().orElse(null);
            long atraso = proxima == null ? 0 : Math.max(0, Duration.between(proxima.getDataPrevista(), agora).toMinutes());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idsala", sala.getIdsala());
            m.put("nome", sala.getNome());
            m.put("situacao", atual != null ? "EM_USO" : emLimpeza != null ? "LIMPEZA" : "LIVRE");
            m.put("atual", atual == null ? null : emSala(atual, tempos.get(atual.getIdcirurgia()), procedimentos, agora));
            m.put("limpezaDesde", emLimpeza == null ? null : tempos.get(emLimpeza.getIdcirurgia()).getInicioLimpeza() != null
                    ? tempos.get(emLimpeza.getIdcirurgia()).getInicioLimpeza() : tempos.get(emLimpeza.getIdcirurgia()).getSaidaSala());
            m.put("limpezaIniciada", emLimpeza != null && tempos.get(emLimpeza.getIdcirurgia()).getInicioLimpeza() != null);
            m.put("limpezaCirurgia", emLimpeza == null ? null : emLimpeza.getIdcirurgia());
            m.put("proxima", proxima == null ? null : basico(proxima, procedimentos));
            m.put("atrasoProximaMin", atraso);
            m.put("feitas", daSala.stream().filter(c -> "ENCERRADA".equals(c.getStatus()) && !c.getDataPrevista().isBefore(hoje)).count());
            m.put("total", daSala.stream().filter(c -> !List.of("SUSPENSA", "CANCELADA").contains(c.getStatus())
                    && !c.getDataPrevista().isBefore(hoje)).count());
            blocos.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("agora", agora);
        r.put("salas", blocos);
        r.put("recuperacao", recuperacao(unidade, agora));
        return r;
    }

    private static boolean naSala(CirurgiaTempo t, CirurgiaAgendamento c) {
        return List.of("PACIENTE_EM_SALA", "EM_ANDAMENTO").contains(c.getStatus()) && (t == null || t.getSaidaSala() == null);
    }

    private static boolean limpando(CirurgiaTempo t) {
        return t != null && t.getSaidaSala() != null && t.getFimLimpeza() == null
                && t.getSaidaSala().isAfter(LocalDateTime.now().minusHours(6));
    }

    private Map<String, Object> basico(CirurgiaAgendamento c, Map<Integer, String> procedimentos) {
        return CirurgiaRegras.campos("idcirurgia", c.getIdcirurgia(), "numero", c.getNumero(), "nomepaciente", c.getNomepaciente(),
                "procedimento", procedimentos.getOrDefault(c.getIdcirurgia(), ""), "nomecirurgiao", c.getNomecirurgiao(),
                "dataPrevista", c.getDataPrevista(), "status", c.getStatus(), "carater", c.getCarater());
    }

    private Map<String, Object> emSala(CirurgiaAgendamento c, CirurgiaTempo t, Map<Integer, String> procedimentos, LocalDateTime agora) {
        Map<String, Object> m = basico(c, procedimentos);
        String fase = t == null || t.getEntradaSala() == null ? "Em sala"
                : t.getFimCirurgia() != null ? "Finalizando"
                        : t.getInicioCirurgia() != null ? "Em cirurgia" : t.getInicioAnestesia() != null ? "Em anestesia" : "Preparo em sala";
        LocalDateTime entrada = t == null || t.getEntradaSala() == null ? c.getDataPrevista() : t.getEntradaSala();
        long minutos = Math.max(0, Duration.between(entrada, agora).toMinutes());
        m.put("fase", fase);
        m.put("entradaSala", entrada);
        m.put("minutos", minutos);
        m.put("duracaoPrevistaMin", c.getDuracaoPrevistaMin());
        m.put("fimPrevisto", entrada.plusMinutes(c.getDuracaoPrevistaMin()));
        m.put("excedidoMin", Math.max(0, minutos - c.getDuracaoPrevistaMin()));
        return m;
    }

    private List<Map<String, Object>> recuperacao(String unidade, LocalDateTime agora) {
        List<CirurgiaSrpa> abertos = unidade == null || unidade.isBlank() ? CirurgiaSrpa.list("saidaEm is null order by entradaEm")
                : CirurgiaSrpa.list("saidaEm is null and unidade = ?1 order by entradaEm", unidade);
        List<Map<String, Object>> r = new ArrayList<>();
        for (CirurgiaSrpa s : abertos) {
            CirurgiaAgendamento c = agendamentos.findById((long) s.idcirurgia);
            if (c == null) {
                continue;
            }
            CirurgiaSrpaAvaliacao u = CirurgiaSrpaAvaliacao.find("idcirurgia = ?1 order by idavaliacao desc", s.idcirurgia).firstResult();
            LocalDateTime proxima = CirurgiaSrpaService.proxima(s, u);
            Map<String, Object> m = CirurgiaRegras.campos("idcirurgia", s.idcirurgia, "nomepaciente", c.getNomepaciente(),
                    "leito", s.leito, "entradaEm", s.entradaEm, "minutos", Duration.between(s.entradaEm, agora).toMinutes(),
                    "aldrete", u == null ? null : u.aldrete, "dor", u == null ? null : u.dor, "spo2", u == null ? null : u.spo2,
                    "proximaAvaliacaoEm", proxima, "avaliacaoAtrasadaMin", Math.max(0, Duration.between(proxima, agora).toMinutes()),
                    "prontoParaAlta", CirurgiaRegras.pendenciasAltaSrpa(u, "ENFERMARIA", agora).isEmpty());
            r.add(m);
        }
        return r;
    }

    /* ------------------------------------------------------------ duração sugerida */

    /** Mediana do tempo real de sala para o mesmo procedimento: primeiro do cirurgião, depois do serviço todo. */
    public Map<String, Object> sugestaoDuracao(String unidade, String codigo, String cirurgiao) {
        String cod = CirurgiaPreparoService.texto(codigo, 15);
        if (cod.isEmpty()) {
            return CirurgiaRegras.campos("casos", 0);
        }
        List<Object[]> linhas = em.createQuery("select t.entradaSala, t.saidaSala, c.nomecirurgiao, c.unidade "
                + "from CirurgiaTempo t, CirurgiaAgendamento c, CirurgiaProcedimento p "
                + "where c.idcirurgia = t.idcirurgia and p.idcirurgia = c.idcirurgia and p.codigo = :codigo and p.principal = true "
                + "and t.entradaSala is not null and t.saidaSala is not null order by t.entradaSala desc", Object[].class)
                .setParameter("codigo", cod).setMaxResults(300).getResultList();
        List<Integer> doCirurgiao = new ArrayList<>();
        List<Integer> doServico = new ArrayList<>();
        String nome = CirurgiaPreparoService.texto(cirurgiao, 160).toUpperCase(Locale.ROOT);
        for (Object[] l : linhas) {
            int min = (int) Duration.between((LocalDateTime) l[0], (LocalDateTime) l[1]).toMinutes();
            if (min < 5 || min > 1440 || (unidade != null && !unidade.isBlank() && !unidade.equalsIgnoreCase(String.valueOf(l[3])))) {
                continue;
            }
            doServico.add(min);
            if (!nome.isEmpty() && nome.equalsIgnoreCase(String.valueOf(l[2]).trim())) {
                doCirurgiao.add(min);
            }
        }
        List<Integer> base = doCirurgiao.size() >= MINIMO_CASOS ? doCirurgiao : doServico;
        if (base.size() < MINIMO_CASOS) {
            return CirurgiaRegras.campos("casos", base.size());
        }
        return CirurgiaRegras.campos("casos", base.size(), "base", base == doCirurgiao ? "CIRURGIAO" : "SERVICO",
                "medianaMin", CirurgiaRegras.mediana(base), "p80Min", CirurgiaRegras.percentil(base, 0.8),
                "sugestaoMin", (int) (Math.ceil(CirurgiaRegras.percentil(base, 0.8) / 15.0) * 15));
    }

    /* ------------------------------------------------------------ cartões de preferência */

    public List<CirurgiaCartaoPreferencia> cartoes(String unidade, String codigo, String cirurgiao) {
        StringBuilder q = new StringBuilder("ativo = true");
        List<Object> p = new ArrayList<>();
        if (unidade != null && !unidade.isBlank()) {
            p.add(unidade);
            q.append(" and unidade = ?").append(p.size());
        }
        if (codigo != null && !codigo.isBlank()) {
            p.add(codigo.trim());
            q.append(" and procedimentoCodigo = ?").append(p.size());
            // Cartão sem cirurgião é o padrão do serviço; o do próprio cirurgião vem primeiro.
            p.add(chaveCirurgiao(cirurgiao));
            q.append(" and (cirurgiao = '' or cirurgiao = ?").append(p.size()).append(") order by cirurgiao desc");
        } else {
            q.append(" order by procedimentoDescricao, cirurgiao");
        }
        return CirurgiaCartaoPreferencia.list(q.toString(), p.toArray());
    }

    private static String chaveCirurgiao(String nome) {
        return CirurgiaPreparoService.texto(nome, 80).toUpperCase(Locale.ROOT);
    }

    @Transactional
    public CirurgiaCartaoPreferencia salvarCartao(Long id, CirurgiaCartaoPreferencia d, String unidade, AuthenticatedUser user) {
        if (d == null || CirurgiaPreparoService.vazio(d.procedimentoCodigo) || CirurgiaPreparoService.vazio(d.procedimentoDescricao)) {
            throw new IllegalArgumentException("Escolha o procedimento do cartão.");
        }
        if (CirurgiaPreparoService.vazio(unidade)) {
            throw new IllegalArgumentException("Unidade é obrigatória.");
        }
        CirurgiaCartaoPreferencia c = id == null ? new CirurgiaCartaoPreferencia() : cartao(id, unidade);
        Map<String, Object> antes = retrato(c);
        c.cirurgiao = chaveCirurgiao(d.cirurgiao);
        c.procedimentoCodigo = CirurgiaPreparoService.texto(d.procedimentoCodigo, 15);
        c.procedimentoDescricao = CirurgiaPreparoService.texto(d.procedimentoDescricao, 200);
        long iguais = CirurgiaCartaoPreferencia.count(
                "unidade = ?1 and cirurgiao = ?2 and procedimentoCodigo = ?3 and ativo = true and idcartao <> ?4",
                unidade, c.cirurgiao, c.procedimentoCodigo, id == null ? -1L : id);
        if (iguais > 0) {
            throw new IllegalArgumentException("Já existe um cartão para este procedimento e cirurgião.");
        }
        if (d.duracaoMin != null && (d.duracaoMin < 15 || d.duracaoMin > 1440)) {
            throw new IllegalArgumentException("Duração deve estar entre 15 e 1440 minutos.");
        }
        c.unidade = unidade;
        c.posicao = CirurgiaPreparoService.texto(d.posicao, 120);
        c.caixas = CirurgiaPreparoService.texto(d.caixas, 4000);
        c.materiais = CirurgiaPreparoService.texto(d.materiais, 4000);
        c.equipamentos = CirurgiaPreparoService.texto(d.equipamentos, 4000);
        c.antibiotico = CirurgiaPreparoService.texto(d.antibiotico, 120);
        c.duracaoMin = d.duracaoMin;
        c.observacao = CirurgiaPreparoService.texto(d.observacao, 4000);
        c.ativo = true;
        c.atualizadoEm = LocalDateTime.now();
        c.usuarioRegistro = user == null ? null : user.matricula();
        c.persist();
        rastro.registrar(unidade, "cartão " + c.procedimentoCodigo, id == null ? "CARTÃO DE PREFERÊNCIA CRIADO" : "CARTÃO DE PREFERÊNCIA ALTERADO",
                CirurgiaRegras.diferencas(antes, retrato(c)), user);
        return c;
    }

    @Transactional
    public void inativarCartao(long id, String unidade, AuthenticatedUser user) {
        CirurgiaCartaoPreferencia c = cartao(id, unidade);
        c.ativo = false;
        c.atualizadoEm = LocalDateTime.now();
        c.usuarioRegistro = user == null ? null : user.matricula();
        rastro.registrar(c.unidade, "cartão " + c.procedimentoCodigo, "CARTÃO DE PREFERÊNCIA EXCLUÍDO",
                CirurgiaRegras.descrever(retrato(c)), user);
    }

    private CirurgiaCartaoPreferencia cartao(long id, String unidade) {
        CirurgiaCartaoPreferencia c = CirurgiaCartaoPreferencia.findById(id);
        if (c == null || !c.ativo || (!CirurgiaPreparoService.vazio(unidade) && !unidade.equalsIgnoreCase(c.unidade))) {
            throw new IllegalArgumentException("Cartão não encontrado nesta unidade.");
        }
        return c;
    }

    private static Map<String, Object> retrato(CirurgiaCartaoPreferencia c) {
        return CirurgiaRegras.campos("cirurgião", c.cirurgiao, "procedimento", c.procedimentoDescricao, "posição", c.posicao,
                "caixas", c.caixas, "materiais", c.materiais, "equipamentos", c.equipamentos, "antibiótico", c.antibiotico,
                "duração (min)", c.duracaoMin, "observação", c.observacao);
    }

    /* ------------------------------------------------------------ indicadores */

    public Map<String, Object> indicadores(String unidade, List<CirurgiaAgendamento> periodo, LocalDate inicio, LocalDate fim) {
        List<Integer> ids = ids(periodo);
        Map<Integer, CirurgiaTempo> tempos = tempos(ids);
        LocalDateTime agora = LocalDateTime.now();

        Map<String, List<CirurgiaAgendamento>> porSalaDia = new TreeMap<>();
        Map<String, List<Integer>> minutosPorEspecialidade = new TreeMap<>();
        Map<String, List<Integer>> minutosPorCirurgiao = new TreeMap<>();
        List<Integer> atrasos = new ArrayList<>();
        List<Integer> desvios = new ArrayList<>();
        Map<String, Integer> minutosPorSala = new HashMap<>();
        int semAtraso = 0;
        for (CirurgiaAgendamento c : periodo) {
            CirurgiaTempo t = tempos.get(c.getIdcirurgia());
            if (t == null || t.getEntradaSala() == null) {
                continue;
            }
            porSalaDia.computeIfAbsent(c.getIdsala() + "|" + t.getEntradaSala().toLocalDate(), k -> new ArrayList<>()).add(c);
            int atraso = (int) Duration.between(c.getDataPrevista(), t.getEntradaSala()).toMinutes();
            atrasos.add(Math.max(0, atraso));
            if (atraso <= TOLERANCIA_MIN) {
                semAtraso++;
            }
            if (t.getSaidaSala() != null) {
                int min = (int) Duration.between(t.getEntradaSala(), t.getSaidaSala()).toMinutes();
                desvios.add(Math.abs(min - c.getDuracaoPrevistaMin()));
                minutosPorSala.merge(String.valueOf(c.getIdsala()), min, Integer::sum);
                minutosPorEspecialidade.computeIfAbsent(rotulo(c.getEspecialidade()), k -> new ArrayList<>()).add(min);
                minutosPorCirurgiao.computeIfAbsent(rotulo(c.getNomecirurgiao()), k -> new ArrayList<>()).add(min);
            }
        }

        List<Integer> turnovers = new ArrayList<>();
        int primeiras = 0;
        int primeirasNoHorario = 0;
        for (List<CirurgiaAgendamento> dia : porSalaDia.values()) {
            dia.sort(Comparator.comparing(c -> tempos.get(c.getIdcirurgia()).getEntradaSala()));
            primeiras++;
            CirurgiaAgendamento primeira = dia.get(0);
            if (!tempos.get(primeira.getIdcirurgia()).getEntradaSala().isAfter(primeira.getDataPrevista().plusMinutes(TOLERANCIA_MIN))) {
                primeirasNoHorario++;
            }
            for (int i = 1; i < dia.size(); i++) {
                LocalDateTime saida = tempos.get(dia.get(i - 1).getIdcirurgia()).getSaidaSala();
                long min = saida == null ? -1
                        : Duration.between(saida, tempos.get(dia.get(i).getIdcirurgia()).getEntradaSala()).toMinutes();
                if (min >= 0 && min <= TURNOVER_MAXIMO_MIN) {
                    turnovers.add((int) min);
                }
            }
        }

        // Dias decorridos, sem fim de semana: sala eletiva não abre sábado e domingo.
        long dias = inicio.datesUntil(min(fim, agora.toLocalDate()).plusDays(1)).filter(d -> d.getDayOfWeek().getValue() < 6).count();
        List<Map<String, Object>> ocupacao = new ArrayList<>();
        long disponivelTotal = 0;
        long usadoTotal = 0;
        for (CirurgiaSala s : salas.listarPorUnidade(unidade, true)) {
            long disponivel = expediente(s) * dias;
            int usado = minutosPorSala.getOrDefault(String.valueOf(s.getIdsala()), 0);
            disponivelTotal += disponivel;
            usadoTotal += usado;
            ocupacao.add(CirurgiaRegras.campos("sala", s.getNome(), "minutosUsados", usado, "minutosDisponiveis", disponivel,
                    "percentual", percentual(usado, disponivel)));
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ocupacaoPercentual", percentual(usadoTotal, disponivelTotal));
        m.put("ocupacaoPorSala", ocupacao);
        m.put("turnoverMedianoMin", CirurgiaRegras.mediana(turnovers));
        m.put("turnoverCasos", turnovers.size());
        m.put("primeiraNoHorarioPercentual", primeiras == 0 ? null : percentual(primeirasNoHorario, primeiras));
        m.put("primeiraNoHorarioCasos", primeiras);
        m.put("noHorarioPercentual", atrasos.isEmpty() ? null : percentual(semAtraso, atrasos.size()));
        m.put("atrasoMedianoMin", CirurgiaRegras.mediana(atrasos));
        m.put("desvioDuracaoMedianoMin", CirurgiaRegras.mediana(desvios));
        m.put("porEspecialidade", agrupado(minutosPorEspecialidade));
        m.put("porCirurgiao", agrupado(minutosPorCirurgiao));
        seguranca(m, ids, tempos);
        suspensoes(m, periodo);
        return m;
    }

    private void seguranca(Map<String, Object> m, List<Integer> ids, Map<Integer, CirurgiaTempo> tempos) {
        List<Integer> operadas = ids.stream().filter(i -> tempos.get(i) != null && tempos.get(i).getInicioCirurgia() != null).toList();
        Map<Integer, Long> conformes = new HashMap<>();
        Map<Integer, CirurgiaPreparo> preparos = new HashMap<>();
        List<Integer> permanencias = new ArrayList<>();
        if (!ids.isEmpty()) {
            List<CirurgiaChecklist> ck = CirurgiaChecklist.list("idcirurgia in ?1 and conforme = true", ids);
            conformes = ck.stream().collect(Collectors.groupingBy(CirurgiaChecklist::getIdcirurgia, Collectors.counting()));
            for (CirurgiaPreparo p : CirurgiaPreparo.<CirurgiaPreparo>list("idcirurgia in ?1", ids)) {
                preparos.put(p.idcirurgia, p);
            }
            for (CirurgiaSrpa s : CirurgiaSrpa.<CirurgiaSrpa>list("idcirurgia in ?1 and saidaEm is not null", ids)) {
                permanencias.add((int) Duration.between(s.entradaEm, s.saidaEm).toMinutes());
            }
        }
        int completos = 0;
        int indicados = 0;
        int noTempo = 0;
        for (Integer id : operadas) {
            if (conformes.getOrDefault(id, 0L) >= 3) {
                completos++;
            }
            CirurgiaPreparo p = preparos.get(id);
            if (p != null && Boolean.TRUE.equals(p.antibioticoIndicado)) {
                indicados++;
                if (p.antibioticoEm != null && CirurgiaRegras.antibioticoNoTempo(p.antibioticoNome, p.antibioticoEm,
                        tempos.get(id).getInicioCirurgia())) {
                    noTempo++;
                }
            }
        }
        m.put("checklistCompletoPercentual", operadas.isEmpty() ? null : percentual(completos, operadas.size()));
        m.put("checklistCasos", operadas.size());
        m.put("antibioticoNoTempoPercentual", indicados == 0 ? null : percentual(noTempo, indicados));
        m.put("antibioticoCasos", indicados);
        m.put("permanenciaSrpaMedianaMin", CirurgiaRegras.mediana(permanencias));
        m.put("permanenciaSrpaCasos", permanencias.size());
    }

    private void suspensoes(Map<String, Object> m, List<CirurgiaAgendamento> periodo) {
        List<Integer> suspensas = periodo.stream().filter(c -> "SUSPENSA".equals(c.getStatus())).map(CirurgiaAgendamento::getIdcirurgia).toList();
        long evitaveis = suspensas.isEmpty() ? 0
                : CirurgiaSuspensao.<CirurgiaSuspensao>list("idcirurgia in ?1", suspensas).stream()
                        .filter(s -> SUSPENSAO_EVITAVEL.contains(s.getCategoria())).map(CirurgiaSuspensao::getIdcirurgia).distinct().count();
        m.put("suspensoesEvitaveis", evitaveis);
        m.put("suspensoesEvitaveisPercentual", suspensas.isEmpty() ? null : percentual(evitaveis, suspensas.size()));
    }

    private static List<Map<String, Object>> agrupado(Map<String, List<Integer>> grupos) {
        return grupos.entrySet().stream()
                .map(e -> CirurgiaRegras.campos("nome", e.getKey(), "cirurgias", e.getValue().size(), "medianaMin", CirurgiaRegras.mediana(e.getValue())))
                .sorted(Comparator.comparing((Map<String, Object> g) -> (Integer) g.get("cirurgias")).reversed()).limit(15).toList();
    }

    static long expediente(CirurgiaSala s) {
        try {
            long min = Duration.between(LocalTime.parse(s.getHoraInicioExpediente()), LocalTime.parse(s.getHoraFimExpediente())).toMinutes();
            return min <= 0 ? min + 1440 : min;
        } catch (RuntimeException e) {
            return 720;
        }
    }

    static Double percentual(long parte, long total) {
        return total <= 0 ? null : Math.round(parte * 1000.0 / total) / 10.0;
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private static String rotulo(String v) {
        return CirurgiaPreparoService.vazio(v) ? "Não informado" : v.trim();
    }

    private static List<Integer> ids(List<CirurgiaAgendamento> lista) {
        return lista.stream().map(CirurgiaAgendamento::getIdcirurgia).toList();
    }

    private static Map<Integer, CirurgiaTempo> tempos(List<Integer> ids) {
        Map<Integer, CirurgiaTempo> m = new HashMap<>();
        if (!ids.isEmpty()) {
            for (CirurgiaTempo t : CirurgiaTempo.<CirurgiaTempo>list("idcirurgia in ?1", ids)) {
                m.put(t.getIdcirurgia(), t);
            }
        }
        return m;
    }

    private static Map<Integer, String> procedimentos(List<Integer> ids) {
        Map<Integer, String> m = new HashMap<>();
        if (!ids.isEmpty()) {
            for (CirurgiaProcedimento p : CirurgiaProcedimento.<CirurgiaProcedimento>list("idcirurgia in ?1 order by principal desc, idprocedimento", ids)) {
                m.putIfAbsent(p.getIdcirurgia(), p.getDescricao());
            }
        }
        return m;
    }
}
