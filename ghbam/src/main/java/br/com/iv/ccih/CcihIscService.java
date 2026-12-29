package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Vigilancia de ISC pos-alta: cada cirurgia encerrada no centro cirurgico entra na lista da CCIH,
 * que faz a busca ativa (contato nos dias 7, 15, 30 e, com implante, 60 e 90), registra os sinais
 * perguntados e, havendo ISC, gera o caso de IRAS. Indicadores por categoria obrigatoria da ANVISA.
 */
@ApplicationScoped
public class CcihIscService {

    /** Na primeira carga pega as cirurgias encerradas dos ultimos 120 dias. */
    private static final int JANELA_INICIAL_DIAS = 120;
    private static final String SETOR_POS_ALTA = "Vigilancia pos-alta";

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    ObjectMapper json;

    // ------------------------------------------------------------ utilitarios

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String limitar(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }

    private static LocalDate dataParam(String valor, String campo) {
        try {
            return LocalDate.parse(valor == null ? "" : valor.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(campo + " invalida; use aaaa-mm-dd.");
        }
    }

    private static LocalDate data(Object o) {
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime().toLocalDate();
        return o == null ? null : LocalDate.parse(String.valueOf(o).substring(0, 10));
    }

    private static Integer inteiro(Object o) {
        return o == null ? null : ((Number) o).intValue();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static long soma(Object a, Object b) {
        return (Long) a + (Long) b;
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(evento.length() > 250 ? evento.substring(0, 250) : evento);
        logService.salvarLogAsync(log);
    }

    private record Vig(long id, String unidade, Integer idcirurgia, String numero, Integer idbam, Integer idpaciente,
            String paciente, LocalDate dataCirurgia, String procedimento, String categoria, boolean implante,
            int prazoDias, String situacao, Long casoId, String motivo, String telefone, String origem) {
        LocalDate fim() {
            return dataCirurgia.plusDays(prazoDias);
        }
    }

    // ------------------------------------------------------------ carga das cirurgias

    /** A carga varre o centro cirurgico e o faturamento (afaturar e grande): no maximo a cada 10 min por unidade. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> ULTIMA_CARGA = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long INTERVALO_CARGA_MS = 10 * 60 * 1000L;

    /** Para outras telas da CCIH (ex.: profilaxia) que usam as cirurgias da vigilancia. */
    int garantirCarga(String un) {
        return sincronizarSeVencido(un, LocalDate.now());
    }

    private int sincronizarSeVencido(String un, LocalDate hoje) {
        long agora = System.currentTimeMillis();
        Long ultima = ULTIMA_CARGA.get(un);
        if (ultima != null && agora - ultima < INTERVALO_CARGA_MS) return 0;
        int n = sincronizar(un, hoje.minusDays(JANELA_INICIAL_DIAS));
        ULTIMA_CARGA.put(un, agora);
        return n;
    }

    /** Traz para a vigilancia as cirurgias encerradas que ainda nao estao nela. Devolve quantas entraram. */
    @Transactional
    public int sincronizar(String un, LocalDate desde) {
        @SuppressWarnings("unchecked")
        List<Object[]> novas = em.createNativeQuery("""
                SELECT a.idcirurgia, a.numero, a.idbam, a.idpaciente, a.nomepaciente,
                       CAST(COALESCE(t.fim_cirurgia, t.inicio_cirurgia, a.data_prevista) AS date) AS dia,
                       (SELECT string_agg(p.descricao, '||' ORDER BY p.principal DESC, p.idprocedimento)
                          FROM cirurgia_procedimento p WHERE p.idcirurgia = a.idcirurgia) AS procs,
                       a.diagnostico,
                       EXISTS (SELECT 1 FROM cirurgia_opme o WHERE o.idcirurgia = a.idcirurgia
                               AND COALESCE(o.utilizado, false) = true AND COALESCE(o.devolvido, false) = false) AS opme
                FROM cirurgia_agendamento a
                LEFT JOIN cirurgia_tempo t ON t.idcirurgia = a.idcirurgia
                WHERE UPPER(TRIM(a.unidade)) = UPPER(:un) AND a.status = 'ENCERRADA'
                  AND CAST(COALESCE(t.fim_cirurgia, t.inicio_cirurgia, a.data_prevista) AS date) >= :desde
                  AND NOT EXISTS (SELECT 1 FROM ccih_isc_vigilancia v WHERE v.idcirurgia = a.idcirurgia)""")
                .setParameter("un", un).setParameter("desde", desde).getResultList();
        LocalDateTime agora = LocalDateTime.now();
        int n = 0;
        for (Object[] l : novas) {
            String procs = str(l[6]);
            String categoria = CcihIscRules.OUTRA;
            String principal = procs == null ? str(l[7]) : procs.split("\\|\\|")[0];
            if (procs != null) {
                for (String proc : procs.split("\\|\\|")) {
                    String c = CcihIscRules.categoria(proc);
                    if (!CcihIscRules.OUTRA.equals(c)) {
                        categoria = c;
                        principal = proc;
                        break;
                    }
                }
            }
            boolean implante = Boolean.TRUE.equals(l[8]) || CcihIscRules.implantePorCategoria(categoria);
            // A mesma cirurgia ja entrou pelo faturamento (lancamento no BAM): o centro cirurgico assume a linha,
            // com a data e o implante reais, sem duplicar o procedimento no denominador.
            if (!CcihIscRules.OUTRA.equals(categoria) && inteiro(l[2]) != null) {
                int assumidas = em.createNativeQuery("""
                        UPDATE ccih_isc_vigilancia SET idcirurgia = :id, numero = :num, data_cirurgia = :dia, procedimento = :proc,
                               implante = :imp, prazo_dias = :prazo, origem = 'CENTRO_CIRURGICO'
                        WHERE id = (SELECT id FROM ccih_isc_vigilancia WHERE unidade = :un AND idbam = :bam AND categoria = :cat
                                    AND idcirurgia IS NULL ORDER BY id LIMIT 1)""")
                        .setParameter("id", inteiro(l[0])).setParameter("num", str(l[1])).setParameter("dia", data(l[5]))
                        .setParameter("proc", limitar(principal, 200)).setParameter("imp", implante)
                        .setParameter("prazo", CcihIscRules.prazoDias(categoria, implante)).setParameter("un", un)
                        .setParameter("bam", inteiro(l[2])).setParameter("cat", categoria).executeUpdate();
                if (assumidas > 0) continue;
            }
            n += em.createNativeQuery("""
                    INSERT INTO ccih_isc_vigilancia (unidade, idcirurgia, numero, idbam, idpaciente, nomepaciente, data_cirurgia,
                                                     procedimento, categoria, implante, prazo_dias, situacao, criado_em)
                    VALUES (:un, :id, :num, :bam, :pac, :nome, :dia, :proc, :cat, :imp, :prazo, 'EM_VIGILANCIA', :agora)
                    ON CONFLICT (idcirurgia) DO NOTHING""")
                    .setParameter("un", un).setParameter("id", inteiro(l[0])).setParameter("num", str(l[1]))
                    .setParameter("bam", inteiro(l[2])).setParameter("pac", inteiro(l[3]))
                    .setParameter("nome", limitar(str(l[4]), 80)).setParameter("dia", data(l[5]))
                    .setParameter("proc", limitar(principal, 200)).setParameter("cat", categoria)
                    .setParameter("imp", implante).setParameter("prazo", CcihIscRules.prazoDias(categoria, implante))
                    .setParameter("agora", agora).executeUpdate();
        }
        return n + sincronizarFaturamento(un, desde, agora);
    }

    /** Data do lancamento (afaturar.data e texto): aceita aaaa-MM-dd, dd/MM/aaaa e aaaa/MM/dd. */
    private static final String DATA_AFATURAR = """
            (CASE WHEN a.data ~ '^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]' THEN to_date(substr(a.data, 1, 10), 'YYYY-MM-DD')
                  WHEN a.data ~ '^[0-9][0-9]/[0-9][0-9]/[0-9][0-9][0-9][0-9]' THEN to_date(substr(a.data, 1, 10), 'DD/MM/YYYY')
                  WHEN a.data ~ '^[0-9][0-9][0-9][0-9]/[0-9][0-9]/[0-9][0-9]' THEN to_date(substr(a.data, 1, 10), 'YYYY/MM/DD') END)""";

    /**
     * Cirurgias obrigatorias lancadas no BAM (faturamento) que nao passaram pelo centro cirurgico do GHBAM,
     * como a cesariana do centro obstetrico. Uma por BAM e categoria.
     */
    /** Maior idafaturar ja varrido por unidade: a proxima carga so le os lancamentos novos (chave primaria). */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> AFATURAR_VARRIDO = new java.util.concurrent.ConcurrentHashMap<>();

    private int sincronizarFaturamento(String un, LocalDate desde, LocalDateTime agora) {
        long maxAtual = ((Number) em.createNativeQuery("SELECT COALESCE(MAX(idafaturar), 0) FROM afaturar").getSingleResult()).longValue();
        Long varrido = AFATURAR_VARRIDO.get(un);
        if (varrido == null) {
            // Depois de reiniciar: tudo abaixo do ultimo lancamento ja trazido para a vigilancia foi varrido antes.
            varrido = ((Number) em.createNativeQuery(
                    "SELECT COALESCE(MAX(idafaturar), 0) FROM ccih_isc_vigilancia WHERE unidade = :un AND idafaturar IS NOT NULL")
                    .setParameter("un", un).getSingleResult()).longValue();
        }
        int n = sincronizarFaturamento(un, desde, agora, varrido);
        AFATURAR_VARRIDO.put(un, maxAtual);
        return n;
    }

    private int sincronizarFaturamento(String un, LocalDate desde, LocalDateTime agora, long acimaDe) {
        @SuppressWarnings("unchecked")
        List<Object[]> lancs = em.createNativeQuery("""
                SELECT a.idafaturar, a.bam, a.idpaciente, a.nomepaciente, """ + DATA_AFATURAR + """
                 AS dia, a.descricao
                FROM afaturar a
                WHERE a.idafaturar > :acima AND UPPER(TRIM(a.unidade)) = UPPER(:un) AND a.bam > 0
                  AND (a.descricao ILIKE '%CESAR%' OR a.descricao ILIKE '%ARTROPLASTIA%' OR a.descricao ILIKE '%REVASCULARIZ%'
                       OR a.descricao ILIKE '%DERIVA%' OR a.descricao ILIKE '%MAMA%')
                  AND """ + DATA_AFATURAR + """
                 >= :desde
                  AND NOT EXISTS (SELECT 1 FROM ccih_isc_vigilancia v WHERE v.idafaturar = a.idafaturar)
                ORDER BY a.idafaturar""")
                .setParameter("acima", acimaDe).setParameter("un", un).setParameter("desde", desde).getResultList();
        int n = 0;
        java.util.Set<String> vistos = new java.util.HashSet<>();
        for (Object[] l : lancs) {
            String categoria = CcihIscRules.categoria(str(l[5]));
            Integer bam = inteiro(l[1]);
            if (CcihIscRules.OUTRA.equals(categoria) || bam == null || l[4] == null || !vistos.add(bam + "|" + categoria)) continue;
            long jaTem = ((Number) em.createNativeQuery("""
                    SELECT COUNT(*) FROM ccih_isc_vigilancia WHERE unidade = :un AND idbam = :bam AND categoria = :cat""")
                    .setParameter("un", un).setParameter("bam", bam).setParameter("cat", categoria).getSingleResult()).longValue();
            if (jaTem > 0) continue;
            boolean implante = CcihIscRules.implantePorCategoria(categoria);
            Integer pac = inteiro(l[2]);
            n += em.createNativeQuery("""
                    INSERT INTO ccih_isc_vigilancia (unidade, idafaturar, origem, idbam, idpaciente, nomepaciente, data_cirurgia,
                                                     procedimento, categoria, implante, prazo_dias, situacao, criado_em)
                    VALUES (:un, :idaf, 'FATURAMENTO', :bam, :pac, :nome, :dia, :proc, :cat, :imp, :prazo, 'EM_VIGILANCIA', :agora)
                    ON CONFLICT (idafaturar) DO NOTHING""")
                    .setParameter("un", un).setParameter("idaf", inteiro(l[0])).setParameter("bam", bam)
                    .setParameter("pac", pac != null && pac > 0 ? pac : null).setParameter("nome", limitar(str(l[3]), 80))
                    .setParameter("dia", data(l[4])).setParameter("proc", limitar(str(l[5]), 200)).setParameter("cat", categoria)
                    .setParameter("imp", implante).setParameter("prazo", CcihIscRules.prazoDias(categoria, implante))
                    .setParameter("agora", agora).executeUpdate();
        }
        return n;
    }

    // ------------------------------------------------------------ gatilhos automaticos

    /**
     * Sinais do proprio sistema dentro da janela de vigilancia: voltou a unidade (BAM novo), foi operado de novo,
     * ou recebeu antimicrobiano fora do BAM da cirurgia. Um gatilho fica "revisado" quando ha contato registrado
     * na data dele ou depois.
     */
    @SuppressWarnings("unchecked")
    private Map<Long, List<Map<String, Object>>> gatilhos(String un, List<Vig> vs, Map<Long, List<Map<String, Object>>> contatos) {
        Map<Long, List<Map<String, Object>>> r = new HashMap<>();
        List<Vig> abertas = vs.stream().filter(v -> "EM_VIGILANCIA".equals(v.situacao()) && v.idpaciente() != null).toList();
        if (abertas.isEmpty()) return r;
        List<Integer> pacs = abertas.stream().map(Vig::idpaciente).distinct().toList();
        LocalDate desde = abertas.stream().map(Vig::dataCirurgia).min(LocalDate::compareTo).orElse(LocalDate.now());

        List<Object[]> bams = em.createNativeQuery("""
                SELECT b.paciente_idpaciente, b.idbam, b.data FROM bam b
                WHERE b.paciente_idpaciente IN (:pacs) AND b.data >= :desde AND UPPER(TRIM(b.unidade)) = UPPER(:un)""")
                .setParameter("pacs", pacs).setParameter("desde", desde).setParameter("un", un).getResultList();
        List<Object[]> cirurgias = em.createNativeQuery("""
                SELECT a.idpaciente, a.idcirurgia, CAST(COALESCE(t.fim_cirurgia, t.inicio_cirurgia, a.data_prevista) AS date), a.numero
                FROM cirurgia_agendamento a LEFT JOIN cirurgia_tempo t ON t.idcirurgia = a.idcirurgia
                WHERE a.idpaciente IN (:pacs) AND a.status = 'ENCERRADA'
                  AND CAST(COALESCE(t.fim_cirurgia, t.inicio_cirurgia, a.data_prevista) AS date) >= :desde""")
                .setParameter("pacs", pacs).setParameter("desde", desde).getResultList();
        List<Object[]> atm = em.createQuery("""
                select d.pacienteId, d.dataHora, d.bamId, coalesce(p.nomeGenerico, p.principioAtivo, d.produtoNome)
                from PharmaciaDispensacao d join d.lote l join l.produto p
                where d.pacienteId in :pacs and d.dataHora >= :desde and p.antimicrobiano = true and d.ativo = true""", Object[].class)
                .setParameter("pacs", pacs.stream().map(Integer::longValue).toList())
                .setParameter("desde", desde.atStartOfDay()).getResultList();

        for (Vig v : abertas) {
            List<Map<String, Object>> lista = new ArrayList<>();
            LocalDate fim = v.fim().isBefore(LocalDate.now()) ? v.fim() : LocalDate.now();
            java.util.function.Predicate<LocalDate> naJanela = d -> d != null && d.isAfter(v.dataCirurgia()) && !d.isAfter(fim);
            for (Object[] b : bams) {
                LocalDate d = data(b[2]);
                if (v.idpaciente().equals(inteiro(b[0])) && !java.util.Objects.equals(inteiro(b[1]), v.idbam()) && naJanela.test(d)) {
                    lista.add(gatilho("RETORNO", d, "Novo atendimento na unidade (BAM " + inteiro(b[1]) + ")"));
                }
            }
            for (Object[] c : cirurgias) {
                LocalDate d = data(c[2]);
                if (v.idpaciente().equals(inteiro(c[0])) && !java.util.Objects.equals(inteiro(c[1]), v.idcirurgia()) && naJanela.test(d)) {
                    lista.add(gatilho("REOPERACAO", d, "Nova cirurgia (no " + str(c[3]) + ")"));
                }
            }
            LocalDate ultimoAtm = null;
            String nomeAtm = null;
            for (Object[] a : atm) {
                LocalDate d = a[1] instanceof LocalDateTime t ? t.toLocalDate() : data(a[1]);
                boolean outroBam = a[2] == null || !java.util.Objects.equals(((Number) a[2]).intValue(), v.idbam());
                if (((Number) a[0]).intValue() == v.idpaciente() && outroBam && naJanela.test(d)) {
                    if (ultimoAtm == null || d.isBefore(ultimoAtm)) {
                        ultimoAtm = d;
                        nomeAtm = str(a[3]);
                    }
                }
            }
            if (ultimoAtm != null) lista.add(gatilho("ANTIMICROBIANO", ultimoAtm, "Antimicrobiano dispensado: " + nomeAtm));
            List<LocalDate> datasContato = contatos.getOrDefault(v.id(), List.of()).stream()
                    .filter(c -> !"SEM_CONTATO".equals(c.get("resultado"))).map(c -> (LocalDate) c.get("data")).toList();
            for (Map<String, Object> g : lista) {
                LocalDate d = (LocalDate) g.get("data");
                g.put("revisado", datasContato.stream().anyMatch(c -> !c.isBefore(d)));
            }
            lista.sort((a, b) -> ((LocalDate) a.get("data")).compareTo((LocalDate) b.get("data")));
            if (!lista.isEmpty()) r.put(v.id(), lista);
        }
        return r;
    }

    private static Map<String, Object> gatilho(String tipo, LocalDate dia, String detalhe) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tipo", tipo);
        m.put("data", dia);
        m.put("detalhe", detalhe);
        return m;
    }

    @SuppressWarnings("unchecked")
    private List<Vig> vigilancias(String un, String filtroSql, Map<String, Object> params) {
        var q = em.createNativeQuery("""
                SELECT v.id, v.unidade, v.idcirurgia, v.numero, v.idbam, v.idpaciente, COALESCE(v.nomepaciente, p.nome),
                       v.data_cirurgia, v.procedimento, v.categoria, v.implante, v.prazo_dias, v.situacao, v.caso_id,
                       v.motivo, p.telefone, v.origem
                FROM ccih_isc_vigilancia v
                LEFT JOIN pacientes p ON p.idpaciente = v.idpaciente
                WHERE v.unidade = :un""" + filtroSql + " ORDER BY v.data_cirurgia DESC, v.id DESC")
                .setParameter("un", un);
        params.forEach(q::setParameter);
        List<Vig> r = new ArrayList<>();
        for (Object[] l : (List<Object[]>) q.setMaxResults(2000).getResultList()) {
            r.add(new Vig(((Number) l[0]).longValue(), str(l[1]), inteiro(l[2]), str(l[3]), inteiro(l[4]), inteiro(l[5]),
                    str(l[6]), data(l[7]), str(l[8]), str(l[9]), Boolean.TRUE.equals(l[10]), inteiro(l[11]), str(l[12]),
                    l[13] == null ? null : ((Number) l[13]).longValue(), str(l[14]), str(l[15]), str(l[16])));
        }
        return r;
    }

    private Vig vigilancia(Long id, String un) {
        List<Vig> l = id == null ? List.of() : vigilancias(un, " AND v.id = :id", Map.of("id", id));
        if (l.isEmpty()) throw new IllegalArgumentException("Cirurgia nao encontrada na vigilancia desta unidade.");
        return l.get(0);
    }

    @SuppressWarnings("unchecked")
    private Map<Long, List<Map<String, Object>>> contatos(List<Long> ids) {
        Map<Long, List<Map<String, Object>>> r = new HashMap<>();
        if (ids.isEmpty()) return r;
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT vigilancia_id, id, data, meio, resultado, sinais, observacao, registrado_por, registrado_em
                FROM ccih_isc_contato WHERE vigilancia_id IN (:ids) ORDER BY data, id""")
                .setParameter("ids", ids).getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) l[1]).longValue());
            m.put("data", data(l[2]));
            m.put("meio", str(l[3]));
            m.put("resultado", str(l[4]));
            String sinais = str(l[5]);
            m.put("sinais", sinais == null || sinais.isEmpty() ? List.of() : List.of(sinais.split(",")));
            m.put("observacao", str(l[6]));
            m.put("registradoPor", str(l[7]));
            m.put("registradoEm", l[8] instanceof java.sql.Timestamp t ? t.toLocalDateTime() : l[8]);
            r.computeIfAbsent(((Number) l[0]).longValue(), k -> new ArrayList<>()).add(m);
        }
        return r;
    }

    /** Casos de ISC ja notificados (no internamento ou depois) do paciente, nao descartados. */
    @SuppressWarnings("unchecked")
    private List<Object[]> casosIsc(String un, List<Vig> vs) {
        List<Integer> bams = vs.stream().map(Vig::idbam).filter(b -> b != null).distinct().toList();
        List<Integer> pacs = vs.stream().map(Vig::idpaciente).filter(p -> p != null).distinct().toList();
        if (bams.isEmpty() && pacs.isEmpty()) return List.of();
        return em.createNativeQuery("""
                SELECT id, idbam, idpaciente, sitio, status, data_diagnostico FROM ccih_caso
                WHERE unidade = :un AND sitio LIKE 'ISC%' AND status <> 'DESCARTADO'
                  AND (idbam IN (:bams) OR idpaciente IN (:pacs))""")
                .setParameter("un", un)
                .setParameter("bams", bams.isEmpty() ? List.of(-1) : bams)
                .setParameter("pacs", pacs.isEmpty() ? List.of(-1) : pacs)
                .getResultList();
    }

    private static Map<String, Object> casoDaVigilancia(Vig v, List<Object[]> casos) {
        for (Object[] c : casos) {
            long id = ((Number) c[0]).longValue();
            boolean doVinculo = v.casoId() != null && v.casoId() == id;
            boolean doPaciente = (v.idbam() != null && v.idbam().equals(inteiro(c[1])))
                    || (v.idpaciente() != null && v.idpaciente().equals(inteiro(c[2])));
            LocalDate d = data(c[5]);
            boolean naJanela = d != null && !d.isBefore(v.dataCirurgia()) && !d.isAfter(v.fim());
            if (doVinculo || (doPaciente && naJanela)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", id);
                m.put("sitio", str(c[3]));
                m.put("status", str(c[4]));
                m.put("dataDiagnostico", d);
                m.put("vinculado", doVinculo);
                return m;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ lista de trabalho

    public Map<String, Object> listar(String filtro, boolean soObrigatorias, AuthenticatedUser u) {
        return listar(filtro, null, null, soObrigatorias, u);
    }

    /** Periodo (data da cirurgia) vale so para encerradas/todas; sem ele, os ultimos 180 dias. */
    public Map<String, Object> listar(String filtro, String de, String ate, boolean soObrigatorias, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        LocalDate hoje = LocalDate.now();
        int novas = sincronizarSeVencido(un, hoje);
        String f = filtro == null ? "pendentes" : filtro.trim().toLowerCase();
        String sql = switch (f) {
            case "encerradas" -> " AND v.situacao <> 'EM_VIGILANCIA' AND v.data_cirurgia BETWEEN :desde AND :ate";
            case "todas" -> " AND v.data_cirurgia BETWEEN :desde AND :ate";
            case "contatadas" -> " AND v.data_cirurgia BETWEEN :desde AND :ate"
                    + " AND EXISTS (SELECT 1 FROM ccih_isc_contato c WHERE c.vigilancia_id = v.id)";
            case "isc" -> " AND v.situacao = 'ISC' AND v.data_cirurgia BETWEEN :desde AND :ate";
            default -> " AND v.situacao = 'EM_VIGILANCIA'";
        };
        Map<String, Object> params = new HashMap<>();
        LocalDate periodoDe = null;
        LocalDate periodoAte = null;
        if (sql.contains(":desde")) {
            periodoAte = ate == null || ate.isBlank() ? hoje : dataParam(ate, "Data final");
            periodoDe = de == null || de.isBlank() ? periodoAte.minusDays(180) : dataParam(de, "Data inicial");
            if (periodoDe.isAfter(periodoAte)) throw new IllegalArgumentException("A data inicial e depois da data final.");
            if (periodoDe.plusMonths(12).isBefore(periodoAte)) throw new IllegalArgumentException("Escolha um periodo de ate 12 meses.");
            params.put("desde", periodoDe);
            params.put("ate", periodoAte);
        }
        if (soObrigatorias) sql += " AND v.categoria <> 'OUTRA'";
        List<Vig> vs = vigilancias(un, sql, params);
        Map<Long, List<Map<String, Object>>> cont = contatos(vs.stream().map(Vig::id).toList());
        List<Object[]> casos = casosIsc(un, vs);
        Map<Long, List<Map<String, Object>>> gats = gatilhos(un, vs, cont);

        List<Map<String, Object>> itens = new ArrayList<>();
        int pendentesHoje = 0, prazoEncerrado = 0, suspeitas = 0, emVigilancia = 0, comGatilho = 0;
        for (Vig v : vs) {
            List<Map<String, Object>> cs = cont.getOrDefault(v.id(), List.of());
            List<LocalDate> efetivos = cs.stream().filter(c -> !"SEM_CONTATO".equals(c.get("resultado")))
                    .map(c -> (LocalDate) c.get("data")).toList();
            boolean emVig = "EM_VIGILANCIA".equals(v.situacao());
            Integer marco = emVig ? CcihIscRules.marcoPendente(v.dataCirurgia(), v.prazoDias(), efetivos, hoje) : null;
            boolean encerrouPrazo = emVig && hoje.isAfter(v.fim());
            Map<String, Object> ultimo = cs.isEmpty() ? null : cs.get(cs.size() - 1);
            boolean suspeita = emVig && ultimo != null && "SUSPEITA".equals(ultimo.get("resultado"));
            Map<String, Object> caso = casoDaVigilancia(v, casos);
            List<Map<String, Object>> gv = gats.getOrDefault(v.id(), List.of());
            boolean gatilhoAberto = gv.stream().anyMatch(g -> !Boolean.TRUE.equals(g.get("revisado")));
            if (gatilhoAberto) comGatilho++;
            if (emVig) emVigilancia++;
            if (marco != null) pendentesHoje++;
            if (encerrouPrazo) prazoEncerrado++;
            if (suspeita) suspeitas++;
            if ("pendentes".equals(f) && marco == null && !encerrouPrazo && !suspeita && caso == null && !gatilhoAberto) continue;

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", v.id());
            m.put("idcirurgia", v.idcirurgia());
            m.put("numero", v.numero());
            m.put("idbam", v.idbam());
            m.put("paciente", v.paciente());
            m.put("telefone", v.telefone());
            m.put("dataCirurgia", v.dataCirurgia());
            m.put("procedimento", v.procedimento());
            m.put("categoria", v.categoria());
            m.put("implante", v.implante());
            m.put("prazoDias", v.prazoDias());
            m.put("fimVigilancia", v.fim());
            m.put("diasDesdeCirurgia", ChronoUnit.DAYS.between(v.dataCirurgia(), hoje));
            m.put("situacao", v.situacao());
            m.put("motivo", v.motivo());
            m.put("marcoPendente", marco);
            m.put("proximoMarco", emVig ? CcihIscRules.proximoMarco(v.dataCirurgia(), v.prazoDias(), hoje) : null);
            m.put("prazoEncerrado", encerrouPrazo);
            m.put("suspeita", suspeita);
            m.put("contatosEfetivos", efetivos.size());
            m.put("contatos", cs);
            m.put("caso", caso);
            m.put("origem", v.origem());
            m.put("gatilhos", gv);
            m.put("gatilhoAberto", gatilhoAberto);
            itens.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("itens", itens);
        r.put("de", periodoDe == null ? null : periodoDe.toString());
        r.put("ate", periodoAte == null ? null : periodoAte.toString());
        r.put("novas", novas);
        r.put("emVigilancia", emVigilancia);
        r.put("pendentesHoje", pendentesHoje);
        r.put("prazoEncerrado", prazoEncerrado);
        r.put("suspeitas", suspeitas);
        r.put("comGatilho", comGatilho);
        log(un, "CCIH: consultou vigilancia de ISC pos-alta (" + (filtro == null ? "padrao" : filtro)
                + (de == null ? "" : " " + de + " a " + ate) + ") - por matricula " + u.matricula());
        return r;
    }

    // ------------------------------------------------------------ acoes

    @Transactional
    public Map<String, Object> registrarContato(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Vig v = vigilancia(id, un);
        if (!"EM_VIGILANCIA".equals(v.situacao())) throw new IllegalArgumentException("A vigilancia desta cirurgia ja foi encerrada.");
        LocalDate dia = dataParam(texto(p, "data"), "Data do contato");
        if (dia.isAfter(LocalDate.now())) throw new IllegalArgumentException("Data do contato no futuro.");
        if (dia.isBefore(v.dataCirurgia())) throw new IllegalArgumentException("Contato antes da data da cirurgia.");
        String meio = CcihRules.codigo(CcihIscRules.MEIOS, texto(p, "meio"), "Meio do contato");
        String resultado = CcihRules.codigo(CcihIscRules.RESULTADOS, texto(p, "resultado"), "Resultado do contato");
        Object brutos = p == null ? null : p.get("sinais");
        List<String> sinais = CcihIscRules.sinais(brutos instanceof List<?> l ? l : List.of());
        if (!sinais.isEmpty() && !"SUSPEITA".equals(resultado)) {
            throw new IllegalArgumentException("Com sinais de infeccao marcados, o resultado e \"sinais de infeccao\".");
        }
        if ("SUSPEITA".equals(resultado) && sinais.isEmpty()) {
            throw new IllegalArgumentException("Marque os sinais de infeccao relatados.");
        }
        String obs = limitar(texto(p, "observacao"), 1000);
        em.createNativeQuery("""
                INSERT INTO ccih_isc_contato (vigilancia_id, data, meio, resultado, sinais, observacao, registrado_por,
                                              registrado_por_matricula, registrado_em)
                VALUES (:vig, :dia, :meio, :res, :sinais, :obs, :por, :mat, :agora)""")
                .setParameter("vig", v.id()).setParameter("dia", dia).setParameter("meio", meio)
                .setParameter("res", resultado).setParameter("sinais", String.join(",", sinais))
                .setParameter("obs", obs).setParameter("por", limitar(nome(u), 120)).setParameter("mat", u.matricula())
                .setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH: vigilancia ISC pos-alta, contato " + resultado.toLowerCase() + " (" + meio.toLowerCase() + ") cirurgia "
                + v.numero() + " BAM " + v.idbam() + " - por matricula " + u.matricula());
        return Map.of("id", v.id(), "resultado", resultado);
    }

    /** Confirma a ISC: cria o caso de IRAS (confirmado) ou vincula um ja notificado, e encerra a vigilancia. */
    @Transactional
    public Map<String, Object> registrarIsc(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Vig v = vigilancia(id, un);
        if ("ISC".equals(v.situacao())) throw new IllegalArgumentException("A ISC desta cirurgia ja foi registrada.");
        LocalDateTime agora = LocalDateTime.now();
        Long casoId;
        String existente = texto(p, "casoId");
        if (existente != null) {
            CcihCaso c;
            try {
                c = CcihCaso.findById(Long.valueOf(existente));
            } catch (NumberFormatException e) {
                c = null;
            }
            if (c == null || !c.unidade.equalsIgnoreCase(un) || c.sitio == null || !c.sitio.startsWith("ISC")
                    || CcihRules.CASO_DESCARTADO.equals(c.status)) {
                throw new IllegalArgumentException("Caso de ISC nao encontrado nesta unidade.");
            }
            casoId = c.id;
        } else {
            if (v.idbam() == null) {
                throw new IllegalArgumentException("A cirurgia nao tem BAM vinculado: notifique o caso pela aba Casos de IRAS.");
            }
            String sitio = texto(p, "sitio");
            if (sitio == null || !sitio.startsWith("ISC_")) throw new IllegalArgumentException("Escolha a profundidade da ISC.");
            sitio = CcihRules.codigo(CcihRules.SITIOS, sitio, "Sitio da infeccao");
            LocalDate diag = dataParam(texto(p, "dataDiagnostico"), "Data do diagnostico");
            String erro = CcihIscRules.validarDiagnostico(sitio, v.dataCirurgia(), v.prazoDias(), diag);
            if (erro != null) throw new IllegalArgumentException(erro);
            CcihCaso c = new CcihCaso();
            c.unidade = un;
            c.idbam = v.idbam();
            c.idpaciente = v.idpaciente();
            c.setor = SETOR_POS_ALTA;
            c.sitio = sitio;
            c.criterio = CcihRules.codigo(CcihRules.CRITERIOS, texto(p, "criterio"), "Criterio");
            c.dataDiagnostico = diag;
            c.microrganismo = limitar(texto(p, "microrganismo"), 120);
            String perfil = texto(p, "perfilResistencia");
            c.perfilResistencia = perfil == null ? null : CcihRules.codigo(CcihRules.PERFIS_RESISTENCIA, perfil, "Perfil de resistencia");
            c.material = limitar(texto(p, "material"), 80);
            if ("LABORATORIAL".equals(c.criterio) && c.microrganismo == null) {
                throw new IllegalArgumentException("Criterio laboratorial exige o microrganismo isolado.");
            }
            String desc = texto(p, "descricao");
            c.descricao = limitar("Vigilancia pos-alta: cirurgia " + v.numero() + " em " + v.dataCirurgia() + " ("
                    + v.procedimento() + ")." + (desc == null ? "" : " " + desc), 2000);
            c.status = CcihRules.CASO_CONFIRMADO;
            c.notificadoPor = limitar(nome(u), 120);
            c.notificadoPorMatricula = u.matricula();
            c.notificadoEm = agora;
            c.avaliadoPor = c.notificadoPor;
            c.avaliadoPorMatricula = u.matricula();
            c.avaliadoEm = agora;
            c.persist();
            casoId = c.id;
        }
        em.createNativeQuery("""
                UPDATE ccih_isc_vigilancia SET situacao = 'ISC', caso_id = :caso, encerrada_em = :agora, encerrada_por = :por
                WHERE id = :id""")
                .setParameter("caso", casoId).setParameter("agora", agora).setParameter("por", limitar(nome(u), 120))
                .setParameter("id", v.id()).executeUpdate();
        log(un, "CCIH: ISC pos-alta registrada (caso " + casoId + ") cirurgia " + v.numero() + " BAM " + v.idbam()
                + " - por matricula " + u.matricula());
        return Map.of("id", v.id(), "casoId", casoId);
    }

    @Transactional
    public Map<String, Object> encerrar(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Vig v = vigilancia(id, un);
        String situacao = texto(p, "situacao");
        String motivo = limitar(texto(p, "motivo"), 500);
        if ("EM_VIGILANCIA".equals(situacao)) {
            if ("EM_VIGILANCIA".equals(v.situacao())) throw new IllegalArgumentException("A vigilancia ja esta aberta.");
            if ("ISC".equals(v.situacao())) throw new IllegalArgumentException("Com ISC registrada, corrija pelo caso na aba Casos de IRAS.");
            if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Explique por que reabrir (pelo menos 10 caracteres).");
        } else if ("SEM_ISC".equals(situacao)) {
            if (!"EM_VIGILANCIA".equals(v.situacao())) throw new IllegalArgumentException("A vigilancia ja foi encerrada.");
            if (!LocalDate.now().isAfter(v.fim())) {
                throw new IllegalArgumentException("A vigilancia so fecha sem ISC depois de " + v.prazoDias() + " dias da cirurgia.");
            }
            long efetivos = ((Number) em.createNativeQuery("""
                    SELECT COUNT(*) FROM ccih_isc_contato WHERE vigilancia_id = :id AND resultado <> 'SEM_CONTATO'""")
                    .setParameter("id", v.id()).getSingleResult()).longValue();
            if (efetivos == 0) throw new IllegalArgumentException("Sem nenhum contato com resposta: encerre como perda de seguimento.");
        } else if ("PERDA_SEGUIMENTO".equals(situacao)) {
            if (!"EM_VIGILANCIA".equals(v.situacao())) throw new IllegalArgumentException("A vigilancia ja foi encerrada.");
            if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Explique a perda de seguimento (pelo menos 10 caracteres).");
        } else {
            throw new IllegalArgumentException("Situacao invalida.");
        }
        boolean reabrir = "EM_VIGILANCIA".equals(situacao);
        em.createNativeQuery("""
                UPDATE ccih_isc_vigilancia SET situacao = :sit, motivo = :motivo, encerrada_em = :quando, encerrada_por = :por
                WHERE id = :id""")
                .setParameter("sit", situacao).setParameter("motivo", motivo)
                .setParameter("quando", reabrir ? null : LocalDateTime.now())
                .setParameter("por", reabrir ? null : limitar(nome(u), 120)).setParameter("id", v.id()).executeUpdate();
        log(un, "CCIH: vigilancia ISC pos-alta " + (reabrir ? "reaberta" : "encerrada " + situacao.toLowerCase()) + " cirurgia "
                + v.numero() + " BAM " + v.idbam() + " - por matricula " + u.matricula());
        return Map.of("id", v.id(), "situacao", situacao);
    }

    // ------------------------------------------------------------ indicadores mensais (formulario ISC da ANVISA)

    public Map<String, Object> indicadores(String comp, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym;
        try {
            ym = YearMonth.parse(comp == null ? "" : comp.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Competencia invalida; use aaaa-mm.");
        }
        LocalDate hoje = LocalDate.now();
        if (ym.isAfter(YearMonth.from(hoje))) throw new IllegalArgumentException("Competencia no futuro.");
        LocalDate de = ym.atDay(1);
        LocalDate ate = ym.atEndOfMonth();
        LocalDate janela = hoje.minusDays(JANELA_INICIAL_DIAS);
        sincronizar(un, de.isBefore(janela) ? de : janela);
        List<Vig> vs = vigilancias(un, " AND v.data_cirurgia BETWEEN :de AND :ate", Map.of("de", de, "ate", ate));
        List<Object[]> casos = casosIsc(un, vs);

        Map<String, Map<String, Object>> porCat = new LinkedHashMap<>();
        CcihIscRules.CATEGORIAS.forEach((k, rot) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("categoria", k);
            m.put("rotulo", rot);
            for (String c : List.of("procedimentos", "iscSuperficial", "iscProfunda", "iscOrgao", "emVigilancia", "semIsc", "perdas")) {
                m.put(c, 0L);
            }
            porCat.put(k, m);
        });
        LocalDate ultimoFim = null;
        for (Vig v : vs) {
            Map<String, Object> m = porCat.get(porCat.containsKey(v.categoria()) ? v.categoria() : CcihIscRules.OUTRA);
            m.merge("procedimentos", 1L, (a, b) -> soma(a, b));
            Map<String, Object> caso = casoDaVigilancia(v, casos);
            if (caso != null && CcihRules.CASO_CONFIRMADO.equals(caso.get("status"))) {
                String chave = switch (String.valueOf(caso.get("sitio"))) {
                    case "ISC_SUPERFICIAL" -> "iscSuperficial";
                    case "ISC_PROFUNDA" -> "iscProfunda";
                    default -> "iscOrgao";
                };
                m.merge(chave, 1L, (a, b) -> soma(a, b));
            } else if ("SEM_ISC".equals(v.situacao())) {
                m.merge("semIsc", 1L, (a, b) -> soma(a, b));
            } else if ("PERDA_SEGUIMENTO".equals(v.situacao())) {
                m.merge("perdas", 1L, (a, b) -> soma(a, b));
            } else {
                m.merge("emVigilancia", 1L, (a, b) -> soma(a, b));
            }
            if (ultimoFim == null || v.fim().isAfter(ultimoFim)) ultimoFim = v.fim();
        }
        for (Map<String, Object> m : porCat.values()) {
            long proc = (Long) m.get("procedimentos");
            long isc = (Long) m.get("iscSuperficial") + (Long) m.get("iscProfunda") + (Long) m.get("iscOrgao");
            m.put("isc", isc);
            m.put("taxa", CcihIscRules.taxa(isc, proc));
            m.put("vigilanciaCompleta", CcihIscRules.taxa(isc + (Long) m.get("semIsc"), proc));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", un);
        r.put("competencia", ym.toString());
        r.put("prazo", ym.plusMonths(1).atDay(15));
        r.put("mesFechado", ate.isBefore(hoje));
        r.put("vigilanciaAte", ultimoFim);
        r.put("categorias", new ArrayList<>(porCat.values()));
        r.put("envios", envios(un, ym.toString()));
        log(un, "CCIH: consultou indicadores de ISC " + ym + " - por matricula " + u.matricula());
        return r;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> envios(String un, String comp) {
        return ((List<Object[]>) em.createNativeQuery("""
                SELECT id, enviado_em, enviado_por, observacao FROM ccih_notificacao_envio
                WHERE unidade = :un AND competencia = :comp AND formulario = 'ISC' ORDER BY enviado_em DESC""")
                .setParameter("un", un).setParameter("comp", comp).getResultList()).stream().map(l -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", l[0]);
                    m.put("formulario", "ISC");
                    m.put("enviadoEm", l[1] instanceof java.sql.Timestamp t ? t.toLocalDateTime() : l[1]);
                    m.put("enviadoPor", l[2]);
                    m.put("observacao", l[3]);
                    return m;
                }).collect(Collectors.toList());
    }

    @Transactional
    public Map<String, Object> registrarEnvio(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Map<String, Object> ind = indicadores(texto(p, "competencia"), u);
        if (!Boolean.TRUE.equals(ind.get("mesFechado"))) {
            throw new IllegalArgumentException("O mes ainda nao terminou: a ANVISA recebe o mes fechado.");
        }
        String dados;
        try {
            dados = json.writeValueAsString(ind);
        } catch (Exception e) {
            dados = null;
        }
        em.createNativeQuery("""
                INSERT INTO ccih_notificacao_envio (unidade, competencia, formulario, enviado_em, enviado_por, observacao, dados)
                VALUES (:un, :comp, 'ISC', :agora, :por, :obs, :dados)""")
                .setParameter("un", un).setParameter("comp", ind.get("competencia")).setParameter("agora", LocalDateTime.now())
                .setParameter("por", limitar(nome(u), 120)).setParameter("obs", limitar(texto(p, "observacao"), 500))
                .setParameter("dados", dados).executeUpdate();
        log(un, "CCIH: envio da notificacao de ISC " + ind.get("competencia") + " registrado - por matricula " + u.matricula());
        return Map.of("competencia", ind.get("competencia"), "formulario", "ISC");
    }
}
