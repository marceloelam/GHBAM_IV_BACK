package br.com.iv.cdss.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import br.com.iv.cdss.entity.CdssAlertaOverride;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Acionamento do Time de Resposta Rapida pelo NEWS2 dos internados da unidade da sessao.
 *
 * Cada afericao de sinais vitais com NEWS2 medio (5-6 ou 3 em um so sinal) ou alto (7+) vira
 * um alerta que so sai com a ciencia de medico/enfermeiro e a conduta tomada. Nova afericao
 * ainda alta gera alerta novo; depois da ciencia, se ninguem reafere os sinais no prazo
 * (1 h medio, 30 min alto), o paciente volta a aparecer como "reavaliar".
 *
 * Sem tabela nova: a deteccao e na leitura (DeterioracaoNews2Service) e a ciencia vai para
 * cdss_alerta_override (codigo TRR_NEWS2_{idprescricaocontinuacao}), a mesma trilha auditada
 * do resultado critico. Apoio a decisao: nao substitui a avaliacao clinica.
 */
@ApplicationScoped
public class RespostaRapidaService {
    public static final String MODULO = "RESPOSTA_RAPIDA";
    public static final String PREFIXO_CODIGO = "TRR_NEWS2_";
    static final Set<String> RISCOS_ALERTA = Set.of("MEDIO", "ALTO");
    /** Afericao mais antiga que isso nao aciona (internado sem alta marcada nao vira alarme eterno). */
    static final long JANELA_HORAS = 24;
    static final long PRAZO_REAVALIAR_MEDIO_MIN = 60;
    static final long PRAZO_REAVALIAR_ALTO_MIN = 30;
    static final long CACHE_MS = 30_000;
    // Decisao de 23/11: o aviso e da enfermagem (enfermeiro e tecnico veem); ciencia so do enfermeiro.
    static final List<String> PODE_DAR_CIENCIA = List.of("kenfermagem");
    static final String PREF_ATIVO = "resposta_rapida_ativo";

    @Inject
    EntityManager em;

    @Inject
    DeterioracaoNews2Service news2Service;

    private record Cache(long em, Map<String, Object> dados) { }

    private final Map<String, Cache> cache = new ConcurrentHashMap<>();

    /** Alertas ativos da unidade da sessao (o cliente nunca escolhe a unidade). */
    public Map<String, Object> alertas(String unidade) {
        String u = exigirUnidade(unidade);
        Cache c = cache.get(u);
        if (c != null && System.currentTimeMillis() - c.em() < CACHE_MS) {
            return c.dados();
        }
        Map<String, Object> dados = montar(u, LocalDateTime.now());
        cache.put(u, new Cache(System.currentTimeMillis(), dados));
        return dados;
    }

