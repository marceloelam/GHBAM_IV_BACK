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
import java.util.TreeMap;

import br.com.iv.cdss.service.DispositivoInvasivoService;
import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Modulo da CCIH: casos de IRAS, precaucoes/isolamentos, antimicrobianos de uso
 * restrito, indicadores e alerta de surto. Tudo na unidade da sessao; nada e
 * apagado (descarte, encerramento e decisoes ficam no historico).
 */
@ApplicationScoped
public class CcihService {

    private static final int LIMITE_INTERNADOS = 500;
    private static final int DIAS_ALERTA_SURTO = 30;

    @Inject
    EntityManager em;

    @Inject
    DispositivoInvasivoService dispositivoService;

    @Inject
    LogService logService;

    // ---------------------------------------------------------------- comuns

    static String unidade(AuthenticatedUser u) {
        if (u == null || u.matricula() == null || u.matricula().isBlank()) {
            throw new SecurityException("Sessao sem profissional identificado.");
        }
        String un = u.unidade() == null ? "" : u.unidade().trim();
        if (un.isBlank() || "TODAS".equalsIgnoreCase(un)) {
            throw new IllegalArgumentException("Entre em uma unidade para usar a CCIH.");
        }
        return un;
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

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

    private static Integer inteiro(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null || String.valueOf(v).isBlank()) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor numerico invalido em " + chave + ".");
        }
    }

    private static LocalDate data(String valor, String campo) {
        try {
            return LocalDate.parse(valor == null ? "" : valor.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(campo + " invalida; use aaaa-mm-dd.");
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

    /** Internacao do BAM na unidade (atual ou ja com alta), com setor e leito. */
    private record Internacao(int idbam, Integer idpaciente, String nome, String setor, String leito, boolean alta) {
    }

    @SuppressWarnings("unchecked")
    private Internacao internacao(Integer idbam, String unidade) {
        if (idbam == null || idbam <= 0) {
            throw new IllegalArgumentException("Informe o BAM do paciente.");
        }
        List<Object[]> r = em.createNativeQuery(
                "select b.paciente_idpaciente, p.nome, s.setor, l.local, coalesce(n.alta, false) "
                        + "from novointernado n "
                        + "join bam b on b.idbam = n.nbam "
                        + "left join pacientes p on p.idpaciente = b.paciente_idpaciente "
                        + "left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso "
                        + "left join localcenso l on l.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "where n.nbam = :bam and n.unidade = :unidade "
                        + "order by coalesce(n.alta, false)")
                .setParameter("bam", idbam)
                .setParameter("unidade", unidade)
                .setMaxResults(1)
                .getResultList();
        if (r.isEmpty()) {
            throw new IllegalArgumentException("BAM " + idbam + " nao tem internacao nesta unidade.");
        }
        Object[] l = r.get(0);
        return new Internacao(idbam, l[0] == null ? null : ((Number) l[0]).intValue(),
                l[1] == null ? null : String.valueOf(l[1]), l[2] == null ? null : String.valueOf(l[2]),
                l[3] == null ? null : String.valueOf(l[3]), Boolean.TRUE.equals(l[4]));
    }

    @SuppressWarnings("unchecked")
    private Map<Integer, String> nomesPacientes(Set<Integer> ids) {
        Map<Integer, String> nomes = new HashMap<>();
        ids.remove(null);
        if (ids.isEmpty()) return nomes;
        List<Object[]> r = em.createNativeQuery("select idpaciente, nome from pacientes where idpaciente in (:ids)")
                .setParameter("ids", ids)
                .getResultList();
        for (Object[] l : r) {
            nomes.put(((Number) l[0]).intValue(), l[1] == null ? "" : String.valueOf(l[1]));
        }
        return nomes;
    }

    public Map<String, Object> catalogos() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("sitios", CcihRules.SITIOS);
        c.put("criterios", CcihRules.CRITERIOS);
        c.put("perfis", CcihRules.PERFIS_RESISTENCIA);
        c.put("isolamentos", CcihRules.ISOLAMENTOS);
        c.put("indicacoes", CcihRules.INDICACOES);
        c.put("restritos", CcihRules.ANTIMICROBIANOS_RESTRITOS);
        return c;
    }

    // ---------------------------------------------------------------- painel

    /** Internados da unidade com isolamento, dispositivos, casos e antimicrobianos; contadores e alertas. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(AuthenticatedUser u) {
        String un = unidade(u);
        List<Object[]> linhas = em.createNativeQuery(
                "select distinct on (n.nbam) n.nbam, p.idpaciente, p.nome, p.prontuario, s.setor, l.local "
                        + "from novointernado n "
                        + "join bam b on b.idbam = n.nbam "
                        + "join pacientes p on p.idpaciente = b.paciente_idpaciente "
                        + "left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso "
                        + "left join localcenso l on l.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "where n.unidade = :unidade and coalesce(n.alta, false) = false "
                        + "order by n.nbam desc")
                .setParameter("unidade", un)
                .setMaxResults(LIMITE_INTERNADOS)
                .getResultList();
        List<Integer> bams = new ArrayList<>();
        for (Object[] l : linhas) bams.add(((Number) l[0]).intValue());

        Map<Integer, List<Map<String, Object>>> isol = new HashMap<>();
        Map<Integer, List<Map<String, Object>>> casos = new HashMap<>();
        Map<Integer, List<Map<String, Object>>> atms = new HashMap<>();
        Map<Integer, List<Map<String, Object>>> disp = new HashMap<>();
        if (!bams.isEmpty()) {
            for (CcihIsolamento i : CcihIsolamento.<CcihIsolamento>list(
                    "unidade = ?1 and idbam in ?2 and encerradoEm is null order by iniciadoEm", un, bams)) {
                isol.computeIfAbsent(i.idbam, k -> new ArrayList<>()).add(isolamentoMap(i, null));
            }
            for (CcihCaso c : CcihCaso.<CcihCaso>list(
                    "unidade = ?1 and idbam in ?2 and status <> ?3 order by dataDiagnostico", un, bams,
                    CcihRules.CASO_DESCARTADO)) {
                casos.computeIfAbsent(c.idbam, k -> new ArrayList<>()).add(casoMap(c, null));
            }
            for (CcihAntimicrobiano a : CcihAntimicrobiano.<CcihAntimicrobiano>list(
                    "unidade = ?1 and idbam in ?2 and status in ?3 order by solicitadoEm", un, bams,
                    List.of(CcihRules.ATM_PENDENTE, CcihRules.ATM_LIBERADO))) {
                atms.computeIfAbsent(a.idbam, k -> new ArrayList<>()).add(atmMap(a, null));
            }
            disp = dispositivoService.ativosPorBam(bams);
        }

        int emIsolamento = 0;
        int comDispositivo = 0;
        List<Map<String, Object>> pacientes = new ArrayList<>();
        for (Object[] l : linhas) {
            int idbam = ((Number) l[0]).intValue();
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("idbam", idbam);
            p.put("idpaciente", ((Number) l[1]).intValue());
            p.put("nome", l[2]);
            p.put("prontuario", l[3]);
            p.put("setor", l[4]);
            p.put("leito", l[5]);
            p.put("isolamentos", isol.getOrDefault(idbam, List.of()));
            p.put("casos", casos.getOrDefault(idbam, List.of()));
            p.put("antimicrobianos", atms.getOrDefault(idbam, List.of()));
            List<Map<String, Object>> d = disp.getOrDefault(idbam, List.of());
            p.put("dispositivos", d);
            if (isol.containsKey(idbam)) emIsolamento++;
            if (d.stream().anyMatch(x -> !"AVP".equals(x.get("tipo")))) comDispositivo++;
            pacientes.add(p);
        }

        Map<String, Object> contadores = new LinkedHashMap<>();
        contadores.put("internados", pacientes.size());
        contadores.put("emIsolamento", emIsolamento);
        contadores.put("comDispositivoInvasivo", comDispositivo);
        contadores.put("casosSuspeitos", CcihCaso.count("unidade = ?1 and status = ?2", un, CcihRules.CASO_SUSPEITO));
        contadores.put("antimicrobianosPendentes",
                CcihAntimicrobiano.count("unidade = ?1 and status = ?2", un, CcihRules.ATM_PENDENTE));
        log(un, "CCIH: consultou o painel (" + pacientes.size() + " internados) - por matricula " + u.matricula());

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", un);
        r.put("geradoEm", LocalDateTime.now());
        r.put("limite", LIMITE_INTERNADOS);
        r.put("contadores", contadores);
        r.put("alertasSurto", alertasSurto(un));
        r.put("pacientes", pacientes);
        return r;
    }

    private List<Map<String, Object>> alertasSurto(String un) {
        LocalDate desde = LocalDate.now().minusDays(DIAS_ALERTA_SURTO);
        List<CcihRules.CasoSurto> lista = CcihCaso.<CcihCaso>list(
                "unidade = ?1 and status <> ?2 and dataDiagnostico >= ?3", un, CcihRules.CASO_DESCARTADO, desde)
                .stream()
                .map(c -> new CcihRules.CasoSurto(c.id, c.setor, c.sitio, c.microrganismo, c.dataDiagnostico))
                .toList();
        return CcihRules.alertasSurto(lista);
    }

    // ---------------------------------------------------------------- casos de IRAS

    public List<Map<String, Object>> listarCasos(AuthenticatedUser u, String inicio, String fim, String status) {
        String un = unidade(u);
        LocalDate de = inicio == null || inicio.isBlank() ? LocalDate.now().minusDays(90) : data(inicio, "Data inicial");
        LocalDate ate = fim == null || fim.isBlank() ? LocalDate.now() : data(fim, "Data final");
        List<CcihCaso> casos;
        if (status == null || status.isBlank()) {
            casos = CcihCaso.list("unidade = ?1 and dataDiagnostico between ?2 and ?3 order by dataDiagnostico desc, id desc",
                    un, de, ate);
        } else {
            casos = CcihCaso.list(
                    "unidade = ?1 and dataDiagnostico between ?2 and ?3 and status = ?4 order by dataDiagnostico desc, id desc",
                    un, de, ate, CcihRules.normalizar(status));
        }
        Set<Integer> ids = new HashSet<>();
        casos.forEach(c -> ids.add(c.idpaciente));
        Map<Integer, String> nomes = nomesPacientes(ids);
        log(un, "CCIH: consultou casos de IRAS " + de + " a " + ate + " (" + casos.size() + ") - por matricula " + u.matricula());
        return casos.stream().map(c -> casoMap(c, nomes)).toList();
    }

    @Transactional
    public Map<String, Object> notificarCaso(Map<String, Object> p, AuthenticatedUser u) {
        String un = unidade(u);
        Internacao in = internacao(inteiro(p, "idbam"), un);
        CcihCaso c = new CcihCaso();
        c.unidade = un;
        c.idbam = in.idbam();
        c.idpaciente = in.idpaciente();
        c.setor = limitar(texto(p, "setor") == null ? in.setor() : texto(p, "setor"), 120);
        c.leito = limitar(in.leito(), 80);
        c.sitio = CcihRules.codigo(CcihRules.SITIOS, texto(p, "sitio"), "Sitio da infeccao");
        c.criterio = CcihRules.codigo(CcihRules.CRITERIOS, texto(p, "criterio"), "Criterio");
        c.dataDiagnostico = data(texto(p, "dataDiagnostico"), "Data do diagnostico");
        if (c.dataDiagnostico.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Data do diagnostico no futuro.");
        }
        c.microrganismo = limitar(texto(p, "microrganismo"), 120);
        String perfil = texto(p, "perfilResistencia");
        c.perfilResistencia = perfil == null ? null : CcihRules.codigo(CcihRules.PERFIS_RESISTENCIA, perfil, "Perfil de resistencia");
        c.material = limitar(texto(p, "material"), 80);
        c.descricao = limitar(texto(p, "descricao"), 2000);
        if ("LABORATORIAL".equals(c.criterio) && c.microrganismo == null) {
            throw new IllegalArgumentException("Criterio laboratorial exige o microrganismo isolado.");
        }
        boolean confirmar = Boolean.TRUE.equals(p.get("confirmar"))
                || CcihRules.CASO_CONFIRMADO.equals(CcihRules.normalizar(texto(p, "status")));
        c.status = confirmar ? CcihRules.CASO_CONFIRMADO : CcihRules.CASO_SUSPEITO;
        LocalDateTime agora = LocalDateTime.now();
        c.notificadoPor = limitar(nome(u), 120);
        c.notificadoPorMatricula = u.matricula();
        c.notificadoEm = agora;
        if (confirmar) {
            c.avaliadoPor = c.notificadoPor;
            c.avaliadoPorMatricula = u.matricula();
            c.avaliadoEm = agora;
        }
        c.persist();
        log(un, "CCIH: caso de IRAS " + c.sitio + " " + c.status.toLowerCase() + " (id " + c.id + ") BAM " + c.idbam
                + " - por matricula " + u.matricula());
        return casoMap(c, Map.of());
    }

    private CcihCaso casoDaUnidade(Long id, String un) {
        CcihCaso c = id == null ? null : CcihCaso.findById(id);
        if (c == null || !c.unidade.equalsIgnoreCase(un)) {
            throw new IllegalArgumentException("Caso nao encontrado nesta unidade.");
        }
        return c;
    }

    @Transactional
    public Map<String, Object> confirmarCaso(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = unidade(u);
        CcihCaso c = casoDaUnidade(id, un);
        if (CcihRules.CASO_DESCARTADO.equals(c.status)) {
            throw new IllegalStateException("Caso descartado nao pode ser confirmado; notifique um novo caso.");
        }
        String micro = texto(p, "microrganismo");
        if (micro != null) c.microrganismo = limitar(micro, 120);
        String perfil = texto(p, "perfilResistencia");
        if (perfil != null) c.perfilResistencia = CcihRules.codigo(CcihRules.PERFIS_RESISTENCIA, perfil, "Perfil de resistencia");
        String material = texto(p, "material");
        if (material != null) c.material = limitar(material, 80);
        if ("LABORATORIAL".equals(c.criterio) && c.microrganismo == null) {
            throw new IllegalArgumentException("Criterio laboratorial exige o microrganismo isolado.");
        }
        c.status = CcihRules.CASO_CONFIRMADO;
        c.avaliadoPor = limitar(nome(u), 120);
        c.avaliadoPorMatricula = u.matricula();
        c.avaliadoEm = LocalDateTime.now();
        log(un, "CCIH: caso de IRAS confirmado (id " + c.id + ") BAM " + c.idbam + " - por matricula " + u.matricula());
        return casoMap(c, Map.of());
    }

    @Transactional
    public Map<String, Object> descartarCaso(Long id, String motivo, AuthenticatedUser u) {
        String un = unidade(u);
        if (motivo == null || motivo.isBlank()) {
            throw new IllegalArgumentException("Informe o motivo do descarte.");
        }
        CcihCaso c = casoDaUnidade(id, un);
        c.status = CcihRules.CASO_DESCARTADO;
        c.motivoDescarte = limitar(motivo.trim(), 500);
        c.avaliadoPor = limitar(nome(u), 120);
        c.avaliadoPorMatricula = u.matricula();
        c.avaliadoEm = LocalDateTime.now();
        log(un, "CCIH: caso de IRAS descartado (id " + c.id + ") BAM " + c.idbam + " - por matricula " + u.matricula());
        return casoMap(c, Map.of());
    }

    private static Map<String, Object> casoMap(CcihCaso c, Map<Integer, String> nomes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id);
        m.put("idbam", c.idbam);
        m.put("idpaciente", c.idpaciente);
        if (nomes != null) m.put("paciente", nomes.get(c.idpaciente));
        m.put("setor", c.setor);
        m.put("leito", c.leito);
        m.put("sitio", c.sitio);
        m.put("sitioRotulo", CcihRules.SITIOS.getOrDefault(c.sitio, c.sitio));
        m.put("criterio", c.criterio);
        m.put("dataDiagnostico", c.dataDiagnostico);
        m.put("microrganismo", c.microrganismo);
        m.put("perfilResistencia", c.perfilResistencia);
        m.put("perfilRotulo", c.perfilResistencia == null ? null
                : CcihRules.PERFIS_RESISTENCIA.getOrDefault(c.perfilResistencia, c.perfilResistencia));
        m.put("material", c.material);
        m.put("descricao", c.descricao);
        m.put("status", c.status);
        m.put("notificadoPor", c.notificadoPor);
        m.put("notificadoEm", c.notificadoEm);
        m.put("avaliadoPor", c.avaliadoPor);
        m.put("avaliadoEm", c.avaliadoEm);
        m.put("motivoDescarte", c.motivoDescarte);
        return m;
    }

    // ---------------------------------------------------------------- isolamentos

    public List<Map<String, Object>> listarIsolamentos(AuthenticatedUser u, boolean incluirEncerrados) {
        String un = unidade(u);
        List<CcihIsolamento> lista = incluirEncerrados
                ? CcihIsolamento.list("unidade = ?1 and (encerradoEm is null or encerradoEm >= ?2) order by iniciadoEm desc",
                        un, LocalDateTime.now().minusDays(90))
                : CcihIsolamento.list("unidade = ?1 and encerradoEm is null order by iniciadoEm desc", un);
        Set<Integer> ids = new HashSet<>();
        lista.forEach(i -> ids.add(i.idpaciente));
        Map<Integer, String> nomes = nomesPacientes(ids);
        log(un, "CCIH: consultou precaucoes (" + lista.size() + ") - por matricula " + u.matricula());
        return lista.stream().map(i -> isolamentoMap(i, nomes)).toList();
    }

    @Transactional
    public Map<String, Object> iniciarIsolamento(Map<String, Object> p, AuthenticatedUser u) {
        String un = unidade(u);
        Internacao in = internacao(inteiro(p, "idbam"), un);
        if (in.alta()) {
            throw new IllegalArgumentException("Paciente ja teve alta; isolamento so para internado.");
        }
        String tipo = CcihRules.codigo(CcihRules.ISOLAMENTOS, texto(p, "tipo"), "Tipo de precaucao");
        String motivo = texto(p, "motivo");
        if (motivo == null) {
            throw new IllegalArgumentException("Informe o motivo da precaucao.");
        }
        if (CcihIsolamento.count("idbam = ?1 and tipo = ?2 and encerradoEm is null", in.idbam(), tipo) > 0) {
            throw new IllegalStateException("Este paciente ja esta nessa precaucao.");
        }
        CcihIsolamento i = new CcihIsolamento();
        i.unidade = un;
        i.idbam = in.idbam();
        i.idpaciente = in.idpaciente();
        i.setor = limitar(in.setor(), 120);
        i.leito = limitar(in.leito(), 80);
        i.tipo = tipo;
        i.motivo = limitar(motivo, 500);
        i.microrganismo = limitar(texto(p, "microrganismo"), 120);
        i.iniciadoEm = LocalDateTime.now();
        i.iniciadoPor = limitar(nome(u), 120);
        i.iniciadoPorMatricula = u.matricula();
        i.persist();
        log(un, "CCIH: precaucao " + tipo + " iniciada (id " + i.id + ") BAM " + i.idbam + " - por matricula " + u.matricula());
        return isolamentoMap(i, Map.of());
    }

    @Transactional
    public Map<String, Object> encerrarIsolamento(Long id, String motivo, AuthenticatedUser u) {
        String un = unidade(u);
        if (motivo == null || motivo.isBlank()) {
            throw new IllegalArgumentException("Informe o motivo do encerramento.");
        }
        CcihIsolamento i = id == null ? null : CcihIsolamento.findById(id);
        if (i == null || !i.unidade.equalsIgnoreCase(un)) {
            throw new IllegalArgumentException("Precaucao nao encontrada nesta unidade.");
        }
        if (i.encerradoEm == null) {
            i.encerradoEm = LocalDateTime.now();
            i.encerradoPor = limitar(nome(u), 120);
            i.encerradoPorMatricula = u.matricula();
            i.motivoEncerramento = limitar(motivo.trim(), 500);
            log(un, "CCIH: precaucao " + i.tipo + " encerrada (id " + i.id + ") BAM " + i.idbam + " - por matricula " + u.matricula());
        }
        return isolamentoMap(i, Map.of());
    }

    private static Map<String, Object> isolamentoMap(CcihIsolamento i, Map<Integer, String> nomes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.id);
        m.put("idbam", i.idbam);
        m.put("idpaciente", i.idpaciente);
        if (nomes != null) m.put("paciente", nomes.get(i.idpaciente));
        m.put("setor", i.setor);
        m.put("leito", i.leito);
        m.put("tipo", i.tipo);
        m.put("tipoRotulo", CcihRules.ISOLAMENTOS.getOrDefault(i.tipo, i.tipo));
        m.put("motivo", i.motivo);
        m.put("microrganismo", i.microrganismo);
        m.put("iniciadoEm", i.iniciadoEm);
        m.put("iniciadoPor", i.iniciadoPor);
        m.put("dias", ChronoUnit.DAYS.between(i.iniciadoEm.toLocalDate(),
                (i.encerradoEm == null ? LocalDateTime.now() : i.encerradoEm).toLocalDate()) + 1);
        m.put("encerradoEm", i.encerradoEm);
        m.put("encerradoPor", i.encerradoPor);
        m.put("motivoEncerramento", i.motivoEncerramento);
        return m;
    }

    // ---------------------------------------------------------------- antimicrobianos restritos

    /** Isolamentos ativos e solicitacoes do BAM: para a prescricao e a enfermagem (nao exige pccih). */
    /** Identifica o paciente do BAM nos formularios da CCIH (so internacao da unidade logada). */
    public Map<String, Object> pacienteDoBam(Integer idbam, AuthenticatedUser u) {
        Internacao i = internacao(idbam, unidade(u));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("idbam", i.idbam());
        m.put("nome", i.nome());
        m.put("setor", i.setor());
        m.put("leito", i.leito());
        m.put("alta", i.alta());
        log(unidade(u), "CCIH: consultou o paciente do BAM " + idbam + " - por matricula " + u.matricula());
        return m;
    }

    public Map<String, Object> situacaoDoBam(Integer idbam, AuthenticatedUser u) {
        String un = unidade(u);
        if (idbam == null) throw new IllegalArgumentException("Informe o BAM.");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("isolamentos", CcihIsolamento.<CcihIsolamento>list(
                "unidade = ?1 and idbam = ?2 and encerradoEm is null order by iniciadoEm", un, idbam)
                .stream().map(i -> isolamentoMap(i, null)).toList());
        r.put("antimicrobianos", CcihAntimicrobiano.<CcihAntimicrobiano>list(
                "unidade = ?1 and idbam = ?2 order by solicitadoEm desc", un, idbam)
                .stream().map(a -> atmMap(a, null)).toList());
        log(un, "CCIH: consultou precaucoes e antimicrobianos do BAM " + idbam + " - por matricula " + u.matricula());
        return r;
    }

    @Transactional
    public Map<String, Object> solicitarAntimicrobiano(Map<String, Object> p, AuthenticatedUser u) {
        String un = unidade(u);
        Internacao in = internacao(inteiro(p, "idbam"), un);
        if (in.alta()) {
            throw new IllegalArgumentException("Paciente ja teve alta.");
        }
        String medicamento = texto(p, "medicamento");
        if (medicamento == null) throw new IllegalArgumentException("Informe o antimicrobiano.");
        String chave = CcihRules.normalizar(medicamento);
        LocalDate hoje = LocalDate.now();
        for (CcihAntimicrobiano a : CcihAntimicrobiano.<CcihAntimicrobiano>list(
                "idbam = ?1 and status in ?2", in.idbam(), List.of(CcihRules.ATM_PENDENTE, CcihRules.ATM_LIBERADO))) {
            boolean vigente = CcihRules.ATM_PENDENTE.equals(a.status)
                    || (a.liberadoAte != null && !a.liberadoAte.isBefore(hoje));
            if (vigente && CcihRules.normalizar(a.medicamento).equals(chave)) {
                Map<String, Object> existente = atmMap(a, null);
                existente.put("jaExistia", true);
                return existente;
            }
        }
        String justificativa = texto(p, "justificativa");
        if (justificativa == null || justificativa.length() < 15) {
            throw new IllegalArgumentException("Descreva a justificativa clinica (pelo menos 15 caracteres).");
        }
        CcihAntimicrobiano a = new CcihAntimicrobiano();
        a.unidade = un;
        a.idbam = in.idbam();
        a.idpaciente = in.idpaciente();
        a.setor = limitar(in.setor(), 120);
        a.leito = limitar(in.leito(), 80);
        a.medicamento = limitar(medicamento, 200);
        a.dose = limitar(texto(p, "dose"), 80);
        a.via = limitar(texto(p, "via"), 30);
        a.frequencia = limitar(texto(p, "frequencia"), 80);
        a.indicacao = CcihRules.codigo(CcihRules.INDICACOES, texto(p, "indicacao"), "Indicacao");
        a.culturaColhida = Boolean.TRUE.equals(p.get("culturaColhida"));
        a.justificativa = limitar(justificativa, 2000);
        a.diasSolicitados = CcihRules.diasValidos(inteiro(p, "diasSolicitados"), 30);
        a.status = CcihRules.ATM_PENDENTE;
        a.solicitadoPor = limitar(nome(u), 120);
        a.solicitadoPorMatricula = u.matricula();
        a.solicitadoEm = LocalDateTime.now();
        a.persist();
        log(un, "CCIH: solicitado antimicrobiano restrito " + limitar(a.medicamento, 60) + " (id " + a.id + ") BAM "
                + a.idbam + " - por matricula " + u.matricula());
        return atmMap(a, Map.of());
    }

    public List<Map<String, Object>> listarAntimicrobianos(AuthenticatedUser u, String status) {
        String un = unidade(u);
        List<CcihAntimicrobiano> lista;
        if (status == null || status.isBlank()) {
            lista = CcihAntimicrobiano.list("unidade = ?1 and solicitadoEm >= ?2 order by solicitadoEm desc",
                    un, LocalDateTime.now().minusDays(90));
        } else {
            lista = CcihAntimicrobiano.list("unidade = ?1 and status = ?2 order by solicitadoEm desc",
                    un, CcihRules.normalizar(status));
        }
        Set<Integer> ids = new HashSet<>();
        lista.forEach(a -> ids.add(a.idpaciente));
        Map<Integer, String> nomes = nomesPacientes(ids);
        log(un, "CCIH: consultou antimicrobianos restritos (" + lista.size() + ") - por matricula " + u.matricula());
        return lista.stream().map(a -> atmMap(a, nomes)).toList();
    }

    @Transactional
    public Map<String, Object> avaliarAntimicrobiano(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = unidade(u);
        CcihAntimicrobiano a = id == null ? null : CcihAntimicrobiano.findById(id);
        if (a == null || !a.unidade.equalsIgnoreCase(un)) {
            throw new IllegalArgumentException("Solicitacao nao encontrada nesta unidade.");
        }
        String decisao = CcihRules.normalizar(texto(p, "decisao"));
        String parecer = texto(p, "parecer");
        switch (decisao) {
            case CcihRules.ATM_LIBERADO -> {
                if (!CcihRules.ATM_PENDENTE.equals(a.status) && !CcihRules.ATM_LIBERADO.equals(a.status)) {
                    throw new IllegalStateException("So solicitacao pendente ou liberada pode ser (re)liberada.");
                }
                int dias = CcihRules.diasValidos(inteiro(p, "dias") == null ? a.diasSolicitados : inteiro(p, "dias"), 30);
                a.diasLiberados = dias;
                a.liberadoAte = CcihRules.liberadoAte(LocalDate.now(), dias);
            }
            case CcihRules.ATM_NEGADO -> {
                if (!CcihRules.ATM_PENDENTE.equals(a.status)) {
                    throw new IllegalStateException("So solicitacao pendente pode ser negada; a liberada se suspende.");
                }
                if (parecer == null) throw new IllegalArgumentException("Informe o parecer (motivo e sugestao).");
            }
            case CcihRules.ATM_SUSPENSO -> {
                if (!CcihRules.ATM_LIBERADO.equals(a.status)) {
                    throw new IllegalStateException("So antimicrobiano liberado pode ser suspenso.");
                }
                if (parecer == null) throw new IllegalArgumentException("Informe o parecer (ex.: descalonar conforme cultura).");
                a.liberadoAte = LocalDate.now();
            }
            default -> throw new IllegalArgumentException("Decisao invalida.");
        }
        a.status = decisao;
        a.parecer = limitar(parecer, 2000);
        a.avaliadoPor = limitar(nome(u), 120);
        a.avaliadoPorMatricula = u.matricula();
        a.avaliadoEm = LocalDateTime.now();
        log(un, "CCIH: antimicrobiano " + limitar(a.medicamento, 60) + " " + decisao.toLowerCase() + " (id " + a.id
                + ") BAM " + a.idbam + " - por matricula " + u.matricula());
        return atmMap(a, Map.of());
    }

    private static Map<String, Object> atmMap(CcihAntimicrobiano a, Map<Integer, String> nomes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id);
        m.put("idbam", a.idbam);
        m.put("idpaciente", a.idpaciente);
        if (nomes != null) m.put("paciente", nomes.get(a.idpaciente));
        m.put("setor", a.setor);
        m.put("leito", a.leito);
        m.put("medicamento", a.medicamento);
        m.put("dose", a.dose);
        m.put("via", a.via);
        m.put("frequencia", a.frequencia);
        m.put("indicacao", a.indicacao);
        m.put("indicacaoRotulo", CcihRules.INDICACOES.getOrDefault(a.indicacao, a.indicacao));
        m.put("culturaColhida", a.culturaColhida);
        m.put("justificativa", a.justificativa);
        m.put("diasSolicitados", a.diasSolicitados);
        m.put("status", a.status);
        m.put("solicitadoPor", a.solicitadoPor);
        m.put("solicitadoEm", a.solicitadoEm);
        m.put("diasLiberados", a.diasLiberados);
        m.put("liberadoAte", a.liberadoAte);
        m.put("vencido", CcihRules.ATM_LIBERADO.equals(a.status) && a.liberadoAte != null
                && a.liberadoAte.isBefore(LocalDate.now()));
        m.put("parecer", a.parecer);
        m.put("avaliadoPor", a.avaliadoPor);
        m.put("avaliadoEm", a.avaliadoEm);
        return m;
    }

    // ---------------------------------------------------------------- indicadores

    @SuppressWarnings("unchecked")
    public Map<String, Object> indicadores(String inicio, String fim, AuthenticatedUser u) {
        String un = unidade(u);
        LocalDate de = data(inicio, "Data inicial");
        LocalDate ate = data(fim, "Data final");
        // Valida o periodo e traz os dispositivos-dia (mesma contagem do painel de seguranca).
        Map<String, Object> disp = dispositivoService.indicadores(de.toString(), ate.toString(), u);
        log(un, "CCIH: consultou indicadores de IRAS " + de + " a " + ate + " - por matricula " + u.matricula());
        Map<String, Long> diasPorTipo = new HashMap<>();
        for (Map<String, Object> l : (List<Map<String, Object>>) disp.get("tipos")) {
            diasPorTipo.put(String.valueOf(l.get("tipo")), ((Number) l.get("dispositivosDia")).longValue());
        }

        List<CcihCaso> confirmados = CcihCaso.list(
                "unidade = ?1 and status = ?2 and dataDiagnostico between ?3 and ?4", un, CcihRules.CASO_CONFIRMADO, de, ate);

        Map<String, Long> porSitio = new LinkedHashMap<>();
        CcihRules.SITIOS.keySet().forEach(s -> porSitio.put(s, 0L));
        Map<String, Long> porSetor = new TreeMap<>();
        Map<String, Long> porMicro = new TreeMap<>();
        Map<String, Long> porPerfil = new LinkedHashMap<>();
        long multirresistentes = 0;
        for (CcihCaso c : confirmados) {
            porSitio.merge(c.sitio, 1L, Long::sum);
            porSetor.merge(c.setor == null || c.setor.isBlank() ? "Sem setor" : c.setor, 1L, Long::sum);
            if (c.microrganismo != null) porMicro.merge(CcihRules.normalizar(c.microrganismo), 1L, Long::sum);
            if (c.perfilResistencia != null) {
                porPerfil.merge(c.perfilResistencia, 1L, Long::sum);
                if (!"SENSIVEL".equals(c.perfilResistencia)) multirresistentes++;
            }
        }

        // Densidade de incidencia das IRAS associadas a dispositivo (ANVISA).
        List<Map<String, Object>> densidades = new ArrayList<>();
        densidades.add(densidade("IPCS", "IPCS associada a cateter central", porSitio.get("IPCSL") + porSitio.get("IPCSC"),
                somaDias(diasPorTipo, CcihRules.DISPOSITIVOS_DO_SITIO.get("IPCSL")), "cateter central-dia (CVC + PICC)"));
        densidades.add(densidade("PAV", CcihRules.SITIOS.get("PAV"), porSitio.get("PAV"),
                somaDias(diasPorTipo, CcihRules.DISPOSITIVOS_DO_SITIO.get("PAV")), "tubo orotraqueal-dia"));
        densidades.add(densidade("ITU_AC", CcihRules.SITIOS.get("ITU_AC"), porSitio.get("ITU_AC"),
                somaDias(diasPorTipo, CcihRules.DISPOSITIVOS_DO_SITIO.get("ITU_AC")), "sonda vesical-dia"));

        Map<String, Long> atmStatus = new LinkedHashMap<>();
        List.of(CcihRules.ATM_PENDENTE, CcihRules.ATM_LIBERADO, CcihRules.ATM_NEGADO, CcihRules.ATM_SUSPENSO)
                .forEach(s -> atmStatus.put(s, 0L));
        List<CcihAntimicrobiano> atms = CcihAntimicrobiano.list("unidade = ?1 and solicitadoEm >= ?2 and solicitadoEm < ?3",
                un, de.atStartOfDay(), ate.plusDays(1).atStartOfDay());
        atms.forEach(a -> atmStatus.merge(a.status, 1L, Long::sum));
        Map<String, Long> atmPorMedicamento = new TreeMap<>();
        atms.forEach(a -> atmPorMedicamento.merge(CcihRules.normalizar(a.medicamento), 1L, Long::sum));

        long isolamentos = CcihIsolamento.count("unidade = ?1 and iniciadoEm >= ?2 and iniciadoEm < ?3",
                un, de.atStartOfDay(), ate.plusDays(1).atStartOfDay());

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", un);
        r.put("inicio", de);
        r.put("fim", ate);
        r.put("casosConfirmados", confirmados.size());
        r.put("multirresistentes", multirresistentes);
        r.put("densidades", densidades);
        r.put("dispositivos", disp.get("tipos"));
        r.put("porSitio", rotular(porSitio, CcihRules.SITIOS));
        r.put("porSetor", porSetor);
        r.put("porMicrorganismo", porMicro);
        r.put("porPerfil", rotular(porPerfil, CcihRules.PERFIS_RESISTENCIA));
        r.put("antimicrobianosPorStatus", atmStatus);
        r.put("antimicrobianosPorMedicamento", atmPorMedicamento);
        r.put("isolamentosIniciados", isolamentos);
        return r;
    }

    private static long somaDias(Map<String, Long> diasPorTipo, List<String> tipos) {
        return tipos.stream().mapToLong(t -> diasPorTipo.getOrDefault(t, 0L)).sum();
    }

    private static Map<String, Object> densidade(String codigo, String rotulo, long casos, long dias, String denominador) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("codigo", codigo);
        m.put("rotulo", rotulo);
        m.put("casos", casos);
        m.put("dispositivosDia", dias);
        m.put("denominador", denominador);
        m.put("densidade", CcihRules.densidade(casos, dias));
        return m;
    }

    private static List<Map<String, Object>> rotular(Map<String, Long> contagem, Map<String, String> rotulos) {
        List<Map<String, Object>> lista = new ArrayList<>();
        contagem.forEach((k, v) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", k);
            m.put("rotulo", rotulos.getOrDefault(k, k));
            m.put("casos", v);
            lista.add(m);
        });
        return lista;
    }
}
