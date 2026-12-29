package br.com.iv.ccih;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import br.com.iv.ccih.CcihStewardshipRules.Atb;
import br.com.iv.ccih.CcihStewardshipRules.Curso;
import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Stewardship de antimicrobianos (V317): internados em uso de antimicrobiano com dia de terapia e alertas,
 * parecer da CCIH com retorno ao prescritor (aparece na prescricao) e indicadores (DOT/1.000 pacientes-dia,
 * time-out, aceitacao). Le a prescricao estruturada e a prescricao antiga em texto.
 */
@ApplicationScoped
public class CcihStewardshipService {

    private static final int LIMITE_INTERNADOS = 500;
    private static final int MIN_RECOMENDACAO = 10;
    private static final Set<String> SAI_DO_ESQUEMA = Set.of("SUSPENDER", "DESCALONAR", "TROCAR_VO", "TROCAR_ESQUEMA");

    /** Prefixos dos nomes do catalogo para filtrar a prescricao no banco (o filtro fino e o identificar). */
    private static final String RADICAIS = CcihStewardshipRules.CATALOGO.stream()
            .map(a -> a.codigo().split("_")[0])
            .map(n -> n.substring(0, Math.min(7, n.length())))
            .distinct().collect(Collectors.joining("|")) + "|COLISTI";

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    CcihNotificacaoService notificacao;

    // ---------------------------------------------------------------- comuns

