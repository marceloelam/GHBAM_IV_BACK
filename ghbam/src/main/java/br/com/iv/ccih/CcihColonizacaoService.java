package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.logging.Logger;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;

/**
 * Marcacao permanente de multirresistente (V316): a CCIH marca o paciente, o alerta aparece em
 * qualquer atendimento futuro e, internado de novo, a precaucao de contato abre sozinha.
 */
@ApplicationScoped
public class CcihColonizacaoService {

    private static final Logger LOG = Logger.getLogger(CcihColonizacaoService.class);
    private static final String SISTEMA = "SISTEMA";

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    // ---------------------------------------------------------------- comuns

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String limitar(String valor, int max) {
        if (valor == null) return null;
        return valor.length() > max ? valor.substring(0, max) : valor;
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static Integer inteiro(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String textoDe(Object v) {
        return v == null ? null : v.toString();
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(limitar(evento, 250));
        logService.salvarLogAsync(log);
    }

    private static Map<String, Object> perfilMap(String perfil) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("codigo", perfil);
        m.put("sigla", CcihColonizacaoRules.sigla(perfil));
        m.put("rotulo", CcihColonizacaoRules.PERFIS.getOrDefault(perfil, perfil));
        return m;
    }

    @SuppressWarnings("unchecked")
    private static String siglasDe(Map<String, Object> paciente) {
        return CcihColonizacaoRules.siglas(((List<Map<String, Object>>) paciente.get("marcacoes")).stream()
                .map(m -> String.valueOf(m.get("codigo"))).toList());
    }

    // ---------------------------------------------------------------- painel da CCIH

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> painel(AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        garantirPrecaucoes(un, null);
        List<Object[]> linhas = em.createNativeQuery("""
                SELECT c.id, c.idpaciente, p.nome, c.perfil, c.microrganismo, c.material, c.identificado_em,
                       c.observacao, c.unidade, c.registrado_por, c.registrado_em, c.idbam,
                       i.nbam, i.setor, i.local
                FROM ccih_colonizacao c
                LEFT JOIN pacientes p ON p.idpaciente = c.idpaciente
                LEFT JOIN LATERAL (
                    SELECT n.nbam, s.setor, l.local FROM novointernado n
                    JOIN bam b ON b.idbam = n.nbam
                    LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                    LEFT JOIN localcenso l ON l.idsetorlocalcenso = n.local_idsetorlocalcenso
                    WHERE b.paciente_idpaciente = c.idpaciente AND n.unidade = :un
                      AND COALESCE(n.alta, false) = false AND n.nbam > 0
                    ORDER BY n.nbam DESC LIMIT 1) i ON true
                WHERE c.encerrado_em IS NULL
                ORDER BY (i.nbam IS NULL), p.nome, c.identificado_em
                LIMIT 2000""")
                .setParameter("un", un)
                .getResultList();

        Set<Integer> bams = new LinkedHashSet<>();
        for (Object[] l : linhas) if (l[12] != null) bams.add(((Number) l[12]).intValue());
        Map<Integer, String> precaucoes = new HashMap<>();
        if (!bams.isEmpty()) {
            for (CcihIsolamento i : CcihIsolamento.<CcihIsolamento>list("idbam in ?1 and encerradoEm is null", bams)) {
                precaucoes.merge(i.idbam, CcihRules.ISOLAMENTOS.getOrDefault(i.tipo, i.tipo), (a, b) -> a + "; " + b);
            }
        }

        Map<Integer, Map<String, Object>> porPaciente = new LinkedHashMap<>();
        Map<String, Long> contagem = new HashMap<>();
        for (Object[] l : linhas) {
            Integer idp = ((Number) l[1]).intValue();
            Map<String, Object> pac = porPaciente.computeIfAbsent(idp, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                Integer bam = inteiro(l[12]);
                m.put("idpaciente", idp);
                m.put("paciente", l[2]);
                m.put("internado", bam != null);
                m.put("idbam", bam);
                m.put("setor", l[13]);
                m.put("leito", l[14]);
                m.put("precaucao", bam == null ? null : precaucoes.get(bam));
                m.put("marcacoes", new ArrayList<Map<String, Object>>());
                return m;
            });
            String perfil = String.valueOf(l[3]);
            contagem.merge(perfil, 1L, Long::sum);
            Map<String, Object> mk = perfilMap(perfil);
            mk.put("id", ((Number) l[0]).longValue());
            mk.put("microrganismo", l[4]);
            mk.put("material", l[5]);
            mk.put("identificadoEm", textoDe(l[6]));
            mk.put("observacao", l[7]);
            mk.put("unidade", l[8]);
            mk.put("registradoPor", l[9]);
            mk.put("registradoEm", textoDe(l[10]));
            mk.put("idbamOrigem", inteiro(l[11]));
            ((List<Map<String, Object>>) pac.get("marcacoes")).add(mk);
        }
        List<Map<String, Object>> pacientes = new ArrayList<>(porPaciente.values());
        pacientes.forEach(p -> p.put("siglas", siglasDe(p)));

        long internados = pacientes.stream().filter(p -> Boolean.TRUE.equals(p.get("internado"))).count();
        long semPrecaucao = pacientes.stream()
                .filter(p -> Boolean.TRUE.equals(p.get("internado")) && p.get("precaucao") == null).count();
        List<Map<String, Object>> porPerfil = new ArrayList<>();
        for (String k : CcihColonizacaoRules.PERFIS.keySet()) {
            if (!contagem.containsKey(k)) continue;
            Map<String, Object> m = perfilMap(k);
            m.put("quantidade", contagem.get(k));
            porPerfil.add(m);
        }

        List<Object[]> encerradas = em.createNativeQuery("""
                SELECT c.id, c.idpaciente, p.nome, c.perfil, c.identificado_em, c.encerrado_em,
                       c.encerrado_por, c.motivo_encerramento
                FROM ccih_colonizacao c
                LEFT JOIN pacientes p ON p.idpaciente = c.idpaciente
                WHERE c.encerrado_em IS NOT NULL
                ORDER BY c.encerrado_em DESC
                LIMIT 30""")
                .getResultList();
        List<Map<String, Object>> fechadas = new ArrayList<>();
        for (Object[] l : encerradas) {
            Map<String, Object> m = perfilMap(String.valueOf(l[3]));
            m.put("id", ((Number) l[0]).longValue());
            m.put("idpaciente", inteiro(l[1]));
            m.put("paciente", l[2]);
            m.put("identificadoEm", textoDe(l[4]));
            m.put("encerradoEm", textoDe(l[5]));
            m.put("encerradoPor", l[6]);
            m.put("motivoEncerramento", l[7]);
            fechadas.add(m);
        }

        Map<String, Object> totais = new LinkedHashMap<>();
        totais.put("pacientes", pacientes.size());
        totais.put("marcacoes", linhas.size());
        totais.put("internados", internados);
        totais.put("semPrecaucao", semPrecaucao);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("totais", totais);
        r.put("porPerfil", porPerfil);
        r.put("pacientes", pacientes);
        r.put("encerradas", fechadas);
        r.put("perfis", CcihColonizacaoRules.PERFIS.keySet().stream().map(CcihColonizacaoService::perfilMap).toList());
        log(un, "CCIH: consultou multirresistentes (" + pacientes.size() + " pacientes) - por matricula " + u.matricula());
        return r;
    }