    @Transactional
    public Map<String, Object> registrarCiencia(Map<String, Object> corpo, AuthenticatedUser usuario) {
        if (usuario == null || usuario.matricula() == null || usuario.matricula().isBlank()) {
            throw new SecurityException("Sessao sem profissional identificado.");
        }
        if (!usuario.hasAnyPermission(PODE_DAR_CIENCIA)) {
            throw new SecurityException("Somente o enfermeiro registra a ciencia do alerta.");
        }
        String unidade = exigirUnidade(usuario.unidade());
        Integer idbam = inteiro(corpo == null ? null : corpo.get("idbam"));
        Integer idAfericao = inteiro(corpo == null ? null : corpo.get("idAfericao"));
        if (idbam == null || idAfericao == null) {
            throw new IllegalArgumentException("Informe o paciente e a afericao.");
        }
        String conduta = corpo.get("conduta") == null ? "" : String.valueOf(corpo.get("conduta")).trim();
        if (conduta.length() < 10) {
            throw new IllegalArgumentException("Descreva a conduta tomada (minimo de 10 caracteres).");
        }
        if (conduta.length() > 2000) {
            conduta = conduta.substring(0, 2000);
        }

        // Uma ciencia por alerta: a trava serializa dois enfermeiros clicando ao mesmo tempo e
        // o segundo recebe quem ja assumiu (nao grava de novo).
        String codigo = PREFIXO_CODIGO + idAfericao;
        em.createNativeQuery("select 1 from (select pg_advisory_xact_lock(hashtext(:c))) t")
                .setParameter("c", codigo).getResultList();
        List<CdssAlertaOverride> existentes = CdssAlertaOverride.list(
                "moduloOrigem = ?1 and alertaCodigo = ?2 and idbam = ?3", MODULO, codigo, idbam);
        if (!existentes.isEmpty()) {
            CdssAlertaOverride e = existentes.get(0);
            String hora = e.getCriadoEm() == null ? "" : " as " + e.getCriadoEm().toLocalTime().withNano(0).toString().substring(0, 5);
            throw new IllegalArgumentException("Ciencia ja registrada por " + e.getUsuarioNome() + hora + ".");
        }

        // Revalida no servidor com dado fresco: so aceita ciencia de alerta ativo da unidade.
        Map<String, Object> alvo = itens(montar(unidade, LocalDateTime.now())).stream()
                .filter(i -> idbam.equals(i.get("idbam")) && idAfericao.equals(i.get("idAfericao")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Este alerta nao esta mais ativo (houve nova afericao ou o paciente saiu da unidade)."));
        if (!"PENDENTE".equals(alvo.get("status"))) {
            return alvo; // idempotente: a primeira ciencia vale
        }

        CdssAlertaOverride registro = new CdssAlertaOverride();
        registro.setIdbam(idbam);
        registro.setIdpaciente(inteiro(alvo.get("idpaciente")));
        registro.setUnidade(unidade);
        registro.setAlertaCodigo(PREFIXO_CODIGO + idAfericao);
        registro.setAlertaSeveridade("ALTO".equals(alvo.get("risco")) ? "CRITICAL" : "HIGH");
        registro.setJustificativa("NEWS2 " + alvo.get("total") + " (" + alvo.get("risco") + ") - " + conduta);
        registro.setModuloOrigem(MODULO);
        registro.setUsuarioNome(usuario.nome());
        registro.setUsuarioMatricula(usuario.matricula());
        registro.persist();
        cache.remove(unidade);

        Map<String, Object> r = new LinkedHashMap<>(alvo);
        r.put("status", "CIENTE");
        r.put("ciencia", ciencia(registro));
        return r;
    }

    /** Aviso ligado ou desligado para o profissional da sessao; sem registro = ligado. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> preferencia(AuthenticatedUser usuario) {
        String matricula = exigirMatricula(usuario);
        List<Object> r = em.createNativeQuery(
                "select valor from usuario_preferencia where matricula = :m and chave = :c")
                .setParameter("m", matricula).setParameter("c", PREF_ATIVO).getResultList();
        return Map.of("ativo", r.isEmpty() || !"false".equals(String.valueOf(r.get(0))));
    }

    @Transactional
    public Map<String, Object> salvarPreferencia(Map<String, Object> corpo, AuthenticatedUser usuario) {
        String matricula = exigirMatricula(usuario);
        Object ativo = corpo == null ? null : corpo.get("ativo");
        if (!(ativo instanceof Boolean b)) {
            throw new IllegalArgumentException("Informe ativo (true ou false).");
        }
        em.createNativeQuery("insert into usuario_preferencia (matricula, chave, valor, atualizado_em) "
                + "values (:m, :c, :v, localtimestamp) on conflict (matricula, chave) "
                + "do update set valor = excluded.valor, atualizado_em = localtimestamp")
                .setParameter("m", matricula).setParameter("c", PREF_ATIVO).setParameter("v", b.toString())
                .executeUpdate();
        return Map.of("ativo", b);
    }

    /** Ciencias de NEWS2 de um dia na unidade da sessao, para a impressao do plantao. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> cienciasDoDia(String data, AuthenticatedUser usuario) {
        exigirMatricula(usuario);
        String unidade = exigirUnidade(usuario.unidade());
        java.time.LocalDate dia;
        try {
            dia = java.time.LocalDate.parse(data == null ? "" : data.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Data invalida; use aaaa-mm-dd.");
        }
        List<Object[]> linhas = em.createNativeQuery(
                "select o.idbam, p.nome, p.prontuario, leito.setor, leito.local, o.usuario_nome, o.criado_em, o.justificativa "
                        + "from cdss_alerta_override o "
                        + "left join pacientes p on p.idpaciente = o.idpaciente "
                        + "left join lateral (select s.setor, l.local from novointernado n "
                        + "  left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso "
                        + "  left join localcenso l on l.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "  where n.nbam = o.idbam limit 1) leito on true "
                        + "where o.modulo_origem = :modulo and o.unidade = :unidade "
                        + "and o.criado_em >= :inicio and o.criado_em < :fim order by o.criado_em")
                .setParameter("modulo", MODULO)
                .setParameter("unidade", unidade)
                .setParameter("inicio", dia.atStartOfDay())
                .setParameter("fim", dia.plusDays(1).atStartOfDay())
                .getResultList();
        String[] campos = {"idbam", "nome", "prontuario", "setor", "leito", "por", "em", "conduta"};
        List<Map<String, Object>> lista = new ArrayList<>();
        for (Object[] l : linhas) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < campos.length; i++) {
                Object v = l[i];
                m.put(campos[i], v instanceof java.sql.Timestamp t ? t.toLocalDateTime().toString()
                        : v instanceof LocalDateTime d ? d.toString() : v);
            }
            lista.add(m);
        }
        return lista;
    }

    /** Ultima ciencia de NEWS2 das ultimas 24 h por BAM (painel do plantao de enfermagem). */
    public static Map<Integer, Map<String, Object>> ultimasCiencias(List<Integer> bams, LocalDateTime agora) {
        Map<Integer, Map<String, Object>> r = new HashMap<>();
        if (bams == null || bams.isEmpty()) return r;
        List<CdssAlertaOverride> lista = CdssAlertaOverride.list(
                "moduloOrigem = ?1 and idbam in ?2 and criadoEm >= ?3 order by criadoEm desc",
                MODULO, bams, agora.minusHours(24));
        for (CdssAlertaOverride o : lista) {
            r.putIfAbsent(o.getIdbam(), ciencia(o));
        }
        return r;
    }

    private static String exigirMatricula(AuthenticatedUser usuario) {
        if (usuario == null || usuario.matricula() == null || usuario.matricula().isBlank()) {
            throw new SecurityException("Sessao sem profissional identificado.");
        }
        return usuario.matricula().trim();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> montar(String unidade, LocalDateTime agora) {
        List<Object[]> linhas = em.createNativeQuery(
                "select distinct on (n.nbam) n.nbam, p.idpaciente, p.nome, p.prontuario, s.setor, l.local "
                        + "from novointernado n "
                        + "join bam b on b.idbam = n.nbam "
                        + "join pacientes p on p.idpaciente = b.paciente_idpaciente "
                        + "left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso "
                        + "left join localcenso l on l.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "where n.unidade = :unidade and coalesce(n.alta, false) = false "
                        + "order by n.nbam desc")
                .setParameter("unidade", unidade)
                .getResultList();

        List<Integer> bams = new ArrayList<>();
        for (Object[] l : linhas) {
            bams.add(((Number) l[0]).intValue());
        }
        Map<Integer, Map<String, Object>> news2 = news2Service.porBam(bams);

        // Candidatos (risco medio/alto na janela) antes de buscar as ciencias.
        List<Object[]> candidatos = new ArrayList<>();
        List<String> codigos = new ArrayList<>();
        for (Object[] l : linhas) {
            Map<String, Object> n = news2.get(((Number) l[0]).intValue());
            if (emAlerta(n)) {
                candidatos.add(l);
                codigos.add(PREFIXO_CODIGO + n.get("idAfericao"));
            }
        }
        Map<String, CdssAlertaOverride> ciencias = new HashMap<>();
        if (!codigos.isEmpty()) {
            List<CdssAlertaOverride> lista = CdssAlertaOverride.list(
                    "moduloOrigem = ?1 and alertaCodigo in ?2 order by criadoEm", MODULO, codigos);
            lista.forEach(o -> ciencias.putIfAbsent(o.getAlertaCodigo(), o));
        }

        List<Map<String, Object>> itens = new ArrayList<>();
        for (Object[] l : candidatos) {
            int idbam = ((Number) l[0]).intValue();
            Map<String, Object> n = news2.get(idbam);
            CdssAlertaOverride c = ciencias.get(PREFIXO_CODIGO + n.get("idAfericao"));
            String status = classificar(n, c == null ? null : c.getCriadoEm(), agora);
            if (status == null) continue;
            Map<String, Object> i = new LinkedHashMap<>();
            i.put("idbam", idbam);
            i.put("idpaciente", ((Number) l[1]).intValue());
            i.put("nome", l[2]);
            i.put("prontuario", l[3]);
            i.put("setor", l[4]);
            i.put("leito", l[5]);
            i.put("idAfericao", n.get("idAfericao"));
            i.put("total", n.get("total"));
            i.put("risco", n.get("risco"));
            i.put("tendencia", n.get("tendencia"));
            i.put("valores", n.get("valores"));
            i.put("aferidoEm", n.get("aferidoEm"));
            i.put("horasDesdeAfericao", n.get("horasDesdeAfericao"));
            i.put("orientacao", n.get("orientacao"));
            i.put("aviso", n.get("aviso"));
            i.put("status", status);
            if (c != null) {
                i.put("ciencia", ciencia(c));
                i.put("reavaliarAte", c.getCriadoEm().plusMinutes(prazoMinutos(String.valueOf(n.get("risco")))).toString());
            }
            itens.add(i);
        }
        // Pendentes primeiro; dentro de cada grupo, alto antes de medio e maior escore antes.
        itens.sort(Comparator
                .comparing((Map<String, Object> i) -> "PENDENTE".equals(i.get("status")) ? 0 : 1)
                .thenComparing(i -> "ALTO".equals(i.get("risco")) ? 0 : 1)
                .thenComparing(i -> -((Number) i.get("total")).intValue()));

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("geradoEm", agora.toString());
        r.put("pendentes", itens.stream().filter(i -> "PENDENTE".equals(i.get("status"))).count());
        r.put("itens", itens);
        return r;
    }

    /** NEWS2 valido, de risco medio/alto e aferido nas ultimas JANELA_HORAS. */
    static boolean emAlerta(Map<String, Object> n) {
        if (n == null || !(n.get("total") instanceof Number) || !(n.get("idAfericao") instanceof Number)) return false;
        if (!RISCOS_ALERTA.contains(String.valueOf(n.get("risco")))) return false;
        Object horas = n.get("horasDesdeAfericao");
        // Sem data legivel nao da para saber se e recente: nao aciona (aparece no plantao do mesmo jeito).
        return horas instanceof Number h && h.longValue() >= 0 && h.longValue() < JANELA_HORAS;
    }

    /**
     * PENDENTE: sem ciencia. REAVALIAR: ciencia dada, mas nenhuma afericao nova depois do prazo.
     * null: ciencia dentro do prazo (nada a mostrar) ou fora de alerta.
     */
    static String classificar(Map<String, Object> n, LocalDateTime cienciaEm, LocalDateTime agora) {
        if (!emAlerta(n)) return null;
        if (cienciaEm == null) return "PENDENTE";
        long passou = Duration.between(cienciaEm, agora).toMinutes();
        return passou >= prazoMinutos(String.valueOf(n.get("risco"))) ? "REAVALIAR" : null;
    }

    static long prazoMinutos(String risco) {
        return "ALTO".equals(risco) ? PRAZO_REAVALIAR_ALTO_MIN : PRAZO_REAVALIAR_MEDIO_MIN;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> itens(Map<String, Object> dados) {
        return (List<Map<String, Object>>) dados.get("itens");
    }

    private static Map<String, Object> ciencia(CdssAlertaOverride c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("por", c.getUsuarioNome());
        m.put("em", c.getCriadoEm() == null ? null : c.getCriadoEm().toString());
        m.put("conduta", c.getJustificativa());
        return m;
    }

    private static String exigirUnidade(String unidade) {
        if (unidade == null || unidade.isBlank()) {
            throw new SecurityException("Sessao sem unidade identificada.");
        }
        return unidade.trim();
    }

    private static Integer inteiro(Object o) {
        if (o instanceof Number n) return n.intValue();
        try {
            return o == null ? null : Integer.valueOf(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
