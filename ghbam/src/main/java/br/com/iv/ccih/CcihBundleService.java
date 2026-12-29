package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import br.com.iv.cdss.service.DispositivoInvasivoService;
import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;

/**
 * Bundles de prevencao de IRAS: auditoria diaria da manutencao (CVC, SVD, PAV) e da insercao (CVC, SVD)
 * sobre os dispositivos invasivos registrados pela enfermagem. Adesao "tudo ou nada" e por item.
 */
@ApplicationScoped
public class CcihBundleService {

    private static final int LIMITE_INTERNADOS = 500;

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    DispositivoInvasivoService dispositivoService;

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String limitar(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static long num(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    private static LocalDate data(Object o) {
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        return o == null ? null : LocalDate.parse(String.valueOf(o).substring(0, 10));
    }

    private static LocalDateTime dataHora(Object o) {
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (o instanceof LocalDateTime t) return t;
        return o == null ? null : LocalDateTime.parse(String.valueOf(o).replace(' ', 'T'));
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(evento.length() > 250 ? evento.substring(0, 250) : evento);
        logService.salvarLogAsync(log);
    }

    private static YearMonth competencia(String comp) {
        try {
            YearMonth ym = YearMonth.parse(comp == null ? "" : comp.trim());
            if (ym.isAfter(YearMonth.now())) throw new IllegalArgumentException("Competencia no futuro.");
            return ym;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Competencia invalida; use aaaa-mm.");
        }
    }

    /** Catalogo dos bundles para o formulario. */
    private static List<Map<String, Object>> catalogo() {
        List<Map<String, Object>> r = new ArrayList<>();
        for (CcihBundleRules.Bundle b : CcihBundleRules.BUNDLES.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", b.codigo());
            m.put("rotulo", b.rotulo());
            m.put("curto", b.curto());
            m.put("insercao", b.insercao());
            m.put("dispositivos", b.dispositivos());
            List<Map<String, Object>> itens = new ArrayList<>();
            for (CcihBundleRules.Item i : b.itens()) {
                itens.add(Map.of("codigo", i.codigo(), "rotulo", i.rotulo(), "permiteNa", i.permiteNa()));
            }
            m.put("itens", itens);
            r.add(m);
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(String comp, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(comp);
        LocalDate de = ym.atDay(1);
        LocalDate ate = ym.atEndOfMonth();
        LocalDate hoje = LocalDate.now();
        LocalDateTime agora = LocalDateTime.now();

        // Internados com dispositivo que tem bundle, e o que ja foi auditado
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
        Map<Integer, Object[]> porBam = new HashMap<>();
        for (Object[] l : internados) {
            int bam = ((Number) l[0]).intValue();
            bams.add(bam);
            porBam.put(bam, l);
        }
        Map<Integer, List<Map<String, Object>>> disp = dispositivoService.ativosPorBam(bams);
        List<Long> ids = new ArrayList<>();
        disp.values().forEach(lista -> lista.stream().filter(d -> !CcihBundleRules.doDispositivo(String.valueOf(d.get("tipo"))).isEmpty())
                .forEach(d -> ids.add(num(d.get("id")))));
        Map<String, Boolean> feitas = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                    SELECT dispositivo_id, bundle, conforme FROM ccih_bundle_auditoria
                    WHERE ativo = true AND dispositivo_id IN (:ids) AND (data = :hoje OR bundle LIKE '%INSERCAO')""")
                    .setParameter("ids", ids).setParameter("hoje", hoje).getResultList()) {
                feitas.put(num(l[0]) + "|" + l[1], (Boolean) l[2]);
            }
        }
        List<Map<String, Object>> hojeLista = new ArrayList<>();
        int pendentes = 0;
        for (Integer bam : bams) {
            for (Map<String, Object> d : disp.getOrDefault(bam, List.of())) {
                String tipo = String.valueOf(d.get("tipo"));
                List<CcihBundleRules.Bundle> bs = CcihBundleRules.doDispositivo(tipo);
                if (bs.isEmpty()) continue;
                long id = num(d.get("id"));
                LocalDateTime inserido = dataHora(d.get("inseridoEm"));
                List<Map<String, Object>> bundles = new ArrayList<>();
                for (CcihBundleRules.Bundle b : bs) {
                    Boolean conf = feitas.get(id + "|" + b.codigo());
                    boolean insercaoRecente = inserido != null
                            && inserido.isAfter(agora.minusHours(CcihBundleRules.HORAS_INSERCAO_PENDENTE));
                    if (b.insercao() && conf == null && !insercaoRecente) continue;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("codigo", b.codigo());
                    m.put("curto", b.curto());
                    m.put("insercao", b.insercao());
                    m.put("auditado", conf != null);
                    m.put("conforme", conf);
                    bundles.add(m);
                    if (conf == null) pendentes++;
                }
                if (bundles.isEmpty()) continue;
                Object[] p = porBam.get(bam);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dispositivoId", id);
                m.put("idbam", bam);
                m.put("nome", p[1]);
                m.put("prontuario", p[2]);
                m.put("setor", p[3]);
                m.put("leito", p[4]);
                m.put("tipo", tipo);
                m.put("rotulo", d.get("rotulo"));
                m.put("sitio", d.get("sitio"));
                m.put("inseridoEm", d.get("inseridoEm"));
                m.put("dias", d.get("dias"));
                m.put("bundles", bundles);
                hojeLista.add(m);
            }
        }

        // Auditorias do mes
        List<Object[]> auds = em.createNativeQuery("""
                SELECT a.id, a.bundle, a.data, a.conforme, a.setor, a.idbam, p.nome, a.auditor, a.observacao, d.tipo
                FROM ccih_bundle_auditoria a
                JOIN dispositivo_invasivo d ON d.id = a.dispositivo_id
                LEFT JOIN pacientes p ON p.idpaciente = a.idpaciente
                WHERE a.unidade = :un AND a.ativo = true AND a.data BETWEEN :de AND :ate
                ORDER BY a.data DESC, a.id DESC""")
                .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList();
        List<Object[]> resps = em.createNativeQuery("""
                SELECT r.auditoria_id, a.bundle, r.item, r.resposta
                FROM ccih_bundle_resposta r JOIN ccih_bundle_auditoria a ON a.id = r.auditoria_id
                WHERE a.unidade = :un AND a.ativo = true AND a.data BETWEEN :de AND :ate""")
                .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList();
        Map<Long, List<String>> falhas = new HashMap<>();
        Map<String, long[]> porItem = new HashMap<>();
        for (Object[] r : resps) {
            String bundle = String.valueOf(r[1]);
            String item = String.valueOf(r[2]);
            String resp = String.valueOf(r[3]);
            long[] t = porItem.computeIfAbsent(bundle + "|" + item, k -> new long[2]);
            if (CcihBundleRules.SIM.equals(resp)) t[0]++;
            if (CcihBundleRules.NAO.equals(resp)) {
                t[1]++;
                CcihBundleRules.Bundle b = CcihBundleRules.BUNDLES.get(bundle);
                String rot = b == null ? item : b.itens().stream().filter(i -> i.codigo().equals(item))
                        .map(CcihBundleRules.Item::rotulo).findFirst().orElse(item);
                falhas.computeIfAbsent(num(r[0]), k -> new ArrayList<>()).add(rot);
            }
        }

        Map<String, long[]> porBundle = new LinkedHashMap<>();
        CcihBundleRules.BUNDLES.keySet().forEach(k -> porBundle.put(k, new long[2]));
        Map<String, long[]> porSetor = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<Map<String, Object>> auditorias = new ArrayList<>();
        for (Object[] l : auds) {
            String bundle = String.valueOf(l[1]);
            boolean conf = Boolean.TRUE.equals(l[3]);
            long[] t = porBundle.computeIfAbsent(bundle, k -> new long[2]);
            t[0]++;
            if (conf) t[1]++;
            long[] s = porSetor.computeIfAbsent(l[4] == null ? "Sem setor" : String.valueOf(l[4]), k -> new long[2]);
            s[0]++;
            if (conf) s[1]++;
            CcihBundleRules.Bundle b = CcihBundleRules.BUNDLES.get(bundle);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", num(l[0]));
            m.put("bundle", bundle);
            m.put("bundleRotulo", b == null ? bundle : b.curto());
            m.put("data", data(l[2]));
            m.put("conforme", conf);
            m.put("setor", l[4]);
            m.put("idbam", l[5]);
            m.put("nome", l[6]);
            m.put("auditor", l[7]);
            m.put("observacao", l[8]);
            m.put("tipo", l[9]);
            m.put("falhas", falhas.getOrDefault(num(l[0]), List.of()));
            auditorias.add(m);
        }

        // Dispositivos-dia do mes por bundle de manutencao (cobertura da auditoria diaria)
        Map<String, Long> diasPorTipo = new HashMap<>();
        boolean semDispositivosDia = false;
        try {
            Map<String, Object> ind = dispositivoService.indicadores(de.toString(), (ate.isAfter(hoje) ? hoje : ate).toString(), u);
            for (Map<String, Object> l : (List<Map<String, Object>>) ind.get("tipos")) {
                diasPorTipo.put(String.valueOf(l.get("tipo")), num(l.get("dispositivosDia")));
            }
        } catch (RuntimeException e) {
            semDispositivosDia = true;
        }

        List<Map<String, Object>> bundlesLinhas = new ArrayList<>();
        long total = 0;
        long conformes = 0;
        String piorItem = null;
        Double piorPct = null;
        for (CcihBundleRules.Bundle b : CcihBundleRules.BUNDLES.values()) {
            long[] t = porBundle.get(b.codigo());
            total += t[0];
            conformes += t[1];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", b.codigo());
            m.put("rotulo", b.rotulo());
            m.put("curto", b.curto());
            m.put("insercao", b.insercao());
            m.put("auditorias", t[0]);
            m.put("conformes", t[1]);
            m.put("adesao", CcihBundleRules.percentual(t[1], t[0]));
            if (!b.insercao() && !semDispositivosDia) {
                long dias = b.dispositivos().stream().mapToLong(tp -> diasPorTipo.getOrDefault(tp, 0L)).sum();
                m.put("dispositivosDia", dias);
                m.put("cobertura", CcihBundleRules.percentual(t[0], dias));
            }
            List<Map<String, Object>> itens = new ArrayList<>();
            for (CcihBundleRules.Item i : b.itens()) {
                long[] x = porItem.getOrDefault(b.codigo() + "|" + i.codigo(), new long[2]);
                Double pct = CcihBundleRules.percentual(x[0], x[0] + x[1]);
                Map<String, Object> it = new LinkedHashMap<>();
                it.put("codigo", i.codigo());
                it.put("rotulo", i.rotulo());
                it.put("sim", x[0]);
                it.put("nao", x[1]);
                it.put("conformidade", pct);
                itens.add(it);
                if (pct != null && x[1] > 0 && (piorPct == null || pct < piorPct)) {
                    piorPct = pct;
                    piorItem = b.curto() + ": " + i.rotulo();
                }
            }
            m.put("itens", itens);
            bundlesLinhas.add(m);
        }
        List<Map<String, Object>> setores = new ArrayList<>();
        porSetor.forEach((s, t) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("setor", s);
            m.put("auditorias", t[0]);
            m.put("conformes", t[1]);
            m.put("adesao", CcihBundleRules.percentual(t[1], t[0]));
            setores.add(m);
        });

        Map<String, Object> totais = new LinkedHashMap<>();
        totais.put("auditorias", total);
        totais.put("conformes", conformes);
        totais.put("adesao", CcihBundleRules.percentual(conformes, total));
        totais.put("pendentesHoje", pendentes);
        totais.put("dispositivosHoje", hojeLista.size());
        totais.put("piorItem", piorItem);
        totais.put("piorItemConformidade", piorPct);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("competencia", ym.toString());
        r.put("hoje", hoje);
        r.put("catalogo", catalogo());
        r.put("totais", totais);
        r.put("bundles", bundlesLinhas);
        r.put("setores", setores);
        r.put("pendentes", hojeLista);
        r.put("auditorias", auditorias);
        log(un, "CCIH: consultou bundles " + ym + " (" + auditorias.size() + " auditorias) - por matricula " + u.matricula());
        return r;
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> registrar(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        long dispositivoId;
        try {
            dispositivoId = Long.parseLong(String.valueOf(texto(p, "dispositivoId")));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Informe o dispositivo.");
        }
        CcihBundleRules.Bundle b = CcihBundleRules.BUNDLES.get(texto(p, "bundle"));
        if (b == null) throw new IllegalArgumentException("Bundle invalido.");
        LocalDate dia;
        try {
            dia = texto(p, "data") == null ? LocalDate.now() : LocalDate.parse(texto(p, "data"));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data invalida; use aaaa-mm-dd.");
        }
        LocalDate hoje = LocalDate.now();
        if (dia.isAfter(hoje)) throw new IllegalArgumentException("Data no futuro.");
        if (dia.isBefore(hoje.minusDays(CcihBundleRules.DIAS_RETROATIVOS))) {
            throw new IllegalArgumentException("Auditoria com mais de " + CcihBundleRules.DIAS_RETROATIVOS + " dias: registre no dia certo.");
        }
        Object resp = p.get("respostas");
        if (!(resp instanceof Map<?, ?> mapa)) throw new IllegalArgumentException("Responda os itens do bundle.");
        Map<String, String> respostas = new LinkedHashMap<>();
        mapa.forEach((k, v) -> respostas.put(String.valueOf(k), v == null ? null : String.valueOf(v)));
        boolean conforme = CcihBundleRules.conforme(b, respostas);

        List<Object[]> dl = em.createNativeQuery("""
                SELECT d.idbam, d.idpaciente, d.tipo, d.inserido_em, d.retirado_em FROM dispositivo_invasivo d
                WHERE d.id = :id AND d.unidade = :un""")
                .setParameter("id", dispositivoId).setParameter("un", un).getResultList();
        if (dl.isEmpty()) throw new IllegalArgumentException("Dispositivo nao encontrado nesta unidade.");
        Object[] d = dl.get(0);
        String tipo = String.valueOf(d[2]);
        if (!b.dispositivos().contains(tipo)) throw new IllegalArgumentException("Este bundle nao se aplica ao dispositivo " + tipo + ".");
        LocalDate inserido = dataHora(d[3]).toLocalDate();
        LocalDateTime retirado = dataHora(d[4]);
        if (dia.isBefore(inserido)) throw new IllegalArgumentException("Data anterior a insercao do dispositivo.");
        if (retirado != null && dia.isAfter(retirado.toLocalDate())) throw new IllegalArgumentException("O dispositivo ja tinha sido retirado nesta data.");
        if (b.insercao() && dia.isAfter(inserido.plusDays(CcihBundleRules.DIAS_RETROATIVOS))) {
            throw new IllegalArgumentException("Auditoria de insercao so ate " + CcihBundleRules.DIAS_RETROATIVOS + " dias depois da insercao.");
        }
        Query q;
        if (b.insercao()) {
            q = em.createNativeQuery("SELECT count(*) FROM ccih_bundle_auditoria WHERE ativo = true AND dispositivo_id = :id AND bundle = :b");
        } else {
            q = em.createNativeQuery("SELECT count(*) FROM ccih_bundle_auditoria WHERE ativo = true AND dispositivo_id = :id AND bundle = :b AND data = :dia")
                    .setParameter("dia", dia);
        }
        long repetida = num(q.setParameter("id", dispositivoId).setParameter("b", b.codigo()).getSingleResult());
        if (repetida > 0) {
            throw new IllegalArgumentException(b.insercao() ? "A insercao deste dispositivo ja foi auditada; exclua a anterior para corrigir."
                    : "Este bundle ja foi auditado neste dia; exclua o anterior para corrigir.");
        }
        int idbam = ((Number) d[0]).intValue();
        List<Object> setorL = em.createNativeQuery("""
                SELECT s.setor FROM novointernado n LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam = :bam AND n.unidade = :un ORDER BY coalesce(n.alta, false)""")
                .setParameter("bam", idbam).setParameter("un", un).setMaxResults(1).getResultList();
        String setor = setorL.isEmpty() || setorL.get(0) == null ? null : String.valueOf(setorL.get(0));

        long id = num(em.createNativeQuery("SELECT nextval(pg_get_serial_sequence('ccih_bundle_auditoria', 'id'))").getSingleResult());
        em.createNativeQuery("""
                INSERT INTO ccih_bundle_auditoria (id, unidade, dispositivo_id, idbam, idpaciente, setor, bundle, data, conforme,
                                                   observacao, auditor, auditor_matricula, registrado_em)
                VALUES (:id, :un, :disp, :bam, :pac, :setor, :bundle, :data, :conf, :obs, :por, :mat, :agora)""")
                .setParameter("id", id).setParameter("un", un).setParameter("disp", dispositivoId).setParameter("bam", idbam)
                .setParameter("pac", d[1] == null ? null : ((Number) d[1]).intValue()).setParameter("setor", limitar(setor, 60))
                .setParameter("bundle", b.codigo()).setParameter("data", dia).setParameter("conf", conforme)
                .setParameter("obs", limitar(texto(p, "observacao"), 1000)).setParameter("por", limitar(nome(u), 120))
                .setParameter("mat", u.matricula()).setParameter("agora", LocalDateTime.now()).executeUpdate();
        for (CcihBundleRules.Item i : b.itens()) {
            em.createNativeQuery("INSERT INTO ccih_bundle_resposta (auditoria_id, item, resposta) VALUES (:a, :i, :r)")
                    .setParameter("a", id).setParameter("i", i.codigo()).setParameter("r", respostas.get(i.codigo())).executeUpdate();
        }
        log(un, "CCIH: bundle " + b.codigo() + " auditado no BAM " + idbam + " (dispositivo " + dispositivoId + ", " + dia + "): "
                + (conforme ? "conforme" : "nao conforme") + " - por matricula " + u.matricula());
        return Map.of("id", id, "conforme", conforme);
    }

    @Transactional
    public Map<String, Object> excluir(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String motivo = texto(p, "motivo");
        if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Informe o motivo (minimo 10 caracteres).");
        int n = em.createNativeQuery("""
                UPDATE ccih_bundle_auditoria SET ativo = false, excluido_por = :mat, excluido_em = :agora, motivo_exclusao = :mot
                WHERE id = :id AND unidade = :un AND ativo = true""")
                .setParameter("mat", u.matricula()).setParameter("agora", LocalDateTime.now())
                .setParameter("mot", limitar(motivo, 500)).setParameter("id", id).setParameter("un", un).executeUpdate();
        if (n == 0) throw new IllegalArgumentException("Auditoria nao encontrada nesta unidade.");
        log(un, "CCIH: auditoria de bundle " + id + " excluida - por matricula " + u.matricula());
        return Map.of("id", id, "excluida", true);
    }
}