    // ---------------------------------------------------------------- marcar / encerrar

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> registrar(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Integer idbam = inteiro(texto(p, "idbam"));
        if (idbam == null || idbam <= 0) {
            throw new IllegalArgumentException("Informe o BAM em que o microrganismo foi identificado.");
        }
        List<Object[]> bam = em.createNativeQuery(
                "SELECT b.paciente_idpaciente, p.nome FROM bam b "
                        + "LEFT JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
                        + "WHERE b.idbam = :bam AND b.unidade = :un")
                .setParameter("bam", idbam)
                .setParameter("un", un)
                .setMaxResults(1)
                .getResultList();
        if (bam.isEmpty() || bam.get(0)[0] == null) {
            throw new IllegalArgumentException("BAM " + idbam + " nao encontrado nesta unidade.");
        }
        Integer idpaciente = ((Number) bam.get(0)[0]).intValue();
        String perfil = CcihRules.codigo(CcihColonizacaoRules.PERFIS, texto(p, "perfil"), "Perfil de resistencia");
        String microrganismo = texto(p, "microrganismo");
        if ("OUTRO".equals(perfil) && microrganismo == null) {
            throw new IllegalArgumentException("Em \"Outro multirresistente\", informe o microrganismo.");
        }
        LocalDate identificado;
        try {
            identificado = LocalDate.parse(String.valueOf(texto(p, "identificadoEm")));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data da identificacao invalida; use aaaa-mm-dd.");
        }
        if (identificado.isAfter(LocalDate.now())) throw new IllegalArgumentException("Data da identificacao no futuro.");
        if (identificado.isBefore(LocalDate.now().minusYears(10))) {
            throw new IllegalArgumentException("Data da identificacao muito antiga.");
        }
        if (CcihColonizacao.count("idpaciente = ?1 and perfil = ?2 and encerradoEm is null", idpaciente, perfil) > 0) {
            throw new IllegalStateException("O paciente ja esta marcado com " + CcihColonizacaoRules.sigla(perfil) + ".");
        }
        CcihColonizacao c = new CcihColonizacao();
        c.idpaciente = idpaciente;
        c.unidade = un;
        c.idbam = idbam;
        c.perfil = perfil;
        c.microrganismo = limitar(microrganismo, 120);
        c.material = limitar(texto(p, "material"), 120);
        c.identificadoEm = identificado;
        c.observacao = limitar(texto(p, "observacao"), 500);
        c.registradoEm = LocalDateTime.now();
        c.registradoPor = limitar(nome(u), 120);
        c.registradoPorMatricula = u.matricula();
        c.persist();
        log(un, "CCIH: marcou multirresistente " + perfil + " (id " + c.id + ") paciente " + idpaciente
                + " BAM " + idbam + " - por matricula " + u.matricula());
        int abertas = garantirPrecaucoes(un, idpaciente);
        Map<String, Object> r = perfilMap(perfil);
        r.put("id", c.id);
        r.put("idpaciente", idpaciente);
        r.put("paciente", bam.get(0)[1]);
        r.put("precaucaoAberta", abertas > 0);
        return r;
    }

