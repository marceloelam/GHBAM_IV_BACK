package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Microbiologia da CCIH (V320): culturas e antibiogramas lancados pela CCIH, antibiograma cumulativo,
 * perfil multirresistente sugerido e alertas (multirresistente sem marcacao, hemocultura hospitalar
 * sem caso de IRAS). Tudo na unidade da sessao.
 */
@ApplicationScoped
public class CcihMicrobiologiaService {

    private static final int DIAS_PADRAO = 90;
    private static final int DIAS_MAXIMO = 400;
    private static final int LIMITE_LISTA = 500;
    private static final int MAX_TESTES = 60;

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

    private static Integer inteiro(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static LocalDate data(String valor, String rotulo, boolean obrigatoria) {
        if (valor == null) {
            if (obrigatoria) throw new IllegalArgumentException("Informe a data " + rotulo + ".");
            return null;
        }
        LocalDate d;
        try {
            d = LocalDate.parse(valor.length() > 10 ? valor.substring(0, 10) : valor);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data " + rotulo + " inválida; use aaaa-mm-dd.");
        }
        if (d.isAfter(LocalDate.now())) throw new IllegalArgumentException("A data " + rotulo + " está no futuro.");
        if (d.isBefore(LocalDate.now().minusYears(5))) throw new IllegalArgumentException("A data " + rotulo + " é muito antiga.");
        return d;
    }

    private static LocalDate dataTexto(Object v) {
        if (v == null) return null;
        try {
            return LocalDate.parse(String.valueOf(v).substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(limitar(evento, 250));
        logService.salvarLogAsync(log);
    }

    private static Map<String, Object> catalogos() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("materiais", CcihMicrobiologiaRules.MATERIAIS);
        c.put("resultados", CcihMicrobiologiaRules.RESULTADOS);
        c.put("perfis", CcihColonizacaoRules.PERFIS);
        return c;
    }

    // ---------------------------------------------------------------- painel

    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(String inicio, String fim, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        LocalDate ate = fim == null || fim.isBlank() ? LocalDate.now() : data(fim, "final", true);
        LocalDate de = inicio == null || inicio.isBlank() ? ate.minusDays(DIAS_PADRAO) : data(inicio, "inicial", true);
        if (de.isAfter(ate)) throw new IllegalArgumentException("A data inicial é depois da final.");
        if (ChronoUnit.DAYS.between(de, ate) > DIAS_MAXIMO) throw new IllegalArgumentException("Período máximo de " + DIAS_MAXIMO + " dias.");

        List<CcihCultura> culturas = CcihCultura.find(
                "unidade = ?1 AND dataColeta >= ?2 AND dataColeta <= ?3 ORDER BY dataColeta DESC, id DESC", un, de, ate)
                .page(0, LIMITE_LISTA).list();
        List<Long> ids = culturas.stream().map(c -> c.id).toList();
        Map<Long, Map<String, String>> testes = new HashMap<>();
        if (!ids.isEmpty()) {
            for (CcihCulturaTeste t : CcihCulturaTeste.<CcihCulturaTeste>list("culturaId IN ?1 ORDER BY id", ids)) {
                testes.computeIfAbsent(t.culturaId, k -> new LinkedHashMap<>()).put(t.antimicrobiano, t.resultado);
            }
        }
        Set<Integer> pacientes = new HashSet<>();
        Set<Integer> bams = new HashSet<>();
        culturas.forEach(c -> { pacientes.add(c.idpaciente); bams.add(c.idbam); });
        Map<Integer, Object[]> dadosPaciente = new HashMap<>();
        Set<String> marcados = new HashSet<>();
        Set<Integer> bamsComCaso = new HashSet<>();
        if (!pacientes.isEmpty()) {
            for (Object[] l : (List<Object[]>) em.createNativeQuery(
                    "SELECT idpaciente, nome, prontuario FROM pacientes WHERE idpaciente IN (:ids)")
                    .setParameter("ids", pacientes).getResultList()) {
                dadosPaciente.put(((Number) l[0]).intValue(), l);
            }
            for (CcihColonizacao c : CcihColonizacao.<CcihColonizacao>list("idpaciente IN ?1 AND encerradoEm IS NULL", pacientes)) {
                marcados.add(c.idpaciente + "|" + c.perfil);
            }
            for (CcihCaso c : CcihCaso.<CcihCaso>list("unidade = ?1 AND idbam IN ?2", un, bams)) bamsComCaso.add(c.idbam);
        }

        List<Map<String, Object>> lista = new ArrayList<>();
        List<Map<String, Object>> semMarcacao = new ArrayList<>();
        List<Map<String, Object>> semCaso = new ArrayList<>();
        List<CcihMicrobiologiaRules.Isolado> isolados = new ArrayList<>();
        int positivas = 0;
        int hospitalares = 0;
        int multirresistentes = 0;
        for (CcihCultura c : culturas) {
            Map<String, String> t = testes.getOrDefault(c.id, Map.of());
            boolean valida = c.anuladoEm == null;
            boolean positiva = valida && CcihMicrobiologiaRules.POSITIVO.equals(c.resultado) && !c.contaminante;
            Object[] pac = dadosPaciente.get(c.idpaciente);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", c.id);
            r.put("idbam", c.idbam);
            r.put("idpaciente", c.idpaciente);
            r.put("paciente", pac == null ? null : pac[1]);
            r.put("prontuario", pac == null ? null : pac[2]);
            r.put("setor", c.setor);
            r.put("dataColeta", c.dataColeta);
            r.put("dataResultado", c.dataResultado);
            r.put("material", c.material);
            r.put("materialRotulo", CcihMicrobiologiaRules.MATERIAIS.get(c.material));
            r.put("resultado", c.resultado);
            r.put("microrganismo", c.microrganismo);
            r.put("contaminante", c.contaminante);
            r.put("perfil", c.perfil);
            r.put("perfilSigla", c.perfil == null ? null : CcihColonizacaoRules.sigla(c.perfil));
            r.put("aquisicao", c.aquisicao);
            r.put("laboratorio", c.laboratorio);
            r.put("observacao", c.observacao);
            r.put("testes", t);
            r.put("criadoPor", c.criadoPor);
            r.put("criadoEm", c.criadoEm);
            r.put("anulada", !valida);
            r.put("motivoAnulacao", c.motivoAnulacao);
            boolean marcado = c.perfil != null && marcados.contains(c.idpaciente + "|" + c.perfil);
            r.put("marcado", marcado);
            lista.add(r);
            if (!positiva) continue;
            positivas++;
            if (CcihMicrobiologiaRules.HOSPITALAR.equals(c.aquisicao)) hospitalares++;
            if (c.perfil != null) {
                multirresistentes++;
                if (!marcado) semMarcacao.add(r);
            }
            if ("SANGUE".equals(c.material) && CcihMicrobiologiaRules.HOSPITALAR.equals(c.aquisicao) && !bamsComCaso.contains(c.idbam)) {
                semCaso.add(r);
            }
            if (!CcihMicrobiologiaRules.VIGILANCIA.equals(c.material) && c.microrganismo != null) {
                isolados.add(new CcihMicrobiologiaRules.Isolado(c.idpaciente, c.microrganismo, c.dataColeta, t));
            }
        }

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("culturas", culturas.stream().filter(c -> c.anuladoEm == null).count());
        resumo.put("positivas", positivas);
        resumo.put("hospitalares", hospitalares);
        resumo.put("multirresistentes", multirresistentes);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("inicio", de);
        r.put("fim", ate);
        r.put("culturas", lista);
        r.put("limitado", culturas.size() >= LIMITE_LISTA);
        r.put("resumo", resumo);
        r.put("semMarcacao", semMarcacao);
        r.put("semCaso", semCaso);
        r.put("cumulativo", CcihMicrobiologiaRules.cumulativo(isolados));
        r.put("minimoIsolados", CcihMicrobiologiaRules.MIN_ISOLADOS);
        r.put("catalogos", catalogos());
        return r;
    }

    // ---------------------------------------------------------------- lancamento

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> registrar(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Integer idbam = inteiro(p == null ? null : p.get("idbam"));
        if (idbam == null || idbam <= 0) throw new IllegalArgumentException("Informe o BAM do paciente.");
        List<Object[]> bam = em.createNativeQuery(
                "SELECT b.paciente_idpaciente, to_char(b.data, 'YYYY-MM-DD') FROM bam b WHERE b.idbam = :bam AND b.unidade = :un")
                .setParameter("bam", idbam).setParameter("un", un).setMaxResults(1).getResultList();
        if (bam.isEmpty() || bam.get(0)[0] == null) throw new IllegalArgumentException("BAM " + idbam + " não encontrado nesta unidade.");
        LocalDate admissao = dataTexto(bam.get(0)[1]);

        CcihCultura c = new CcihCultura();
        c.unidade = un;
        c.idbam = idbam;
        c.idpaciente = ((Number) bam.get(0)[0]).intValue();
        c.dataColeta = data(texto(p, "dataColeta"), "da coleta", true);
        if (admissao != null && c.dataColeta.isBefore(admissao.minusDays(1))) {
            throw new IllegalArgumentException("A coleta é anterior ao atendimento do BAM " + idbam + ".");
        }
        c.dataResultado = data(texto(p, "dataResultado"), "do resultado", false);
        if (c.dataResultado != null && c.dataResultado.isBefore(c.dataColeta)) {
            throw new IllegalArgumentException("O resultado não pode ser antes da coleta.");
        }
        c.material = CcihRules.normalizar(texto(p, "material"));
        if (!CcihMicrobiologiaRules.MATERIAIS.containsKey(c.material)) throw new IllegalArgumentException("Escolha o material da cultura.");
        c.resultado = CcihRules.normalizar(texto(p, "resultado"));
        if (!CcihMicrobiologiaRules.RESULTADOS.containsKey(c.resultado)) throw new IllegalArgumentException("Informe se a cultura foi positiva ou negativa.");

        Map<String, String> testes = new LinkedHashMap<>();
        if (CcihMicrobiologiaRules.POSITIVO.equals(c.resultado)) {
            String micro = texto(p, "microrganismo");
            if (micro == null || micro.length() < 3) throw new IllegalArgumentException("Informe o microrganismo isolado.");
            c.microrganismo = limitar(micro, 120);
            c.contaminante = Boolean.TRUE.equals(p.get("contaminante")) || "true".equals(texto(p, "contaminante"));
            Object lista = p.get("testes");
            if (lista instanceof List<?> l) {
                if (l.size() > MAX_TESTES) throw new IllegalArgumentException("Antibiograma com antimicrobianos demais.");
                for (Object o : l) {
                    if (!(o instanceof Map<?, ?> m)) continue;
                    String atm = CcihMicrobiologiaRules.antimicrobiano(m.get("antimicrobiano") == null ? null : String.valueOf(m.get("antimicrobiano")));
                    String res = CcihRules.normalizar(m.get("resultado") == null ? null : String.valueOf(m.get("resultado")));
                    if (atm.isEmpty() || res.isEmpty()) continue;
                    if (!List.of("S", "I", "R").contains(res)) throw new IllegalArgumentException("Resultado do antibiograma deve ser S, I ou R (" + atm + ").");
                    if (atm.length() > 60) throw new IllegalArgumentException("Nome de antimicrobiano longo demais.");
                    testes.put(atm, res);
                }
            }
            String perfil = texto(p, "perfil");
            if (perfil != null) {
                perfil = CcihRules.normalizar(perfil);
                if (!CcihColonizacaoRules.PERFIS.containsKey(perfil)) throw new IllegalArgumentException("Perfil de resistência inválido.");
                c.perfil = perfil;
            } else if (!c.contaminante) {
                c.perfil = CcihMicrobiologiaRules.perfilSugerido(c.microrganismo, testes);
            }
        } else if (texto(p, "microrganismo") != null || p.get("testes") instanceof List<?> l && !l.isEmpty()) {
            throw new IllegalArgumentException("Cultura negativa não tem microrganismo nem antibiograma.");
        }

        List<Object> setor = em.createNativeQuery(
                "SELECT s.setor FROM novointernado n LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso "
                        + "WHERE n.nbam = :bam AND n.unidade = :un ORDER BY coalesce(n.alta, false)")
                .setParameter("bam", idbam).setParameter("un", un).setMaxResults(1).getResultList();
        String setorInformado = texto(p, "setor");
        c.setor = limitar(setorInformado != null ? setorInformado : setor.isEmpty() || setor.get(0) == null ? null : String.valueOf(setor.get(0)), 120);
        c.aquisicao = setor.isEmpty() ? CcihMicrobiologiaRules.COMUNITARIA : CcihMicrobiologiaRules.aquisicao(admissao, c.dataColeta);
        c.laboratorio = limitar(texto(p, "laboratorio"), 120);
        c.observacao = limitar(texto(p, "observacao"), 500);
        c.criadoEm = LocalDateTime.now();
        c.criadoPor = limitar(nome(u), 120);
        c.criadoPorMatricula = u.matricula();
        c.persist();
        for (Map.Entry<String, String> t : testes.entrySet()) {
            CcihCulturaTeste teste = new CcihCulturaTeste();
            teste.culturaId = c.id;
            teste.antimicrobiano = t.getKey();
            teste.resultado = t.getValue();
            teste.persist();
        }
        log(un, "CCIH microbiologia: cultura " + c.id + " lançada (BAM " + idbam + ", " + c.material + ", " + c.resultado + ")");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", c.id);
        r.put("perfil", c.perfil);
        r.put("perfilSigla", c.perfil == null ? null : CcihColonizacaoRules.sigla(c.perfil));
        r.put("aquisicao", c.aquisicao);
        r.put("marcado", c.perfil != null
                && CcihColonizacao.count("idpaciente = ?1 AND perfil = ?2 AND encerradoEm IS NULL", c.idpaciente, c.perfil) > 0);
        return r;
    }

    @Transactional
    public Map<String, Object> anular(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihCultura c = id == null ? null : CcihCultura.findById(id);
        if (c == null || !un.equals(c.unidade)) throw new IllegalArgumentException("Cultura não encontrada nesta unidade.");
        if (c.anuladoEm != null) throw new IllegalStateException("Cultura já anulada.");
        String motivo = texto(p, "motivo");
        if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Descreva o motivo da anulação (pelo menos 10 caracteres).");
        c.motivoAnulacao = limitar(motivo, 500);
        c.anuladoEm = LocalDateTime.now();
        c.anuladoPor = limitar(nome(u), 120);
        c.anuladoPorMatricula = u.matricula();
        log(un, "CCIH microbiologia: cultura " + c.id + " anulada");
        return Map.of("id", c.id);
    }
}
