package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import br.com.iv.cdss.service.DispositivoInvasivoService;
import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Triagem eletronica de IRAS nos internados da unidade: febre (sinais vitais), cultura pedida
 * (pedidos de exame) e antimicrobiano novo (prescricao e dispensacao da farmacia) nas ultimas 72 h,
 * a partir do D3 da internacao, com dispositivo invasivo ha mais de 2 dias. Sugere; a CCIH decide.
 */
@ApplicationScoped
public class CcihTriagemService {

    private static final int LIMITE_INTERNADOS = 500;
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    /** Radicais dos antimicrobianos prioritarios da ANVISA (mesma lista do DDD) para filtrar a prescricao. */
    private static final String RADICAIS_ATB = "SULBACTAM|ANFOTERICIN|FUNGIN|CEFEPIM|CEFOTAXIM|CEFTAZIDIM|CEFTRIAX|FLOXAC|"
            + "DAPTOMICIN|PENEM|FLUCONAZOL|VORICONAZOL|LINEZOLID|PIPERACILIN|COLISTI|POLIMIXIN|TEICOPLANIN|TIGECICLIN|VANCOMICIN";

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    DispositivoInvasivoService dispositivoService;

    private record Evento(LocalDateTime quando, String tipo, String detalhe) {
    }

    private static String texto(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    private static int inteiro(Object o) {
        return ((Number) o).intValue();
    }

    private static LocalDate data(Object o) {
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime().toLocalDate();
        if (o instanceof LocalDateTime t) return t.toLocalDate();
        return null;
    }

    /** Data e hora gravadas como texto (dd/MM/aaaa, aaaa-MM-dd ou aaaa/MM/dd; HH:mm). */
    static LocalDateTime dataHora(String dt, String hr) {
        if (dt == null || dt.isBlank()) return null;
        String d = dt.trim();
        LocalDate dia;
        try {
            if (d.matches("^\\d{2}/\\d{2}/\\d{4}.*")) dia = LocalDate.parse(d.substring(0, 10), BR);
            else if (d.matches("^\\d{4}-\\d{2}-\\d{2}.*")) dia = LocalDate.parse(d.substring(0, 10));
            else if (d.matches("^\\d{4}/\\d{2}/\\d{2}.*")) dia = LocalDate.parse(d.substring(0, 10).replace('/', '-'));
            else return null;
        } catch (RuntimeException e) {
            return null;
        }
        LocalTime hora = LocalTime.MIDNIGHT;
        if (hr != null && hr.trim().matches("^\\d{1,2}:\\d{2}.*")) {
            String h = hr.trim();
            int p = h.indexOf(':');
            try {
                hora = LocalTime.of(Integer.parseInt(h.substring(0, p)), Integer.parseInt(h.substring(p + 1, p + 3)));
            } catch (RuntimeException e) {
                hora = LocalTime.MIDNIGHT;
            }
        }
        return LocalDateTime.of(dia, hora);
    }

    private static Double numero(Object o) {
        String s = texto(o).replace(',', '.');
        if (s.isEmpty()) return null;
        try {
            return Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Nome do antimicrobiano prioritario (sem a via) pelo texto, ou null. */
    private static String atb(String texto) {
        String c = CcihDddRules.codigo(texto, "P");
        return c == null ? null : c.substring(0, c.length() - 2);
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(evento.length() > 250 ? evento.substring(0, 250) : evento);
        logService.salvarLogAsync(log);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(Integer horas, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        int janela = horas == null ? CcihTriagemRules.JANELA_HORAS : horas;
        if (janela < 24 || janela > 720) throw new IllegalArgumentException("Janela entre 24 horas e 30 dias.");
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime inicioJanela = agora.minusHours(janela);

        List<Object[]> internados = em.createNativeQuery("""
                SELECT DISTINCT ON (n.nbam) n.nbam, p.nome, p.prontuario, s.setor, l.local, b.data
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
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("geradoEm", agora);
        r.put("janelaHoras", janela);
        r.put("febre", CcihTriagemRules.FEBRE);
        if (bams.isEmpty()) {
            r.put("totais", Map.of("internados", 0, "alta", 0, "media", 0, "comCaso", 0, "revisados", 0));
            r.put("pacientes", List.of());
            return r;
        }

        // Febre: ultimas afericoes de cada BAM
        Map<Integer, List<Evento>> febres = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT x.bam, x.data, x.hora, x.tax FROM (
                    SELECT c.bam, c.data, c.hora, c.tax,
                           row_number() OVER (PARTITION BY c.bam ORDER BY c.idprescricaocontinuacao DESC) AS rn
                    FROM prescricaocont c WHERE c.bam IN (:bams)) x
                WHERE x.rn <= :linhas""").setParameter("bams", bams).setParameter("linhas", Math.max(60, janela)).getResultList()) {
            Double tax = numero(l[3]);
            LocalDateTime q = dataHora(texto(l[1]), texto(l[2]));
            if (tax == null || q == null || tax < CcihTriagemRules.FEBRE || tax > 42.5 || q.isBefore(inicioJanela)
                    || q.isAfter(agora.plusHours(1))) continue;
            febres.computeIfAbsent(inteiro(l[0]), k -> new ArrayList<>())
                    .add(new Evento(q, "FEBRE", "Temperatura " + String.format(Locale.ROOT, "%.1f", tax).replace('.', ',') + " °C"));
        }

        // Culturas pedidas
        Map<Integer, List<Evento>> culturas = new HashMap<>();
        Map<Integer, Set<String>> materiais = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT p.bam, p.pedido, p.dt, p.hr FROM pedidomedico2 p
                WHERE p.bam IN (:bams) AND p.pedido ILIKE '%CULTURA%'""").setParameter("bams", bams).getResultList()) {
            LocalDateTime q = dataHora(texto(l[2]), texto(l[3]));
            String tipo = CcihTriagemRules.tipoCultura(texto(l[1]));
            if (q == null || tipo == null || q.isBefore(inicioJanela)) continue;
            int bam = inteiro(l[0]);
            Evento ev = new Evento(q, "CULTURA", "Pedido: " + texto(l[1]));
            List<Evento> doBam = culturas.computeIfAbsent(bam, k -> new ArrayList<>());
            if (!doBam.contains(ev)) doBam.add(ev); // o mesmo pedido pode estar gravado mais de uma vez
            materiais.computeIfAbsent(bam, k -> new HashSet<>()).add(tipo);
        }

        // Antimicrobiano: primeira vez de cada um no BAM (prescricao e dispensacao da farmacia)
        Map<Integer, Map<String, LocalDateTime>> inicioAtb = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT p.bam, p.data, p.hora, p.prescricao FROM prescricao p
                WHERE p.bam IN (:bams) AND coalesce(p.inativo, false) = false AND p.prescricao ~* :radicais""")
                .setParameter("bams", bams).setParameter("radicais", RADICAIS_ATB).getResultList()) {
            String nome = atb(texto(l[3]));
            LocalDateTime q = dataHora(texto(l[1]), texto(l[2]));
            if (nome != null && q != null) {
                inicioAtb.computeIfAbsent(inteiro(l[0]), k -> new HashMap<>()).merge(nome, q, (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        for (Object[] l : em.createQuery("""
                select d.bamId, d.dataHora, coalesce(p.nomeGenerico, p.principioAtivo, d.produtoNome)
                from PharmaciaDispensacao d join d.lote l join l.produto p
                where d.bamId in :bams and p.antimicrobiano = true and d.ativo = true""", Object[].class)
                .setParameter("bams", bams).getResultList()) {
            String nome = atb(texto(l[2]));
            if (nome != null && l[1] instanceof LocalDateTime q) {
                inicioAtb.computeIfAbsent(inteiro(l[0]), k -> new HashMap<>()).merge(nome, q, (a, b) -> a.isBefore(b) ? a : b);
            }
        }

        Map<Integer, List<Map<String, Object>>> disp = dispositivoService.ativosPorBam(bams);
        Set<Integer> comCaso = new HashSet<>();
        for (CcihCaso c : CcihCaso.<CcihCaso>list("unidade = ?1 and idbam in ?2 and status <> ?3", un, bams, CcihRules.CASO_DESCARTADO)) {
            comCaso.add(c.idbam);
        }
        Map<Integer, Object[]> revisoes = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT DISTINCT ON (idbam) idbam, decisao, motivo, revisado_por, revisado_em FROM ccih_triagem_revisao
                WHERE unidade = :un AND idbam IN (:bams) ORDER BY idbam, revisado_em DESC""")
                .setParameter("un", un).setParameter("bams", bams).getResultList()) {
            revisoes.put(inteiro(l[0]), l);
        }

        List<Map<String, Object>> pacientes = new ArrayList<>();
        int alta = 0;
        int media = 0;
        int nComCaso = 0;
        int revisados = 0;
        int comFebre = 0;
        int comCultura = 0;
        int comAtbNovo = 0;
        int comDispositivo = 0;
        for (Object[] p : internados) {
            int bam = inteiro(p[0]);
            LocalDate admissao = data(p[5]);

            List<Evento> eventos = new ArrayList<>();
            for (Evento e : febres.getOrDefault(bam, List.of())) {
                if (CcihTriagemRules.aPartirDoD3(admissao, e.quando().toLocalDate())) eventos.add(e);
            }
            boolean febre = !eventos.isEmpty();
            boolean temCultura = false;
            for (Evento e : culturas.getOrDefault(bam, List.of())) {
                if (CcihTriagemRules.aPartirDoD3(admissao, e.quando().toLocalDate())) {
                    eventos.add(e);
                    temCultura = true;
                }
            }
            boolean atbNovo = false;
            for (Map.Entry<String, LocalDateTime> e : inicioAtb.getOrDefault(bam, Map.of()).entrySet()) {
                if (!e.getValue().isBefore(inicioJanela) && CcihTriagemRules.aPartirDoD3(admissao, e.getValue().toLocalDate())) {
                    atbNovo = true;
                    eventos.add(new Evento(e.getValue(), "ANTIMICROBIANO",
                            "Início de " + e.getKey().replace('_', ' ').toLowerCase(Locale.ROOT)));
                }
            }
            Set<String> tipos = new TreeSet<>();
            List<Map<String, Object>> dispositivos = new ArrayList<>();
            for (Map<String, Object> d : disp.getOrDefault(bam, List.of())) {
                long dias = ((Number) d.get("dias")).longValue();
                String tipo = String.valueOf(d.get("tipo"));
                if ("AVP".equals(tipo) || dias < CcihTriagemRules.DIAS_DISPOSITIVO) continue;
                tipos.add(tipo);
                dispositivos.add(Map.of("tipo", tipo, "rotulo", String.valueOf(d.get("rotulo")), "dias", dias));
            }
            if (febre) comFebre++;
            if (temCultura) comCultura++;
            if (atbNovo) comAtbNovo++;
            if (!tipos.isEmpty()) comDispositivo++;
            String nivel = CcihTriagemRules.nivel(febre, temCultura, atbNovo, !tipos.isEmpty());
            if (nivel == null) continue;

            eventos.sort(Comparator.comparing(Evento::quando));
            LocalDateTime ultimo = eventos.get(eventos.size() - 1).quando();
            Object[] rev = revisoes.get(bam);
            LocalDateTime revEm = rev == null ? null : rev[4] instanceof java.sql.Timestamp t ? t.toLocalDateTime() : (LocalDateTime) rev[4];
            boolean revisado = revEm != null && !revEm.isBefore(ultimo);
            boolean caso = comCaso.contains(bam);
            if (caso) nComCaso++;
            else if (revisado) revisados++;
            else if (CcihTriagemRules.ALTA.equals(nivel)) alta++;
            else media++;

            String sitio = CcihTriagemRules.sitio(tipos, materiais.getOrDefault(bam, Set.of()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idbam", bam);
            m.put("nome", p[1]);
            m.put("prontuario", p[2]);
            m.put("setor", p[3]);
            m.put("leito", p[4]);
            m.put("admissao", admissao);
            m.put("diaInternacao", admissao == null ? null : ChronoUnit.DAYS.between(admissao, agora.toLocalDate()) + 1);
            m.put("nivel", nivel);
            m.put("febre", febre);
            m.put("cultura", temCultura);
            m.put("antimicrobianoNovo", atbNovo);
            m.put("dispositivos", dispositivos);
            m.put("sitioSugerido", sitio);
            m.put("sitioRotulo", sitio == null ? null : CcihRules.SITIOS.get(sitio));
            List<Map<String, Object>> sinais = new ArrayList<>();
            for (Evento e : eventos) sinais.add(Map.of("tipo", e.tipo(), "quando", e.quando(), "detalhe", e.detalhe()));
            m.put("sinais", sinais);
            m.put("ultimoGatilho", ultimo);
            m.put("casoAberto", caso);
            m.put("situacao", caso ? "CASO_ABERTO" : revisado ? "REVISADO" : "PENDENTE");
            if (rev != null) {
                m.put("revisao", Map.of("decisao", texto(rev[1]), "motivo", texto(rev[2]), "por", texto(rev[3]), "em", revEm));
            }
            pacientes.add(m);
        }
        pacientes.sort(Comparator.<Map<String, Object>, Integer>comparing(m -> "PENDENTE".equals(m.get("situacao")) ? 0 : 1)
                .thenComparing(m -> CcihTriagemRules.ALTA.equals(m.get("nivel")) ? 0 : 1)
                .thenComparing(m -> (LocalDateTime) m.get("ultimoGatilho"), Comparator.reverseOrder()));

        Map<String, Object> totais = new LinkedHashMap<>();
        totais.put("internados", bams.size());
        totais.put("alta", alta);
        totais.put("media", media);
        totais.put("comCaso", nComCaso);
        totais.put("revisados", revisados);
        // Quantos internados tiveram cada sinal (mostra que a varredura esta lendo os dados).
        totais.put("comFebre", comFebre);
        totais.put("comCultura", comCultura);
        totais.put("comAntimicrobianoNovo", comAtbNovo);
        totais.put("comDispositivo", comDispositivo);
        totais.put("registrosFebre", febres.values().stream().mapToInt(List::size).sum());
        r.put("totais", totais);
        r.put("pacientes", pacientes);
        log(un, "CCIH: consultou a triagem eletronica (" + (alta + media) + " sugestoes pendentes em " + bams.size()
                + " internados) - por matricula " + u.matricula());
        return r;
    }

    @Transactional
    public Map<String, Object> descartar(Integer idbam, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Object mot = p == null ? null : p.get("motivo");
        String motivo = mot == null ? "" : String.valueOf(mot).trim();
        if (motivo.length() < 10) throw new IllegalArgumentException("Informe o motivo (minimo 10 caracteres).");
        if (idbam == null) throw new IllegalArgumentException("Informe o BAM.");
        long internado = ((Number) em.createNativeQuery("SELECT count(*) FROM novointernado WHERE nbam = :bam AND unidade = :un")
                .setParameter("bam", idbam).setParameter("un", un).getSingleResult()).longValue();
        if (internado == 0) throw new IllegalArgumentException("BAM nao internado nesta unidade.");
        String nome = u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
        em.createNativeQuery("""
                INSERT INTO ccih_triagem_revisao (unidade, idbam, decisao, motivo, revisado_por, revisado_por_matricula, revisado_em)
                VALUES (:un, :bam, 'SEM_IRAS', :mot, :por, :mat, :agora)""")
                .setParameter("un", un).setParameter("bam", idbam)
                .setParameter("mot", motivo.length() > 500 ? motivo.substring(0, 500) : motivo)
                .setParameter("por", nome.length() > 120 ? nome.substring(0, 120) : nome).setParameter("mat", u.matricula())
                .setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH: triagem eletronica, BAM " + idbam + " avaliado sem IRAS - por matricula " + u.matricula());
        return Map.of("idbam", idbam, "decisao", "SEM_IRAS");
    }
}
