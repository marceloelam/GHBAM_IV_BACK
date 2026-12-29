package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
 * Investigacao de surto da CCIH (V318): o sistema aponta agrupamentos (casos de IRAS e
 * multirresistentes no mesmo setor em 14 dias), a CCIH abre a investigacao, vincula os casos,
 * registra as medidas de controle, a notificacao a vigilancia e conclui. Tudo na unidade da sessao.
 */
@ApplicationScoped
public class CcihSurtoService {

    private static final int DIAS_ALERTA = 30;
    private static final int DIAS_CANDIDATOS = 60;
    private static final int LIMITE_SURTOS = 200;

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

    private static String textoDe(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String limitar(String valor, int max) {
        if (valor == null) return null;
        return valor.length() > max ? valor.substring(0, max) : valor;
    }

    private static Long longo(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        try {
            return Long.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer inteiro(Object v) {
        Long l = longo(v);
        return l == null ? null : l.intValue();
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static LocalDate dataObrigatoria(String valor, String rotulo) {
        if (valor == null) throw new IllegalArgumentException("Informe " + rotulo + ".");
        LocalDate d;
        try {
            d = LocalDate.parse(valor.length() > 10 ? valor.substring(0, 10) : valor);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data inválida em " + rotulo + "; use aaaa-mm-dd.");
        }
        if (d.isAfter(LocalDate.now())) throw new IllegalArgumentException("A data em " + rotulo + " está no futuro.");
        if (d.isBefore(LocalDate.now().minusYears(5))) throw new IllegalArgumentException("A data em " + rotulo + " é muito antiga.");
        return d;
    }

    private static String textoMinimo(Map<String, Object> p, String chave, int minimo, int maximo, String rotulo) {
        String v = texto(p, chave);
        if (v == null || v.length() < minimo) {
            throw new IllegalArgumentException("Descreva " + rotulo + " (pelo menos " + minimo + " caracteres).");
        }
        return limitar(v, maximo);
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(limitar(evento, 250));
        logService.salvarLogAsync(log);
    }

    private void evento(CcihSurto s, String tipo, String medida, String descricao, AuthenticatedUser u) {
        CcihSurtoEvento e = new CcihSurtoEvento();
        e.surtoId = s.id;
        e.tipo = tipo;
        e.medida = medida;
        e.descricao = limitar(descricao, 2000);
        e.criadoEm = LocalDateTime.now();
        e.criadoPor = limitar(nome(u), 120);
        e.criadoPorMatricula = u.matricula();
        e.persist();
    }

    private CcihSurto surtoDaUnidade(Long id, String un) {
        CcihSurto s = id == null ? null : CcihSurto.findById(id);
        if (s == null || !un.equalsIgnoreCase(s.unidade)) throw new IllegalArgumentException("Investigação não encontrada nesta unidade.");
        return s;
    }

    private static void exigirAtivo(CcihSurto s) {
        if (!CcihSurtoRules.ativo(s.status)) throw new IllegalStateException("Esta investigação já foi concluída.");
    }

    public static Map<String, Object> catalogos() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("situacoes", CcihSurtoRules.SITUACOES);
        c.put("tipos", CcihSurtoRules.TIPOS_CASO);
        c.put("classificacoes", CcihSurtoRules.CLASSIFICACOES);
        c.put("medidas", CcihSurtoRules.MEDIDAS);
        c.put("perfis", CcihColonizacaoRules.PERFIS);
        return c;
    }

    /** Setor da internacao do BAM na unidade, ou ausente. */
    @SuppressWarnings("unchecked")
    private Map<Integer, String> setoresDosBams(Set<Integer> bams, String un) {
        Map<Integer, String> r = new HashMap<>();
        bams.remove(null);
        if (bams.isEmpty()) return r;
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT DISTINCT ON (n.nbam) n.nbam, s.setor FROM novointernado n
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam IN (:bams) AND n.unidade = :un
                ORDER BY n.nbam""").setParameter("bams", bams).setParameter("un", un).getResultList()) {
            if (l[1] != null) r.put(inteiro(l[0]), String.valueOf(l[1]).trim());
        }
        return r;
    }

    private String setorDoBam(Integer idbam, String un) {
        Set<Integer> bams = new HashSet<>();
        bams.add(idbam);
        return setoresDosBams(bams, un).get(idbam);
    }

    // ---------------------------------------------------------------- painel

    @Transactional
    public Map<String, Object> painel(AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        List<CcihSurto> surtos = CcihSurto.<CcihSurto>find("unidade = ?1 order by id desc", un).page(0, LIMITE_SURTOS).list();
        Map<Long, long[]> contagem = new HashMap<>();
        Map<Long, LocalDate[]> periodo = new HashMap<>();
        if (!surtos.isEmpty()) {
            List<Long> ids = surtos.stream().map(s -> s.id).toList();
            for (CcihSurtoCaso c : CcihSurtoCaso.<CcihSurtoCaso>list("surtoId in ?1 and removidoEm is null", ids)) {
                long[] n = contagem.computeIfAbsent(c.surtoId, k -> new long[2]);
                n[0]++;
                if ("CONFIRMADO".equals(c.classificacao)) n[1]++;
                LocalDate[] p = periodo.computeIfAbsent(c.surtoId, k -> new LocalDate[] { c.dataCaso, c.dataCaso });
                if (c.dataCaso.isBefore(p[0])) p[0] = c.dataCaso;
                if (c.dataCaso.isAfter(p[1])) p[1] = c.dataCaso;
            }
        }
        List<Map<String, Object>> lista = new ArrayList<>();
        for (CcihSurto s : surtos) {
            Map<String, Object> m = resumo(s);
            long[] n = contagem.getOrDefault(s.id, new long[2]);
            m.put("casos", n[0]);
            m.put("confirmados", n[1]);
            LocalDate[] p = periodo.get(s.id);
            m.put("primeiroCaso", p == null ? null : p[0]);
            m.put("ultimoCaso", p == null ? null : p[1]);
            lista.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("surtos", lista);
        r.put("alertas", alertas(un));
        r.put("ativos", surtos.stream().filter(s -> CcihSurtoRules.ativo(s.status)).count());
        r.put("catalogos", catalogos());
        log(un, "CCIH: consultou surtos (" + surtos.size() + ") - por matricula " + u.matricula());
        return r;
    }

    private static Map<String, Object> resumo(CcihSurto s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id);
        m.put("titulo", s.titulo);
        m.put("agente", s.agente);
        m.put("perfil", s.perfil);
        m.put("perfilSigla", s.perfil == null ? null : CcihColonizacaoRules.sigla(s.perfil));
        m.put("setores", s.setores);
        m.put("definicaoCaso", s.definicaoCaso);
        m.put("origem", s.origem);
        m.put("status", s.status);
        m.put("statusRotulo", CcihSurtoRules.SITUACOES.getOrDefault(s.status, s.status));
        m.put("abertoEm", s.abertoEm);
        m.put("abertoPor", s.abertoPor);
        m.put("concluidoEm", s.concluidoEm);
        m.put("conclusao", s.conclusao);
        m.put("notificadoEm", s.notificadoEm);
        m.put("notificadoOrgao", s.notificadoOrgao);
        m.put("notificadoProtocolo", s.notificadoProtocolo);
        m.put("casoUnico", CcihSurtoRules.casoUnico(s.perfil, s.agente));
        return m;
    }

    /**
     * Agrupamentos dos ultimos 30 dias ainda sem investigacao: casos de IRAS (regra do painel:
     * 2 do mesmo microrganismo ou 3 do mesmo sitio no setor em 14 dias) e multirresistentes
     * (2 do mesmo perfil no setor em 14 dias). Some quando os casos ja estao num surto ativo.
     */
    private List<Map<String, Object>> alertas(String un) {
        LocalDate desde = LocalDate.now().minusDays(DIAS_ALERTA);
        Set<Long> casosEmSurto = new HashSet<>();
        Set<Long> colonizacoesEmSurto = new HashSet<>();
        List<Long> ativos = CcihSurto.<CcihSurto>list("unidade = ?1 and status in ?2", un,
                List.of(CcihSurtoRules.EM_INVESTIGACAO, CcihSurtoRules.CONFIRMADO)).stream().map(s -> s.id).toList();
        if (!ativos.isEmpty()) {
            for (CcihSurtoCaso c : CcihSurtoCaso.<CcihSurtoCaso>list("surtoId in ?1 and removidoEm is null", ativos)) {
                if (c.ccihCasoId != null) casosEmSurto.add(c.ccihCasoId);
                if (c.ccihColonizacaoId != null) colonizacoesEmSurto.add(c.ccihColonizacaoId);
            }
        }
        List<Map<String, Object>> r = new ArrayList<>();

        List<CcihRules.CasoSurto> casos = CcihCaso.<CcihCaso>list(
                "unidade = ?1 and status <> ?2 and dataDiagnostico >= ?3", un, CcihRules.CASO_DESCARTADO, desde)
                .stream()
                .map(c -> new CcihRules.CasoSurto(c.id, c.setor, c.sitio, c.microrganismo, c.dataDiagnostico))
                .toList();
        for (Map<String, Object> a : CcihRules.alertasSurto(casos)) {
            @SuppressWarnings("unchecked") List<Long> ids = (List<Long>) a.get("ids");
            if (casosEmSurto.containsAll(ids)) continue;
            a.put("origem", "CASO");
            r.add(a);
        }

        List<CcihColonizacao> colonizacoes = CcihColonizacao.<CcihColonizacao>list(
                "unidade = ?1 and identificadoEm >= ?2", un, desde);
        Set<Integer> bams = new LinkedHashSet<>();
        colonizacoes.forEach(c -> bams.add(c.idbam));
        Map<Integer, String> setores = setoresDosBams(bams, un);
        Map<Long, String> perfilDe = new HashMap<>();
        List<CcihRules.CasoSurto> mr = new ArrayList<>();
        for (CcihColonizacao c : colonizacoes) {
            perfilDe.put(c.id, c.perfil);
            // O "microrganismo" do agrupamento e o perfil: 2 KPC no mesmo setor ja e sinal.
            mr.add(new CcihRules.CasoSurto(c.id, setores.get(c.idbam), "COLONIZACAO",
                    CcihColonizacaoRules.PERFIS.getOrDefault(c.perfil, c.perfil), c.identificadoEm));
        }
        for (Map<String, Object> a : CcihRules.alertasSurto(mr)) {
            if (!"MICRORGANISMO".equals(a.get("tipo"))) continue;
            @SuppressWarnings("unchecked") List<Long> ids = (List<Long>) a.get("ids");
            if (colonizacoesEmSurto.containsAll(ids)) continue;
            a.put("origem", "COLONIZACAO");
            a.put("perfil", perfilDe.get(ids.get(0)));
            r.add(a);
        }
        return r;
    }

    // ---------------------------------------------------------------- abrir e detalhe

    @Transactional
    public Map<String, Object> abrir(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String titulo = textoMinimo(p, "titulo", CcihSurtoRules.MIN_TITULO, 160, "o título");
        String agente = textoMinimo(p, "agente", 3, 120, "o agente (microrganismo ou síndrome)");
        String perfil = texto(p, "perfil") == null ? null
                : CcihRules.codigo(CcihColonizacaoRules.PERFIS, texto(p, "perfil"), "Perfil de resistência");
        String definicao = textoMinimo(p, "definicaoCaso", CcihSurtoRules.MIN_DEFINICAO, 1000,
                "a definição de caso (quem, onde e desde quando)");
        List<Long> casoIds = ids(p.get("casoIds"));
        List<Long> colonizacaoIds = ids(p.get("colonizacaoIds"));

        CcihSurto s = new CcihSurto();
        s.unidade = un;
        s.titulo = titulo;
        s.agente = agente;
        s.perfil = perfil;
        s.setores = limitar(texto(p, "setores"), 300);
        s.definicaoCaso = definicao;
        s.origem = casoIds.isEmpty() && colonizacaoIds.isEmpty() ? "MANUAL" : "ALERTA";
        s.status = CcihSurtoRules.EM_INVESTIGACAO;
        s.abertoEm = LocalDateTime.now();
        s.abertoPor = limitar(nome(u), 120);
        s.abertoPorMatricula = u.matricula();
        s.persist();
        evento(s, "ABERTURA", null, "Investigação aberta: " + titulo + ". Definição de caso: " + definicao, u);
        int vinculados = 0;
        for (Long id : casoIds) vinculados += vincularCaso(s, id, un, u) ? 1 : 0;
        for (Long id : colonizacaoIds) vinculados += vincularColonizacao(s, id, un, u) ? 1 : 0;
        log(un, "CCIH: abriu investigacao de surto " + s.id + " (" + agente + ", " + vinculados
                + " casos) - por matricula " + u.matricula());
        Map<String, Object> r = resumo(s);
        r.put("vinculados", vinculados);
        return r;
    }

    private static List<Long> ids(Object v) {
        List<Long> r = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                Long id = longo(o);
                if (id != null && id > 0 && !r.contains(id)) r.add(id);
            }
        }
        if (r.size() > 100) throw new IllegalArgumentException("Casos demais de uma vez.");
        return r;
    }

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> detalhe(Long id, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        List<CcihSurtoCaso> vinculos = CcihSurtoCaso.list("surtoId = ?1 order by dataCaso, id", s.id);
        Set<Integer> pacientes = new HashSet<>();
        vinculos.forEach(c -> pacientes.add(c.idpaciente));
        Map<Integer, Object[]> dados = new HashMap<>();
        pacientes.remove(null);
        if (!pacientes.isEmpty()) {
            for (Object[] l : (List<Object[]>) em.createNativeQuery(
                    "SELECT idpaciente, nome, prontuario FROM pacientes WHERE idpaciente IN (:ids)")
                    .setParameter("ids", pacientes).getResultList()) {
                dados.put(inteiro(l[0]), l);
            }
        }
        List<Map<String, Object>> casos = new ArrayList<>();
        List<Map<String, Object>> removidos = new ArrayList<>();
        List<LocalDate> datas = new ArrayList<>();
        long confirmados = 0;
        for (CcihSurtoCaso c : vinculos) {
            Object[] d = dados.get(c.idpaciente);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id);
            m.put("idbam", c.idbam);
            m.put("idpaciente", c.idpaciente);
            m.put("paciente", d == null ? null : d[1]);
            m.put("prontuario", d == null ? null : d[2]);
            m.put("tipo", c.tipo);
            m.put("tipoRotulo", CcihSurtoRules.TIPOS_CASO.getOrDefault(c.tipo, c.tipo));
            m.put("classificacao", c.classificacao);
            m.put("classificacaoRotulo", CcihSurtoRules.CLASSIFICACOES.getOrDefault(c.classificacao, c.classificacao));
            m.put("dataCaso", c.dataCaso);
            m.put("setor", c.setor);
            m.put("microrganismo", c.microrganismo);
            m.put("material", c.material);
            m.put("vinculadoPor", c.vinculadoPor);
            m.put("vinculadoEm", c.vinculadoEm);
            if (c.removidoEm == null) {
                casos.add(m);
                datas.add(c.dataCaso);
                if ("CONFIRMADO".equals(c.classificacao)) confirmados++;
            } else {
                m.put("removidoEm", c.removidoEm);
                m.put("motivoRemocao", c.motivoRemocao);
                removidos.add(m);
            }
        }
        List<Map<String, Object>> eventos = new ArrayList<>();
        for (CcihSurtoEvento e : CcihSurtoEvento.<CcihSurtoEvento>list("surtoId = ?1 order by id", s.id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id);
            m.put("tipo", e.tipo);
            m.put("medida", e.medida);
            m.put("medidaRotulo", e.medida == null ? null : CcihSurtoRules.MEDIDAS.getOrDefault(e.medida, e.medida));
            m.put("descricao", e.descricao);
            m.put("criadoEm", e.criadoEm);
            m.put("criadoPor", e.criadoPor);
            eventos.add(m);
        }
        Map<String, Object> r = resumo(s);
        r.put("casos", casos);
        r.put("removidos", removidos);
        r.put("confirmados", confirmados);
        r.put("eventos", eventos);
        r.put("curva", CcihSurtoRules.curva(datas));
        r.put("candidatos", CcihSurtoRules.ativo(s.status) ? candidatos(s, un, vinculos) : List.of());
        r.put("catalogos", catalogos());
        log(un, "CCIH: consultou investigacao de surto " + s.id + " - por matricula " + u.matricula());
        return r;
    }

    /**
     * Casos de IRAS e multirresistentes da unidade nos ultimos 60 dias que combinam com o agente
     * (ou o perfil) e ainda nao estao no surto: a CCIH confere e vincula com um clique.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> candidatos(CcihSurto s, String un, List<CcihSurtoCaso> vinculos) {
        LocalDate desde = LocalDate.now().minusDays(DIAS_CANDIDATOS);
        Set<Integer> jaNoSurto = new HashSet<>();
        Set<Long> casosNoSurto = new HashSet<>();
        Set<Long> colonizacoesNoSurto = new HashSet<>();
        for (CcihSurtoCaso c : vinculos) {
            if (c.removidoEm != null) continue;
            jaNoSurto.add(c.idpaciente);
            if (c.ccihCasoId != null) casosNoSurto.add(c.ccihCasoId);
            if (c.ccihColonizacaoId != null) colonizacoesNoSurto.add(c.ccihColonizacaoId);
        }
        String agente = CcihRules.normalizar(s.agente);
        List<Map<String, Object>> r = new ArrayList<>();
        Set<Integer> pacientes = new HashSet<>();
        for (CcihCaso c : CcihCaso.<CcihCaso>list("unidade = ?1 and status <> ?2 and dataDiagnostico >= ?3 order by dataDiagnostico desc",
                un, CcihRules.CASO_DESCARTADO, desde)) {
            if (casosNoSurto.contains(c.id) || jaNoSurto.contains(c.idpaciente)) continue;
            String micro = CcihRules.normalizar(c.microrganismo);
            String sitio = CcihRules.normalizar(CcihRules.SITIOS.getOrDefault(c.sitio, c.sitio));
            boolean combina = (!micro.isEmpty() && (micro.contains(agente) || agente.contains(micro)))
                    || (!sitio.isEmpty() && agente.contains(sitio))
                    || (s.perfil != null && s.perfil.equals(c.perfilResistencia));
            if (!combina) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("origem", "CASO");
            m.put("refId", c.id);
            m.put("idbam", c.idbam);
            m.put("idpaciente", c.idpaciente);
            m.put("data", c.dataDiagnostico);
            m.put("setor", c.setor);
            m.put("descricao", CcihRules.SITIOS.getOrDefault(c.sitio, c.sitio)
                    + (c.microrganismo == null ? "" : " · " + c.microrganismo));
            r.add(m);
            pacientes.add(c.idpaciente);
        }
        List<CcihColonizacao> colonizacoes = CcihColonizacao.<CcihColonizacao>list(
                "unidade = ?1 and identificadoEm >= ?2 order by identificadoEm desc", un, desde);
        Set<Integer> bams = new LinkedHashSet<>();
        colonizacoes.forEach(c -> bams.add(c.idbam));
        Map<Integer, String> setores = setoresDosBams(bams, un);
        for (CcihColonizacao c : colonizacoes) {
            if (colonizacoesNoSurto.contains(c.id) || jaNoSurto.contains(c.idpaciente)) continue;
            String micro = CcihRules.normalizar(c.microrganismo);
            String rotulo = CcihRules.normalizar(CcihColonizacaoRules.PERFIS.getOrDefault(c.perfil, c.perfil));
            String sigla = CcihRules.normalizar(CcihColonizacaoRules.sigla(c.perfil));
            boolean combina = (s.perfil != null && s.perfil.equals(c.perfil))
                    || (!micro.isEmpty() && (micro.contains(agente) || agente.contains(micro)))
                    || (!sigla.isEmpty() && agente.contains(sigla))
                    || rotulo.contains(agente);
            if (!combina) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("origem", "COLONIZACAO");
            m.put("refId", c.id);
            m.put("idbam", c.idbam);
            m.put("idpaciente", c.idpaciente);
            m.put("data", c.identificadoEm);
            m.put("setor", setores.get(c.idbam));
            m.put("descricao", "Multirresistente " + CcihColonizacaoRules.sigla(c.perfil)
                    + (c.microrganismo == null ? "" : " · " + c.microrganismo)
                    + (c.material == null ? "" : " (" + c.material + ")"));
            r.add(m);
            pacientes.add(c.idpaciente);
        }
        pacientes.remove(null);
        if (!pacientes.isEmpty()) {
            Map<Integer, String> nomes = new HashMap<>();
            for (Object[] l : (List<Object[]>) em.createNativeQuery("SELECT idpaciente, nome FROM pacientes WHERE idpaciente IN (:ids)")
                    .setParameter("ids", pacientes).getResultList()) {
                nomes.put(inteiro(l[0]), textoDe(l[1]));
            }
            r.forEach(m -> m.put("paciente", nomes.get(m.get("idpaciente"))));
        }
        return r.size() > 50 ? new ArrayList<>(r.subList(0, 50)) : r;
    }

    // ---------------------------------------------------------------- casos

    private boolean jaVinculado(CcihSurto s, Integer idpaciente) {
        return idpaciente != null && CcihSurtoCaso.count("surtoId = ?1 and idpaciente = ?2 and removidoEm is null", s.id, idpaciente) > 0;
    }

    private CcihSurtoCaso novoVinculo(CcihSurto s, AuthenticatedUser u) {
        CcihSurtoCaso c = new CcihSurtoCaso();
        c.surtoId = s.id;
        c.vinculadoEm = LocalDateTime.now();
        c.vinculadoPor = limitar(nome(u), 120);
        c.vinculadoPorMatricula = u.matricula();
        return c;
    }

    private boolean vincularCaso(CcihSurto s, Long casoId, String un, AuthenticatedUser u) {
        CcihCaso caso = CcihCaso.findById(casoId);
        if (caso == null || !un.equalsIgnoreCase(caso.unidade)) {
            throw new IllegalArgumentException("Caso de IRAS " + casoId + " não encontrado nesta unidade.");
        }
        if (CcihRules.CASO_DESCARTADO.equals(caso.status)) throw new IllegalArgumentException("Caso descartado não pode ser vinculado ao surto.");
        if (jaVinculado(s, caso.idpaciente)) return false;
        CcihSurtoCaso c = novoVinculo(s, u);
        c.idbam = caso.idbam;
        c.idpaciente = caso.idpaciente;
        c.tipo = "INFECCAO";
        c.classificacao = CcihRules.CASO_CONFIRMADO.equals(caso.status) ? "CONFIRMADO" : "PROVAVEL";
        c.dataCaso = caso.dataDiagnostico;
        c.setor = limitar(caso.setor, 120);
        c.microrganismo = limitar(caso.microrganismo, 120);
        c.material = limitar(caso.material, 120);
        c.ccihCasoId = caso.id;
        c.persist();
        evento(s, "CASO", null, "Vinculado o caso de IRAS do BAM " + caso.idbam + " (" + c.dataCaso + ").", u);
        return true;
    }

    private boolean vincularColonizacao(CcihSurto s, Long colonizacaoId, String un, AuthenticatedUser u) {
        CcihColonizacao col = CcihColonizacao.findById(colonizacaoId);
        if (col == null || !un.equalsIgnoreCase(col.unidade)) {
            throw new IllegalArgumentException("Marcação de multirresistente " + colonizacaoId + " não encontrada nesta unidade.");
        }
        if (jaVinculado(s, col.idpaciente)) return false;
        CcihSurtoCaso c = novoVinculo(s, u);
        c.idbam = col.idbam;
        c.idpaciente = col.idpaciente;
        c.tipo = "COLONIZACAO";
        c.classificacao = "CONFIRMADO";
        c.dataCaso = col.identificadoEm;
        c.setor = limitar(setorDoBam(col.idbam, un), 120);
        c.microrganismo = limitar(col.microrganismo == null
                ? CcihColonizacaoRules.PERFIS.getOrDefault(col.perfil, col.perfil) : col.microrganismo, 120);
        c.material = limitar(col.material, 120);
        c.ccihColonizacaoId = col.id;
        c.persist();
        evento(s, "CASO", null, "Vinculado o multirresistente " + CcihColonizacaoRules.sigla(col.perfil)
                + " do BAM " + col.idbam + " (" + c.dataCaso + ").", u);
        return true;
    }

    @Transactional
    public Map<String, Object> vincular(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        exigirAtivo(s);
        Long casoId = longo(texto(p, "casoId"));
        Long colonizacaoId = longo(texto(p, "colonizacaoId"));
        boolean novo;
        if (casoId != null) {
            novo = vincularCaso(s, casoId, un, u);
        } else if (colonizacaoId != null) {
            novo = vincularColonizacao(s, colonizacaoId, un, u);
        } else {
            novo = vincularManual(s, p, un, u);
        }
        if (!novo) throw new IllegalStateException("O paciente já está nesta investigação.");
        log(un, "CCIH: vinculou caso ao surto " + s.id + " - por matricula " + u.matricula());
        return Map.of("ok", true);
    }

    /** Caso que nao esta no modulo (ex.: contato com swab positivo, cultura de outro servico). */
    private boolean vincularManual(CcihSurto s, Map<String, Object> p, String un, AuthenticatedUser u) {
        Integer idbam = inteiro(texto(p, "idbam"));
        if (idbam == null || idbam <= 0) throw new IllegalArgumentException("Informe o BAM do paciente.");
        List<?> bam = em.createNativeQuery("SELECT b.paciente_idpaciente FROM bam b WHERE b.idbam = :bam AND b.unidade = :un")
                .setParameter("bam", idbam).setParameter("un", un).setMaxResults(1).getResultList();
        if (bam.isEmpty() || bam.get(0) == null) throw new IllegalArgumentException("BAM " + idbam + " não encontrado nesta unidade.");
        Integer idpaciente = inteiro(bam.get(0));
        String tipo = CcihRules.codigo(CcihSurtoRules.TIPOS_CASO, texto(p, "tipo"), "Tipo de caso");
        String classificacao = CcihRules.codigo(CcihSurtoRules.CLASSIFICACOES, texto(p, "classificacao"), "Classificação");
        LocalDate data = dataObrigatoria(texto(p, "dataCaso"), "a data do caso (cultura ou diagnóstico)");
        if (jaVinculado(s, idpaciente)) return false;
        CcihSurtoCaso c = novoVinculo(s, u);
        c.idbam = idbam;
        c.idpaciente = idpaciente;
        c.tipo = tipo;
        c.classificacao = classificacao;
        c.dataCaso = data;
        c.setor = limitar(setorDoBam(idbam, un), 120);
        c.microrganismo = limitar(texto(p, "microrganismo"), 120);
        c.material = limitar(texto(p, "material"), 120);
        c.persist();
        evento(s, "CASO", null, "Vinculado o paciente do BAM " + idbam + " (" + data + ", "
                + CcihSurtoRules.TIPOS_CASO.get(tipo).toLowerCase() + ").", u);
        return true;
    }

    private CcihSurtoCaso vinculoDoSurto(CcihSurto s, Long vinculoId) {
        CcihSurtoCaso c = vinculoId == null ? null : CcihSurtoCaso.findById(vinculoId);
        if (c == null || !s.id.equals(c.surtoId) || c.removidoEm != null) throw new IllegalArgumentException("Caso não encontrado nesta investigação.");
        return c;
    }

    @Transactional
    public Map<String, Object> removerCaso(Long id, Long vinculoId, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        exigirAtivo(s);
        String motivo = textoMinimo(p, "motivo", CcihSurtoRules.MIN_TEXTO, 500, "o motivo da retirada");
        CcihSurtoCaso c = vinculoDoSurto(s, vinculoId);
        c.removidoEm = LocalDateTime.now();
        c.removidoPorMatricula = u.matricula();
        c.motivoRemocao = motivo;
        evento(s, "REMOCAO", null, "Retirado o paciente do BAM " + c.idbam + ": " + motivo, u);
        log(un, "CCIH: retirou caso " + c.id + " do surto " + s.id + " - por matricula " + u.matricula());
        return Map.of("ok", true);
    }

    @Transactional
    public Map<String, Object> classificar(Long id, Long vinculoId, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        exigirAtivo(s);
        String classificacao = CcihRules.codigo(CcihSurtoRules.CLASSIFICACOES, texto(p, "classificacao"), "Classificação");
        CcihSurtoCaso c = vinculoDoSurto(s, vinculoId);
        if (classificacao.equals(c.classificacao)) return Map.of("ok", true);
        c.classificacao = classificacao;
        evento(s, "CLASSIFICACAO", null, "Paciente do BAM " + c.idbam + " passou a "
                + CcihSurtoRules.CLASSIFICACOES.get(classificacao).toLowerCase() + ".", u);
        log(un, "CCIH: reclassificou caso " + c.id + " do surto " + s.id + " - por matricula " + u.matricula());
        return Map.of("ok", true);
    }

    // ---------------------------------------------------------------- medidas, notificacao e situacao

    @Transactional
    public Map<String, Object> medida(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        exigirAtivo(s);
        String medida = CcihRules.codigo(CcihSurtoRules.MEDIDAS, texto(p, "medida"), "Medida");
        String descricao;
        if ("OUTRA".equals(medida) || texto(p, "descricao") != null) {
            descricao = textoMinimo(p, "descricao", CcihSurtoRules.MIN_TEXTO, 2000, "a medida adotada");
        } else {
            descricao = CcihSurtoRules.MEDIDAS.get(medida);
        }
        evento(s, "MEDIDA", medida, descricao, u);
        log(un, "CCIH: registrou medida " + medida + " no surto " + s.id + " - por matricula " + u.matricula());
        return Map.of("ok", true);
    }

    @Transactional
    public Map<String, Object> notificacao(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        if (CcihSurtoRules.DESCARTADO.equals(s.status)) throw new IllegalStateException("Investigação descartada não é notificada.");
        LocalDate data = dataObrigatoria(texto(p, "notificadoEm"), "a data da notificação");
        if (data.isBefore(s.abertoEm.toLocalDate().minusDays(30))) {
            throw new IllegalArgumentException("A notificação é anterior à abertura da investigação.");
        }
        String orgao = textoMinimo(p, "orgao", 3, 120, "o órgão notificado (ex.: CECIH estadual, ANVISA)");
        s.notificadoEm = data;
        s.notificadoOrgao = orgao;
        s.notificadoProtocolo = limitar(texto(p, "protocolo"), 80);
        evento(s, "NOTIFICACAO", null, "Notificado a " + orgao + " em " + data
                + (s.notificadoProtocolo == null ? "" : " (protocolo " + s.notificadoProtocolo + ")") + ".", u);
        log(un, "CCIH: registrou notificacao do surto " + s.id + " - por matricula " + u.matricula());
        return resumo(s);
    }

    @Transactional
    public Map<String, Object> situacao(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihSurto s = surtoDaUnidade(id, un);
        String novo = CcihRules.normalizar(texto(p, "status")).replace(' ', '_');
        String justificativa = texto(p, "justificativa");
        long confirmados = CcihSurtoCaso.count("surtoId = ?1 and removidoEm is null and classificacao = ?2", s.id, "CONFIRMADO");
        String erro = CcihSurtoRules.validarSituacao(s.status, novo, justificativa, confirmados,
                CcihSurtoRules.casoUnico(s.perfil, s.agente));
        if (erro != null) throw new IllegalStateException(erro);
        String anterior = s.status;
        s.status = novo;
        if (!CcihSurtoRules.ativo(novo)) {
            s.concluidoEm = LocalDateTime.now();
            s.conclusao = limitar(justificativa, 1000);
        }
        evento(s, novo, null, CcihSurtoRules.SITUACOES.get(novo) + ": " + justificativa, u);
        log(un, "CCIH: surto " + s.id + " de " + anterior + " para " + novo + " - por matricula " + u.matricula());
        return resumo(s);
    }
}