    @Transactional
    public Map<String, Object> encerrar(Long id, String motivo, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String m = motivo == null ? "" : motivo.trim();
        if (m.length() < CcihColonizacaoRules.MOTIVO_MINIMO) {
            throw new IllegalArgumentException("Descreva o motivo (ex.: 3 culturas de vigilância negativas), com pelo menos "
                    + CcihColonizacaoRules.MOTIVO_MINIMO + " caracteres.");
        }
        CcihColonizacao c = id == null ? null : CcihColonizacao.findById(id);
        if (c == null) throw new IllegalArgumentException("Marcacao nao encontrada.");
        if (c.encerradoEm == null) {
            c.encerradoEm = LocalDateTime.now();
            c.encerradoPor = limitar(nome(u), 120);
            c.encerradoPorMatricula = u.matricula();
            c.motivoEncerramento = limitar(m, 500);
            log(un, "CCIH: encerrou marcacao de multirresistente " + c.perfil + " (id " + c.id + ") paciente "
                    + c.idpaciente + " - por matricula " + u.matricula());
        }
        Map<String, Object> r = perfilMap(c.perfil);
        r.put("id", c.id);
        r.put("encerradoEm", textoDe(c.encerradoEm));
        return r;
    }

    // ---------------------------------------------------------------- alerta nas outras telas

    /** Marcacoes ativas por paciente (recepcao, NIR, prescricao); so volta quem tem marcacao. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> alertas(String ids, AuthenticatedUser u) {
        Set<Integer> lista = new LinkedHashSet<>();
        if (ids != null) {
            Arrays.stream(ids.split(",")).map(CcihColonizacaoService::inteiro)
                    .filter(i -> i != null && i > 0).limit(CcihColonizacaoRules.MAX_PACIENTES_ALERTA).forEach(lista::add);
        }
        if (lista.isEmpty()) return List.of();
        List<Object[]> linhas = em.createNativeQuery("""
                SELECT c.idpaciente, c.perfil, c.identificado_em, c.microrganismo
                FROM ccih_colonizacao c
                WHERE c.encerrado_em IS NULL AND c.idpaciente IN (:ids)
                ORDER BY c.idpaciente, c.identificado_em""")
                .setParameter("ids", lista)
                .getResultList();
        Map<Integer, Map<String, Object>> porPaciente = new LinkedHashMap<>();
        for (Object[] l : linhas) {
            Integer idp = ((Number) l[0]).intValue();
            Map<String, Object> pac = porPaciente.computeIfAbsent(idp, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("idpaciente", idp);
                m.put("marcacoes", new ArrayList<Map<String, Object>>());
                return m;
            });
            Map<String, Object> mk = perfilMap(String.valueOf(l[1]));
            mk.put("identificadoEm", textoDe(l[2]));
            mk.put("microrganismo", l[3]);
            ((List<Map<String, Object>>) pac.get("marcacoes")).add(mk);
        }
        List<Map<String, Object>> r = new ArrayList<>(porPaciente.values());
        r.forEach(p -> p.put("siglas", siglasDe(p)));
        if (!r.isEmpty()) {
            String un = u.unidade() == null ? "" : u.unidade().trim();
            log(un, "CCIH: alerta de multirresistente exibido para " + r.size() + " paciente(s) - por matricula " + u.matricula());
        }
        return r;
    }

    /** Prescricao/enfermagem: marcacoes do paciente do BAM; abre a precaucao antes de a tela ler os isolamentos. */
    @SuppressWarnings("unchecked")
    @Transactional
    public List<Map<String, Object>> doBam(Integer idbam, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        if (idbam == null || idbam <= 0) return List.of();
        List<Object> pac = em.createNativeQuery(
                "SELECT b.paciente_idpaciente FROM bam b WHERE b.idbam = :bam AND b.unidade = :un")
                .setParameter("bam", idbam)
                .setParameter("un", un)
                .setMaxResults(1)
                .getResultList();
        Integer idpaciente = pac.isEmpty() ? null : inteiro(pac.get(0));
        if (idpaciente == null) return List.of();
        if (CcihColonizacao.count("idpaciente = ?1 and encerradoEm is null", idpaciente) == 0) return List.of();
        garantirPrecaucoes(un, idpaciente);
        List<Map<String, Object>> r = alertas(String.valueOf(idpaciente), u);
        return r.isEmpty() ? List.of() : (List<Map<String, Object>>) r.get(0).get("marcacoes");
    }