    private static String texto(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    private static Integer inteiro(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.valueOf(o.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDateTime dataHoraDe(Object o) {
        if (o instanceof Timestamp t) return t.toLocalDateTime();
        if (o instanceof LocalDateTime t) return t;
        if (o instanceof java.sql.Date d) return d.toLocalDate().atStartOfDay();
        if (o instanceof LocalDate d) return d.atStartOfDay();
        return null;
    }

    private static String limitar(String v, int max) {
        if (v == null) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(limitar(evento, 250));
        logService.salvarLogAsync(log);
    }

    private static Map<String, Object> atbMap(Atb a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("codigo", a.codigo());
        m.put("nome", a.nome());
        m.put("classe", a.classe());
        m.put("reserva", a.tem(CcihStewardshipRules.RESERVA));
        return m;
    }

    /** Intervalo de uso de um antimicrobiano (fim null = em uso). */
    private record Uso(String codigo, LocalDateTime inicio, LocalDateTime fim, boolean parenteral) {
    }

    // ---------------------------------------------------------------- leitura da prescricao

    /** Usos por BAM: itens da prescricao estruturada e dias da prescricao antiga (texto). */
    @SuppressWarnings("unchecked")
    private Map<Integer, List<Uso>> usos(List<Integer> bams, LocalDateTime agora) {
        Map<Integer, List<Uso>> r = new HashMap<>();
        if (bams.isEmpty()) return r;
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT i.idbam, i.medicamento, i.via, i.status, i.criado_em, i.suspenso_em
                FROM prescricao_item_estruturado i
                WHERE i.idbam IN (:bams) AND upper(coalesce(i.tipo_item, 'MEDICAMENTO')) = 'MEDICAMENTO'
                  AND i.medicamento ~* :radicais""")
                .setParameter("bams", bams).setParameter("radicais", RADICAIS).getResultList()) {
            Atb a = CcihStewardshipRules.identificar(texto(l[1]));
            LocalDateTime ini = dataHoraDe(l[4]);
            if (a == null || ini == null || ini.isAfter(agora.plusHours(1))) continue;
            boolean ativo = "ATIVO".equalsIgnoreCase(texto(l[3]));
            LocalDateTime fim = ativo ? null : dataHoraDe(l[5]);
            if (!ativo && fim == null) continue;
            r.computeIfAbsent(inteiro(l[0]), k -> new ArrayList<>())
                    .add(new Uso(a.codigo(), ini, fim, CcihStewardshipRules.parenteral(texto(l[2]))));
        }
        // Prescricao antiga: cada linha vale o dia; dias seguidos viram um uso (em uso se prescrito hoje ou ontem).
        Map<Integer, Map<String, TreeSet<LocalDate>>> dias = new HashMap<>();
        Map<String, Boolean> viaParenteral = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT p.bam, p.data, p.hora, p.prescricao FROM prescricao p
                WHERE p.bam IN (:bams) AND coalesce(p.inativo, false) = false AND p.prescricao ~* :radicais""")
                .setParameter("bams", bams).setParameter("radicais", RADICAIS).getResultList()) {
            Atb a = CcihStewardshipRules.identificar(texto(l[3]));
            LocalDateTime q = CcihTriagemService.dataHora(texto(l[1]), texto(l[2]));
            if (a == null || q == null || q.isAfter(agora.plusHours(1))) continue;
            int bam = inteiro(l[0]);
            dias.computeIfAbsent(bam, k -> new HashMap<>()).computeIfAbsent(a.codigo(), k -> new TreeSet<>()).add(q.toLocalDate());
            viaParenteral.merge(bam + "|" + a.codigo(), CcihStewardshipRules.parenteral(texto(l[3])), Boolean::logicalOr);
        }
        LocalDate hoje = agora.toLocalDate();
        dias.forEach((bam, porAtb) -> porAtb.forEach((cod, ds) -> {
            boolean parenteral = viaParenteral.getOrDefault(bam + "|" + cod, true);
            List<LocalDate[]> runs = corridas(ds);
            for (int i = 0; i < runs.size(); i++) {
                LocalDate[] run = runs.get(i);
                boolean emUso = i == runs.size() - 1 && !run[1].isBefore(hoje.minusDays(1));
                r.computeIfAbsent(bam, k -> new ArrayList<>())
                        .add(new Uso(cod, run[0].atStartOfDay(), emUso ? null : run[1].atTime(23, 59), parenteral));
            }
        }));
        return r;
    }

    /** Curso em uso de cada antimicrobiano: junta usos que se encostam (intervalo de ate 24 h). */
    private static Map<String, Uso> emUso(List<Uso> usos) {
        Map<String, List<Uso>> porAtb = new LinkedHashMap<>();
        for (Uso u : usos) porAtb.computeIfAbsent(u.codigo(), k -> new ArrayList<>()).add(u);
        Map<String, Uso> r = new LinkedHashMap<>();
        porAtb.forEach((cod, lista) -> {
            lista.sort(Comparator.comparing(Uso::inicio));
            LocalDateTime ini = null;
            LocalDateTime fim = null; // null = aberto
            boolean parenteral = true;
            boolean temGrupo = false;
            for (Uso u : lista) {
                boolean junta = temGrupo && (fim == null || !u.inicio().isAfter(fim.plusHours(24)));
                if (!junta) {
                    ini = u.inicio();
                    fim = u.fim();
                    temGrupo = true;
                } else if (fim != null) {
                    fim = u.fim() == null || u.fim().isAfter(fim) ? u.fim() : fim;
                }
                parenteral = u.parenteral(); // via do item mais recente
            }
            if (temGrupo && fim == null) r.put(cod, new Uso(cod, ini, null, parenteral));
        });
        return r;
    }

    /** Corridas de dias seguidos (inicio e fim inclusivos). */
    private static List<LocalDate[]> corridas(TreeSet<LocalDate> dias) {
        List<LocalDate[]> r = new ArrayList<>();
        LocalDate ini = null;
        LocalDate ant = null;
        for (LocalDate d : dias) {
            if (ini == null) ini = d;
            else if (ChronoUnit.DAYS.between(ant, d) > 1) {
                r.add(new LocalDate[] {ini, ant});
                ini = d;
            }
            ant = d;
        }
        if (ini != null) r.add(new LocalDate[] {ini, ant});
        return r;
    }

    // ---------------------------------------------------------------- painel

    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        LocalDateTime agora = LocalDateTime.now();
        List<Object[]> internados = em.createNativeQuery("""
                SELECT DISTINCT ON (n.nbam) n.nbam, p.nome, p.prontuario, s.setor, l.local
                FROM novointernado n
                JOIN bam b ON b.idbam = n.nbam
                JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                LEFT JOIN localcenso l ON l.idsetorlocalcenso = n.local_idsetorlocalcenso
                WHERE n.unidade = :un AND coalesce(n.alta, false) = false
                ORDER BY n.nbam DESC""")
                .setParameter("un", un).setMaxResults(LIMITE_INTERNADOS).getResultList();
        List<Integer> bams = new ArrayList<>();
        for (Object[] l : internados) bams.add(inteiro(l[0]));

        Map<Integer, List<Uso>> usos = usos(bams, agora);
        Map<Integer, List<LocalDateTime>> culturas = new HashMap<>();
        Map<Integer, List<CcihStewardshipIntervencao>> intervencoes = new HashMap<>();
        if (!bams.isEmpty()) {
            for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                    SELECT p.bam, p.dt, p.hr FROM pedidomedico2 p
                    WHERE p.bam IN (:bams) AND p.pedido ILIKE '%CULTURA%'""").setParameter("bams", bams).getResultList()) {
                LocalDateTime q = CcihTriagemService.dataHora(texto(l[1]), texto(l[2]));
                if (q != null) culturas.computeIfAbsent(inteiro(l[0]), k -> new ArrayList<>()).add(q);
            }
            for (CcihStewardshipIntervencao i : CcihStewardshipIntervencao.<CcihStewardshipIntervencao>list(
                    "unidade = ?1 and idbam in ?2 order by registradoEm", un, bams)) {
                intervencoes.computeIfAbsent(i.idbam, k -> new ArrayList<>()).add(i);
            }
        }

        Map<String, Integer> contAlertas = new LinkedHashMap<>();
        CcihStewardshipRules.ALERTAS.keySet().forEach(k -> contAlertas.put(k, 0));
        List<Map<String, Object>> pacientes = new ArrayList<>();
        Map<Integer, Set<String>> ativosPorBam = new HashMap<>();
        int cursosTotal = 0;
        int comAlerta = 0;
        for (Object[] p : internados) {
            int bam = inteiro(p[0]);
            Map<String, Uso> ativos = emUso(usos.getOrDefault(bam, List.of()));
            ativosPorBam.put(bam, ativos.keySet());
            if (ativos.isEmpty()) continue;
            List<CcihStewardshipIntervencao> ints = intervencoes.getOrDefault(bam, List.of());
            List<Map<String, Object>> cursos = new ArrayList<>();
            Set<String> alertasPaciente = new TreeSet<>();
            for (Uso uso : ativos.values()) {
                Atb a = CcihStewardshipRules.porCodigo(uso.codigo());
                CcihStewardshipIntervencao ultima = null;
                for (CcihStewardshipIntervencao i : ints) {
                    if (uso.codigo().equals(i.antimicrobiano) && !i.registradoEm.isBefore(uso.inicio())) ultima = i;
                }
                LocalDateTime iniCultura = uso.inicio().minusHours(48);
                boolean temCultura = culturas.getOrDefault(bam, List.of()).stream().anyMatch(q -> !q.isBefore(iniCultura));
                List<String> alertas = CcihStewardshipRules.alertas(
                        new Curso(uso.codigo(), uso.inicio(), uso.parenteral(), ultima == null ? null : ultima.registradoEm),
                        agora, temCultura);
                alertas.forEach(k -> contAlertas.merge(k, 1, Integer::sum));
                alertasPaciente.addAll(alertas);
                Map<String, Object> c = atbMap(a);
                c.put("inicio", uso.inicio().toString());
                c.put("dia", CcihStewardshipRules.diaTerapia(uso.inicio(), agora));
                c.put("parenteral", uso.parenteral());
                c.put("temCultura", temCultura);
                c.put("alertas", alertas);
                c.put("ultimaIntervencao", ultima == null ? null : intervencaoMap(ultima));
                cursos.add(c);
                cursosTotal++;
            }
            List<String> redundancias = CcihStewardshipRules.redundancias(new ArrayList<>(ativos.keySet()));
            if (!redundancias.isEmpty()) {
                contAlertas.merge("REDUNDANCIA", 1, Integer::sum);
                alertasPaciente.add("REDUNDANCIA");
            }
            if (!alertasPaciente.isEmpty()) comAlerta++;
            cursos.sort(Comparator.comparing(c -> -((Number) c.get("dia")).intValue()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idbam", bam);
            m.put("nome", p[1]);
            m.put("prontuario", p[2]);
            m.put("setor", p[3]);
            m.put("leito", p[4]);
            m.put("cursos", cursos);
            m.put("redundancias", redundancias);
            m.put("alertas", alertasPaciente);
            m.put("pendentes", ints.stream().filter(i -> CcihStewardshipRules.PENDENTE.equals(i.desfecho)).count());
            pacientes.add(m);
        }
        pacientes.sort(Comparator.comparing((Map<String, Object> m) -> ((Set<?>) m.get("alertas")).isEmpty())
                .thenComparing(m -> texto(m.get("nome"))));

        // Recomendacoes aguardando desfecho (ultimos 30 dias), com dica quando o antimicrobiano ja saiu da prescricao.
        List<CcihStewardshipIntervencao> pend = CcihStewardshipIntervencao.<CcihStewardshipIntervencao>find(
                "unidade = ?1 and desfecho = ?2 and registradoEm >= ?3 order by registradoEm desc",
                un, CcihStewardshipRules.PENDENTE, agora.minusDays(30)).page(0, 200).list();
        Map<Integer, String> nomes = new HashMap<>();
        internados.forEach(l -> nomes.put(inteiro(l[0]), texto(l[1])));
        Map<Integer, String> nomesFora = nomesDosBams(pend.stream().map(i -> i.idbam).filter(b -> !nomes.containsKey(b)).toList());
        List<Map<String, Object>> aguardando = new ArrayList<>();
        for (CcihStewardshipIntervencao i : pend) {
            Map<String, Object> m = intervencaoMap(i);
            m.put("idbam", i.idbam);
            m.put("paciente", nomes.containsKey(i.idbam) ? nomes.get(i.idbam) : nomesFora.get(i.idbam));
            m.put("internado", nomes.containsKey(i.idbam));
            if (SAI_DO_ESQUEMA.contains(i.tipo) && nomes.containsKey(i.idbam)
                    && !ativosPorBam.getOrDefault(i.idbam, Set.of()).contains(i.antimicrobiano)) {
                m.put("dica", "O antimicrobiano saiu da prescrição depois da recomendação: provável aceite.");
            }
            aguardando.add(m);
        }

        Map<String, Object> totais = new LinkedHashMap<>();
        totais.put("internados", internados.size());
        totais.put("emUso", pacientes.size());
        totais.put("cursos", cursosTotal);
        totais.put("comAlerta", comAlerta);
        totais.put("aguardando", aguardando.size());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("geradoEm", agora.toString());
        r.put("totais", totais);
        r.put("alertas", contAlertas.entrySet().stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", e.getKey());
            m.put("rotulo", CcihStewardshipRules.ALERTAS.get(e.getKey()));
            m.put("quantidade", e.getValue());
            return m;
        }).toList());
        r.put("pacientes", pacientes);
        r.put("aguardando", aguardando);
        r.put("tipos", CcihStewardshipRules.TIPOS);
        r.put("rotulosAlertas", CcihStewardshipRules.ALERTAS);
        log(un, "CCIH: consultou stewardship (" + pacientes.size() + " em antimicrobiano) - por matricula " + u.matricula());
        return r;
    }

    @SuppressWarnings("unchecked")
    private Map<Integer, String> nomesDosBams(List<Integer> bams) {
        Map<Integer, String> r = new HashMap<>();
        if (bams.isEmpty()) return r;
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "SELECT b.idbam, p.nome FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente WHERE b.idbam IN (:bams)")
                .setParameter("bams", bams).getResultList()) {
            r.put(inteiro(l[0]), texto(l[1]));
        }
        return r;
    }

    private static Map<String, Object> intervencaoMap(CcihStewardshipIntervencao i) {
        Map<String, Object> m = new LinkedHashMap<>();
        Atb a = CcihStewardshipRules.porCodigo(i.antimicrobiano);
        m.put("id", i.id);
        m.put("antimicrobiano", i.antimicrobiano);
        m.put("antimicrobianoNome", a == null ? i.antimicrobiano : a.nome());
        m.put("tipo", i.tipo);
        m.put("tipoRotulo", CcihStewardshipRules.TIPOS.getOrDefault(i.tipo, i.tipo));
        m.put("recomendacao", i.recomendacao);
        m.put("registradoEm", i.registradoEm == null ? null : i.registradoEm.toString());
        m.put("registradoPor", i.registradoPor);
        m.put("desfecho", i.desfecho);
        m.put("desfechoRotulo", CcihStewardshipRules.DESFECHOS.getOrDefault(i.desfecho, i.desfecho));
        m.put("desfechoObs", i.desfechoObs);
        m.put("diaTerapia", i.diaTerapia);
        return m;
    }

    // ---------------------------------------------------------------- registrar / desfecho

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> registrar(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Integer idbam = inteiro(p == null ? null : p.get("idbam"));
        if (idbam == null || idbam <= 0) throw new IllegalArgumentException("Informe o BAM.");
        List<Object[]> in = em.createNativeQuery("""
                SELECT b.paciente_idpaciente, s.setor FROM novointernado n
                JOIN bam b ON b.idbam = n.nbam
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam = :bam AND n.unidade = :un AND coalesce(n.alta, false) = false""")
                .setParameter("bam", idbam).setParameter("un", un).setMaxResults(1).getResultList();
        if (in.isEmpty()) throw new IllegalArgumentException("BAM " + idbam + " nao esta internado nesta unidade.");
        Atb a = CcihStewardshipRules.porCodigo(texto(p.get("antimicrobiano")));
        if (a == null) throw new IllegalArgumentException("Antimicrobiano invalido.");
        String tipo = CcihRules.codigo(CcihStewardshipRules.TIPOS, texto(p.get("tipo")), "Tipo de parecer");
        String recomendacao = texto(p.get("recomendacao"));
        if (!CcihStewardshipRules.MANTER.equals(tipo) && recomendacao.length() < MIN_RECOMENDACAO) {
            throw new IllegalArgumentException("Descreva a recomendacao para a equipe (pelo menos " + MIN_RECOMENDACAO + " caracteres).");
        }
        Integer dia = inteiro(p.get("diaTerapia"));
        CcihStewardshipIntervencao i = new CcihStewardshipIntervencao();
        i.unidade = un;
        i.idbam = idbam;
        i.idpaciente = inteiro(in.get(0)[0]);
        i.setor = limitar(in.get(0)[1] == null ? null : texto(in.get(0)[1]), 120);
        i.antimicrobiano = a.codigo();
        i.diaTerapia = dia != null && dia >= 1 && dia <= 365 ? dia : null;
        i.tipo = tipo;
        i.recomendacao = recomendacao.isEmpty() ? null : limitar(recomendacao, 1000);
        i.registradoEm = LocalDateTime.now();
        i.registradoPor = limitar(nome(u), 120);
        i.registradoPorMatricula = u.matricula();
        i.desfecho = CcihStewardshipRules.MANTER.equals(tipo) ? CcihStewardshipRules.NAO_SE_APLICA : CcihStewardshipRules.PENDENTE;
        i.persist();
        log(un, "CCIH: stewardship " + tipo + " para " + a.codigo() + " no BAM " + idbam + " (id " + i.id + ") - por matricula " + u.matricula());
        return intervencaoMap(i);
    }

    @Transactional
    public Map<String, Object> desfecho(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String desfecho = texto(p == null ? null : p.get("desfecho")).toUpperCase();
        if (!"ACEITA".equals(desfecho) && !"NAO_ACEITA".equals(desfecho)) {
            throw new IllegalArgumentException("Desfecho deve ser aceita ou nao aceita.");
        }
        String obs = texto(p.get("observacao"));
        if ("NAO_ACEITA".equals(desfecho) && obs.length() < 5) {
            throw new IllegalArgumentException("Registre o motivo informado pela equipe.");
        }
        CcihStewardshipIntervencao i = id == null ? null : CcihStewardshipIntervencao.findById(id);
        if (i == null || !un.equalsIgnoreCase(i.unidade)) throw new IllegalArgumentException("Recomendacao nao encontrada nesta unidade.");
        if (CcihStewardshipRules.MANTER.equals(i.tipo)) throw new IllegalArgumentException("Parecer de manter nao tem desfecho.");
        i.desfecho = desfecho;
        i.desfechoEm = LocalDateTime.now();
        i.desfechoPor = limitar(nome(u), 120);
        i.desfechoPorMatricula = u.matricula();
        i.desfechoObs = obs.isEmpty() ? null : limitar(obs, 500);
        log(un, "CCIH: stewardship desfecho " + desfecho + " (id " + id + ") - por matricula " + u.matricula());
        return intervencaoMap(i);
    }

    /** Recomendacoes da CCIH ainda sem desfecho para o BAM (aparecem na prescricao). */
    public List<Map<String, Object>> doBam(Integer idbam, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        if (idbam == null || idbam <= 0) return List.of();
        return CcihStewardshipIntervencao.<CcihStewardshipIntervencao>find(
                "unidade = ?1 and idbam = ?2 and desfecho = ?3 and registradoEm >= ?4 order by registradoEm desc",
                un, idbam, CcihStewardshipRules.PENDENTE, LocalDateTime.now().minusDays(14))
                .page(0, 10).list().stream().map(CcihStewardshipService::intervencaoMap).toList();
    }

    // ---------------------------------------------------------------- indicadores

    @SuppressWarnings("unchecked")
    public Map<String, Object> indicadores(String competencia, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym;
        try {
            ym = competencia == null || competencia.isBlank() ? YearMonth.now() : YearMonth.parse(competencia.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Competencia invalida; use aaaa-mm.");
        }
        LocalDate hoje = LocalDate.now();
        if (ym.isAfter(YearMonth.from(hoje))) throw new IllegalArgumentException("Competencia no futuro.");
        LocalDate de = ym.atDay(1);
        LocalDate fimMes = ym.atEndOfMonth();
        // Mes corrente: ate ontem, como o paciente-dia do censo.
        LocalDate ate = fimMes.isBefore(hoje) ? fimMes : hoje.minusDays(1);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("competencia", ym.toString());
        r.put("ate", ate.toString());
        long pacientesDia = notificacao.pacienteDiaPorSetor(un, ym).values().stream().mapToLong(Long::longValue).sum();
        r.put("pacientesDia", pacientesDia);

        // Periodo de internacao de cada BAM na unidade (limita os dias de terapia).
        Map<Integer, LocalDate[]> internacao = new HashMap<>();
        if (!ate.isBefore(de)) {
            for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                    SELECT DISTINCT ON (n.nbam) n.nbam, COALESCE(n.diainternacao, n.datainsercaoser), n.datadaacao, COALESCE(n.alta, false)
                    FROM novointernado n
                    WHERE n.unidade = :un AND n.nbam > 0
                      AND COALESCE(n.diainternacao, n.datainsercaoser) <= CAST(:ate AS date)
                      AND (COALESCE(n.alta, false) = false OR n.datadaacao >= CAST(:de AS date))
                    ORDER BY n.nbam, n.idninternado DESC""")
                    .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList()) {
                LocalDateTime ent = dataHoraDe(l[1]);
                LocalDateTime sai = Boolean.TRUE.equals(l[3]) ? dataHoraDe(l[2]) : null;
                if (ent == null) continue;
                internacao.put(inteiro(l[0]), new LocalDate[] {ent.toLocalDate(), sai == null ? ate : sai.toLocalDate()});
            }
        }
        List<Integer> bams = new ArrayList<>(internacao.keySet());
        Map<Integer, List<Uso>> usos = new HashMap<>();
        for (int i = 0; i < bams.size(); i += 2000) {
            usos.putAll(usos(bams.subList(i, Math.min(bams.size(), i + 2000)), ate.atTime(23, 59)));
        }

        // Dias de terapia (DOT): cada dia de cada antimicrobiano por BAM, dentro do mes e da internacao.
        Map<String, TreeSet<LocalDate>> diasPorCurso = new HashMap<>();
        usos.forEach((bam, lista) -> {
            LocalDate[] per = internacao.get(bam);
            for (Uso uso : lista) {
                LocalDate ini = uso.inicio().toLocalDate();
                LocalDate fim = uso.fim() == null ? ate : uso.fim().toLocalDate();
                if (ini.isBefore(per[0])) ini = per[0];
                if (fim.isAfter(per[1])) fim = per[1];
                for (LocalDate d = ini; !d.isAfter(fim); d = d.plusDays(1)) {
                    diasPorCurso.computeIfAbsent(bam + "|" + uso.codigo(), k -> new TreeSet<>()).add(d);
                }
            }
        });
        Map<String, Long> dotPorAtb = new HashMap<>();
        long dot = 0;
        for (Map.Entry<String, TreeSet<LocalDate>> e : diasPorCurso.entrySet()) {
            long noMes = e.getValue().subSet(de, true, ate, true).size();
            if (noMes == 0) continue;
            dot += noMes;
            dotPorAtb.merge(e.getKey().substring(e.getKey().indexOf('|') + 1), noMes, Long::sum);
        }
        r.put("dot", dot);
        r.put("dotPorMil", CcihStewardshipRules.dotPorMil(dot, pacientesDia));
        long pdFinal = pacientesDia;
        r.put("porAntimicrobiano", dotPorAtb.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(e -> {
                    Map<String, Object> m = atbMap(CcihStewardshipRules.porCodigo(e.getKey()));
                    m.put("dot", e.getValue());
                    m.put("dotPorMil", CcihStewardshipRules.dotPorMil(e.getValue(), pdFinal));
                    return m;
                }).toList());

        // Intervencoes do mes
        Map<String, Long> porTipo = new LinkedHashMap<>();
        CcihStewardshipRules.TIPOS.keySet().forEach(k -> porTipo.put(k, 0L));
        Map<String, Long> porDesfecho = new LinkedHashMap<>();
        CcihStewardshipRules.DESFECHOS.keySet().forEach(k -> porDesfecho.put(k, 0L));
        Map<String, List<LocalDateTime>> revisoes = new HashMap<>();
        for (CcihStewardshipIntervencao i : CcihStewardshipIntervencao.<CcihStewardshipIntervencao>list(
                "unidade = ?1 and registradoEm >= ?2 and registradoEm < ?3", un,
                de.minusDays(10).atStartOfDay(), fimMes.plusDays(1).atStartOfDay())) {
            revisoes.computeIfAbsent(i.idbam + "|" + i.antimicrobiano, k -> new ArrayList<>()).add(i.registradoEm);
            if (i.registradoEm.toLocalDate().isBefore(de)) continue;
            porTipo.merge(i.tipo, 1L, Long::sum);
            porDesfecho.merge(i.desfecho, 1L, Long::sum);
        }
        long total = porTipo.values().stream().mapToLong(Long::longValue).sum();
        long aceitas = porDesfecho.getOrDefault("ACEITA", 0L);
        long naoAceitas = porDesfecho.getOrDefault("NAO_ACEITA", 0L);
        Map<String, Object> intervencoes = new LinkedHashMap<>();
        intervencoes.put("total", total);
        intervencoes.put("aceitas", aceitas);
        intervencoes.put("naoAceitas", naoAceitas);
        intervencoes.put("pendentes", porDesfecho.getOrDefault(CcihStewardshipRules.PENDENTE, 0L));
        intervencoes.put("semMudanca", porDesfecho.getOrDefault(CcihStewardshipRules.NAO_SE_APLICA, 0L));
        intervencoes.put("taxaAceitacao", CcihStewardshipRules.aceitacao(aceitas, naoAceitas));
        intervencoes.put("porTipo", porTipo.entrySet().stream().filter(e -> e.getValue() > 0).map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", e.getKey());
            m.put("rotulo", CcihStewardshipRules.TIPOS.get(e.getKey()));
            m.put("quantidade", e.getValue());
            return m;
        }).toList());
        r.put("intervencoes", intervencoes);

        // Time-out: cursos que chegaram ao 3º dia no mes e tiveram parecer da CCIH depois das primeiras 24 h.
        long elegiveis = 0;
        long revisados = 0;
        long somaDias = 0;
        long cursosIniciados = 0;
        for (Map.Entry<String, TreeSet<LocalDate>> e : diasPorCurso.entrySet()) {
            for (LocalDate[] run : corridas(e.getValue())) {
                long dur = ChronoUnit.DAYS.between(run[0], run[1]) + 1;
                if (!run[0].isBefore(de) && !run[0].isAfter(ate)) {
                    cursosIniciados++;
                    somaDias += dur;
                }
                LocalDate d3 = run[0].plusDays(2);
                if (dur < 3 || d3.isBefore(de) || d3.isAfter(ate)) continue;
                elegiveis++;
                LocalDateTime desde = run[0].atStartOfDay().plusHours(24);
                LocalDateTime limite = run[1].plusDays(1).atStartOfDay();
                if (revisoes.getOrDefault(e.getKey(), List.of()).stream()
                        .anyMatch(q -> !q.isBefore(desde) && q.isBefore(limite))) revisados++;
            }
        }
        Map<String, Object> timeOut = new LinkedHashMap<>();
        timeOut.put("elegiveis", elegiveis);
        timeOut.put("revisados", revisados);
        timeOut.put("percentual", elegiveis == 0 ? null : Math.round(revisados * 1000.0 / elegiveis) / 10.0);
        r.put("timeOut", timeOut);
        r.put("cursosIniciados", cursosIniciados);
        r.put("duracaoMedia", cursosIniciados == 0 ? null : Math.round(somaDias * 10.0 / cursosIniciados) / 10.0);
        log(un, "CCIH: consultou indicadores de stewardship " + ym + " - por matricula " + u.matricula());
        return r;
    }
}