    // ---------------------------------------------------------------- precaucao automatica

    /**
     * Abre precaucao de contato para internado da unidade com marcacao ativa e sem precaucao de contato.
     * Nao reabre se a CCIH ja encerrou a precaucao automatica nesta internacao. idpaciente null = todos.
     */
    @SuppressWarnings("unchecked")
    @Transactional
    public int garantirPrecaucoes(String un, Integer idpaciente) {
        String sql = """
                SELECT n.nbam, b.paciente_idpaciente, s.setor, l.local, string_agg(DISTINCT c.perfil, ',')
                FROM novointernado n
                JOIN bam b ON b.idbam = n.nbam
                JOIN ccih_colonizacao c ON c.idpaciente = b.paciente_idpaciente AND c.encerrado_em IS NULL
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                LEFT JOIN localcenso l ON l.idsetorlocalcenso = n.local_idsetorlocalcenso
                WHERE n.unidade = :un AND COALESCE(n.alta, false) = false AND n.nbam > 0
                  AND NOT EXISTS (SELECT 1 FROM ccih_isolamento i
                                  WHERE i.idbam = n.nbam AND i.tipo LIKE 'CONTATO%'
                                    AND (i.encerrado_em IS NULL OR i.iniciado_por_matricula = 'SISTEMA'))"""
                + (idpaciente == null ? "" : " AND b.paciente_idpaciente = :pac")
                + " GROUP BY n.nbam, b.paciente_idpaciente, s.setor, l.local";
        Query q = em.createNativeQuery(sql).setParameter("un", un);
        if (idpaciente != null) q.setParameter("pac", idpaciente);
        List<Object[]> pendentes = q.getResultList();
        Set<Integer> feitos = new LinkedHashSet<>();
        for (Object[] l : pendentes) {
            Integer bam = ((Number) l[0]).intValue();
            if (!feitos.add(bam)) continue;
            List<String> perfis = Arrays.asList(String.valueOf(l[4]).split(","));
            CcihIsolamento i = new CcihIsolamento();
            i.unidade = un;
            i.idbam = bam;
            i.idpaciente = inteiro(l[1]);
            i.setor = limitar(textoDe(l[2]), 120);
            i.leito = limitar(textoDe(l[3]), 80);
            i.tipo = CcihColonizacaoRules.PRECAUCAO;
            i.motivo = limitar(CcihColonizacaoRules.motivoPrecaucao(perfis), 500);
            i.microrganismo = limitar(CcihColonizacaoRules.siglas(perfis), 120);
            i.iniciadoEm = LocalDateTime.now();
            i.iniciadoPor = "Marcação permanente (automático)";
            i.iniciadoPorMatricula = SISTEMA;
            i.persist();
            log(un, "CCIH: precaucao de contato aberta automaticamente (multirresistente " + i.microrganismo + ") BAM " + bam);
        }
        return feitos.size();
    }

    /** A cada 10 min, em cada municipio: o reinternado colonizado ganha a precaucao sem esperar alguem abrir a tela. */
    @Scheduled(every = "10m", delayed = "3m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void precaucoesAgendadas() {
        br.com.iv.plataforma.municipio.MunicipioRoteamento.emCadaMunicipio(CcihColonizacaoService.class,
                "ccihColonizacaoPrecaucao", CcihColonizacaoService::abrirPrecaucoesPendentes);
    }

    @ActivateRequestContext
    @Transactional
    void abrirPrecaucoesPendentes() {
        try {
            @SuppressWarnings("unchecked")
            List<Object> unidades = em.createNativeQuery("""
                    SELECT DISTINCT n.unidade FROM novointernado n
                    JOIN bam b ON b.idbam = n.nbam
                    JOIN ccih_colonizacao c ON c.idpaciente = b.paciente_idpaciente AND c.encerrado_em IS NULL
                    WHERE COALESCE(n.alta, false) = false AND n.nbam > 0 AND n.unidade IS NOT NULL""")
                    .getResultList();
            for (Object un : unidades) {
                int n = garantirPrecaucoes(String.valueOf(un).trim(), null);
                if (n > 0) LOG.infof("CCIH multirresistente %s: %d precaucao(oes) aberta(s)", un, n);
            }
        } catch (RuntimeException e) {
            LOG.warn("CCIH precaucao de multirresistente falhou: " + e.getMessage());
        }
    }
}
