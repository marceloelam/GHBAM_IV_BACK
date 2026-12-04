package br.com.iv.controller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.logging.Logger;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.LogService;
import br.com.iv.service.RegrasCoordenacaoSetor;
import br.com.iv.util.UsuarioConectado;
import br.com.iv.util.UsuariosConectadosUtil;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Aviso geral: modal central que cada usuário logado da UNIDADE DA SESSÃO fecha com "Entendido".
 * - Administração (kadm): todos, categorias profissionais, setores (grupos do menu) ou pessoas logadas.
 * - Coordenador de setor: só a equipe dos setores que coordena (setor inteiro ou pessoas logadas da equipe).
 * - Aviso individual (só pessoas): quem recebe pode responder; a resposta vira aviso individual para quem enviou.
 * Unidade sempre do token, nunca do navegador. Ciência gravada por matrícula; envio e cancelamento vão para o log.
 * RBAC: "aviso-geral" (kadm, pcoordenadorsetor); "aviso-geral/meus" liberado a qualquer autenticado.
 */
@Path("aviso-geral")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class AvisoGeralResource {
    private static final Logger LOG = Logger.getLogger(AvisoGeralResource.class);
    private static final java.time.format.DateTimeFormatter HORA_LOG = java.time.format.DateTimeFormatter.ofPattern("HH:mm");

    static final String TODOS = "TODOS";
    static final String CATEGORIA = "CATEGORIA:";
    static final String SETOR = "SETOR:";
    static final String PESSOA = "PESSOA:";
    static final Set<Integer> VALIDADES_HORAS = Set.of(1, 4, 12, 24, 72, 168);
    static final int VALIDADE_RESPOSTA_HORAS = 72;

    /** Categorias profissionais (chave de permissão da sessão -> rótulo). */
    static final Map<String, String> CATEGORIAS = categorias();

    private static Map<String, String> categorias() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("kmedico", "Médicos");
        m.put("kenfermagem", "Enfermeiros");
        m.put("ktcenfermagem", "Técnicos de enfermagem");
        m.put("kdentista", "Dentistas");
        m.put("kfisioterapia", "Fisioterapeutas");
        m.put("knutricao", "Nutricionistas");
        m.put("kpsicologia", "Psicólogos");
        m.put("kassistencia", "Assistentes sociais");
        m.put("kfonoaudiologia", "Fonoaudiólogos");
        return m;
    }

    @Inject EntityManager em;
    @Inject SecurityPermissionService securityPermissionService;
    @Inject LogService logService;
    @Context ContainerRequestContext requestContext;

    private record Sessao(String unidade, String matricula, String nome, boolean administrador, AuthenticatedUser usuario) {}

    private Sessao sessao() {
        AuthenticatedUser u = securityPermissionService.resolve(requestContext);
        if (u == null || texto(u.matricula()).isBlank()) return null;
        String unidade = texto(securityPermissionService.unidadeDaSessao(requestContext));
        if (unidade.isBlank()) unidade = texto(u.unidade());
        unidade = unidade.split(":")[0].trim();
        if (unidade.isBlank()) return null;
        return new Sessao(unidade, u.matricula(), texto(u.nome()), u.hasPermission("kadm"), u);
    }

    private static String texto(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String corta(String v, int max) {
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static Response erro(Response.Status status, String mensagem) {
        return Response.status(status).entity(Map.of("erro", mensagem)).build();
    }

    /** Aviso individual: todos os destinos são pessoas. */
    static boolean individual(String[] destinos) {
        return destinos.length > 0 && Arrays.stream(destinos).allMatch(d -> d.startsWith(PESSOA));
    }

    // ---------------------------------------------------------------- equipes (setor_coordenacao)

    private boolean tabelaCoordenacao() {
        try {
            return Boolean.TRUE.equals(em.createNativeQuery("SELECT to_regclass('setor_coordenacao') IS NOT NULL").getSingleResult());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Setores da unidade em que a matrícula está (somenteCoordenador: só onde é coordenador). */
    @SuppressWarnings("unchecked")
    private Set<String> setoresDe(String unidade, String matricula, boolean somenteCoordenador) {
        if (!tabelaCoordenacao()) return Set.of();
        List<Object> rows = em.createNativeQuery("SELECT DISTINCT setor FROM setor_coordenacao"
                + " WHERE unidade = :u AND upper(matricula) = upper(:m) AND removido_em IS NULL"
                + (somenteCoordenador ? " AND papel = '" + RegrasCoordenacaoSetor.COORDENADOR + "'" : ""))
                .setParameter("u", unidade).setParameter("m", matricula).getResultList();
        Set<String> out = new LinkedHashSet<>();
        rows.forEach(r -> out.add(texto(r)));
        return out;
    }

    /** Matrículas (maiúsculas) das equipes dos setores informados, na unidade. */
    @SuppressWarnings("unchecked")
    private Set<String> equipeDos(String unidade, Set<String> setores) {
        if (setores.isEmpty() || !tabelaCoordenacao()) return Set.of();
        List<Object> rows = em.createNativeQuery(
                "SELECT DISTINCT upper(matricula) FROM setor_coordenacao WHERE unidade = :u AND setor IN (:s) AND removido_em IS NULL")
                .setParameter("u", unidade).setParameter("s", setores).getResultList();
        Set<String> out = new LinkedHashSet<>();
        rows.forEach(r -> out.add(texto(r)));
        return out;
    }

    /** Pessoas logadas agora na unidade (heartbeat), menos a própria sessão. Coordenador: só da equipe. */
    private List<Map<String, Object>> logados(Sessao s, Set<String> somenteMatriculas) {
        Map<String, Map<String, Object>> porMatricula = new LinkedHashMap<>();
        for (UsuarioConectado u : UsuariosConectadosUtil.listarUsuarios(s.unidade())) {
            String m = texto(u.getMatricula());
            if (m.isBlank() || m.equalsIgnoreCase(s.matricula())) continue;
            if (somenteMatriculas != null && !somenteMatriculas.contains(m.toUpperCase())) continue;
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("valor", PESSOA + m);
            p.put("matricula", m);
            p.put("rotulo", texto(u.getNome()).isBlank() ? "Matrícula " + m : texto(u.getNome()));
            p.put("cargo", texto(u.getCargo()));
            porMatricula.putIfAbsent(m.toUpperCase(), p);
        }
        List<Map<String, Object>> out = new ArrayList<>(porMatricula.values());
        out.sort(Comparator.comparing(p -> String.valueOf(p.get("rotulo"))));
        return out;
    }

    private record Permitidos(Set<String> destinos, Set<String> setoresCoordenados, Set<String> equipe) {}

    /** Destinos que a sessão pode usar. null = sem direito de enviar. */
    private Permitidos permitidos(Sessao s) {
        Set<String> destinos = new LinkedHashSet<>();
        if (s.administrador()) {
            destinos.add(TODOS);
            CATEGORIAS.keySet().forEach(k -> destinos.add(CATEGORIA + k));
            RegrasCoordenacaoSetor.gruposDoMenu().forEach(g -> destinos.add(SETOR + g));
            logados(s, null).forEach(p -> destinos.add(String.valueOf(p.get("valor"))));
            return new Permitidos(destinos, Set.of(), null);
        }
        Set<String> coordena = setoresDe(s.unidade(), s.matricula(), true);
        if (coordena.isEmpty()) return null;
        Set<String> equipe = equipeDos(s.unidade(), coordena);
        coordena.forEach(g -> destinos.add(SETOR + g));
        logados(s, equipe).forEach(p -> destinos.add(String.valueOf(p.get("valor"))));
        return new Permitidos(destinos, coordena, equipe);
    }

    // ---------------------------------------------------------------- envio (administração / coordenação)

    /** Opções de destino da sessão: categorias, setores e pessoas logadas. */
    @GET
    @Path("opcoes")
    @Transactional
    public Response opcoes() {
        Sessao s = sessao();
        if (s == null) return erro(Response.Status.UNAUTHORIZED, "Unidade ou profissional não identificados na sessão.");
        Permitidos p = permitidos(s);
        if (p == null) return erro(Response.Status.FORBIDDEN, "Só a administração e os coordenadores de setor enviam avisos.");
        List<Map<String, Object>> categorias = new ArrayList<>();
        List<Map<String, Object>> setores = new ArrayList<>();
        if (s.administrador()) {
            CATEGORIAS.forEach((k, r) -> categorias.add(Map.of("valor", CATEGORIA + k, "rotulo", r)));
            RegrasCoordenacaoSetor.gruposDoMenu().forEach(g -> setores.add(Map.of("valor", SETOR + g, "rotulo", g)));
        } else {
            p.setoresCoordenados().forEach(g -> setores.add(Map.of("valor", SETOR + g, "rotulo", g)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unidade", s.unidade());
        out.put("administrador", s.administrador());
        out.put("categorias", categorias);
        out.put("setores", setores);
        out.put("pessoas", logados(s, s.administrador() ? null : p.equipe()));
        out.put("validades", VALIDADES_HORAS.stream().sorted().toList());
        return Response.ok(out).build();
    }

    /** Corpo: titulo, mensagem, destinos [..], validadeHoras. */
    @POST
    @Transactional
    public Response enviar(Map<String, Object> dto) {
        Sessao s = sessao();
        if (s == null) return erro(Response.Status.UNAUTHORIZED, "Unidade ou profissional não identificados na sessão.");
        Permitidos p = permitidos(s);
        if (p == null) return erro(Response.Status.FORBIDDEN, "Só a administração e os coordenadores de setor enviam avisos.");
        String titulo = texto(dto == null ? null : dto.get("titulo"));
        String mensagem = texto(dto == null ? null : dto.get("mensagem"));
        if (titulo.length() < 3 || titulo.length() > 120) return erro(Response.Status.BAD_REQUEST, "Informe o título (3 a 120 caracteres).");
        if (mensagem.length() < 5 || mensagem.length() > 2000) return erro(Response.Status.BAD_REQUEST, "Informe a mensagem (5 a 2000 caracteres).");
        Set<String> destinos = new LinkedHashSet<>();
        if (dto.get("destinos") instanceof List<?> lista) lista.forEach(d -> { if (!texto(d).isBlank()) destinos.add(texto(d)); });
        if (destinos.isEmpty()) return erro(Response.Status.BAD_REQUEST, "Escolha para quem vai o aviso.");
        for (String d : destinos) {
            if (d.contains("|") || !p.destinos().contains(d)) {
                logSistema(s, "TENTATIVA RECUSADA de enviar aviso para '" + d + "' | motivo: destino fora do permitido");
                return erro(Response.Status.FORBIDDEN, d.startsWith(PESSOA)
                        ? "Uma das pessoas escolhidas não está mais logada" + (s.administrador() ? "" : " ou não é da sua equipe") + ". Atualize a lista."
                        : "Destino não permitido: " + d.replaceFirst("^[A-Z]+:", ""));
            }
        }
        if (destinos.contains(TODOS)) destinos.retainAll(Set.of(TODOS));
        int horas = dto.get("validadeHoras") instanceof Number n ? n.intValue() : 24;
        if (!VALIDADES_HORAS.contains(horas)) horas = 24;
        long id = inserir(s, titulo, mensagem, destinos, !s.administrador(), horas, null);
        logSistema(s, "ENVIOU AVISO #" + id + " \"" + titulo + "\" para " + descreverDestinos(destinos) + " | validade " + horas + "h");
        return Response.ok(Map.of("id", id)).build();
    }

    private long inserir(Sessao s, String titulo, String mensagem, Set<String> destinos, boolean somenteEquipe, int horas, Long respostaDe) {
        Object id = em.createNativeQuery("""
                INSERT INTO aviso_geral (unidade, titulo, mensagem, destinos, somente_equipe, autor_matricula, autor_nome, expira_em, resposta_de)
                VALUES (:u, :t, :m, :d, :eq, :am, :an, now() + make_interval(hours => :h), CAST(:rd AS bigint))
                RETURNING id
                """).setParameter("u", s.unidade()).setParameter("t", corta(titulo, 120)).setParameter("m", corta(mensagem, 2000))
                .setParameter("d", String.join("|", destinos)).setParameter("eq", somenteEquipe)
                .setParameter("am", s.matricula()).setParameter("an", corta(s.nome(), 80))
                .setParameter("h", horas).setParameter("rd", respostaDe).getSingleResult();
        return ((Number) id).longValue();
    }

    private static String descreverDestinos(Set<String> destinos) {
        List<String> partes = new ArrayList<>();
        for (String d : destinos) {
            if (TODOS.equals(d)) partes.add("todos da unidade");
            else if (d.startsWith(CATEGORIA)) partes.add(CATEGORIAS.getOrDefault(d.substring(CATEGORIA.length()), d));
            else if (d.startsWith(SETOR)) partes.add("setor " + d.substring(SETOR.length()));
            else if (d.startsWith(PESSOA)) partes.add("matrícula " + d.substring(PESSOA.length()));
        }
        return String.join(", ", partes);
    }

    /** Avisos enviados na unidade (administração: todos; coordenador: os próprios), últimos 30 dias. Respostas fora. */
    @GET
    @Transactional
    @SuppressWarnings("unchecked")
    public Response enviados() {
        Sessao s = sessao();
        if (s == null) return erro(Response.Status.UNAUTHORIZED, "Unidade ou profissional não identificados na sessão.");
        if (permitidos(s) == null) return erro(Response.Status.FORBIDDEN, "Só a administração e os coordenadores de setor enviam avisos.");
        List<Object[]> rows = em.createNativeQuery("""
                SELECT a.id, a.titulo, a.mensagem, a.destinos, a.autor_nome, a.autor_matricula,
                       to_char(a.criado_em, 'YYYY-MM-DD"T"HH24:MI:SS'), to_char(a.expira_em, 'YYYY-MM-DD"T"HH24:MI:SS'),
                       a.cancelado_em IS NOT NULL, a.expira_em < now(),
                       (SELECT count(*) FROM aviso_geral_ciencia c WHERE c.aviso_id = a.id),
                       (SELECT count(*) FROM aviso_geral_ciencia c WHERE c.aviso_id = a.id AND c.resposta IS NOT NULL)
                FROM aviso_geral a
                WHERE a.unidade = :u AND a.resposta_de IS NULL AND a.criado_em > now() - interval '30 days'
                  AND (CAST(:adm AS boolean) OR upper(a.autor_matricula) = upper(:m))
                ORDER BY a.criado_em DESC LIMIT 200
                """).setParameter("u", s.unidade()).setParameter("adm", s.administrador()).setParameter("m", s.matricula())
                .getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) r[0]).longValue());
            m.put("titulo", texto(r[1]));
            m.put("mensagem", texto(r[2]));
            m.put("destinos", descreverDestinos(new LinkedHashSet<>(List.of(texto(r[3]).split("\\|")))));
            m.put("individual", individual(texto(r[3]).split("\\|")));
            m.put("autor", texto(r[4]).isBlank() ? texto(r[5]) : texto(r[4]));
            m.put("criadoEm", texto(r[6]));
            m.put("expiraEm", texto(r[7]));
            m.put("situacao", Boolean.TRUE.equals(r[8]) ? "CANCELADO" : Boolean.TRUE.equals(r[9]) ? "EXPIRADO" : "ATIVO");
            m.put("ciencias", ((Number) r[10]).longValue());
            m.put("respostas", ((Number) r[11]).longValue());
            out.add(m);
        }
        return Response.ok(out).build();
    }

    /** Quem já clicou em "Entendido" (com a resposta, no individual). */
    @GET
    @Path("{id}/ciencias")
    @Transactional
    @SuppressWarnings("unchecked")
    public Response ciencias(@PathParam("id") long id) {
        Sessao s = sessao();
        Response negado = exigirAutorDoAviso(s, id);
        if (negado != null) return negado;
        List<Object[]> rows = em.createNativeQuery("""
                SELECT matricula, nome, to_char(ciente_em, 'YYYY-MM-DD"T"HH24:MI:SS'), resposta FROM aviso_geral_ciencia
                WHERE aviso_id = :id ORDER BY ciente_em
                """).setParameter("id", id).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("matricula", texto(r[0]));
            m.put("nome", texto(r[1]));
            m.put("cienteEm", texto(r[2]));
            m.put("resposta", texto(r[3]));
            out.add(m);
        }
        return Response.ok(out).build();
    }

    @POST
    @Path("{id}/cancelar")
    @Transactional
    public Response cancelar(@PathParam("id") long id) {
        Sessao s = sessao();
        Response negado = exigirAutorDoAviso(s, id);
        if (negado != null) return negado;
        int n = em.createNativeQuery("UPDATE aviso_geral SET cancelado_em = now(), cancelado_por = :m WHERE id = :id AND cancelado_em IS NULL")
                .setParameter("m", s.matricula()).setParameter("id", id).executeUpdate();
        if (n > 0) logSistema(s, "CANCELOU o AVISO #" + id);
        return Response.ok(Map.of("id", id, "cancelado", true)).build();
    }

    /** O aviso é da unidade da sessão e (fora a administração) de quem o enviou. */
    private Response exigirAutorDoAviso(Sessao s, long id) {
        if (s == null) return erro(Response.Status.UNAUTHORIZED, "Unidade ou profissional não identificados na sessão.");
        if (permitidos(s) == null) return erro(Response.Status.FORBIDDEN, "Só a administração e os coordenadores de setor enviam avisos.");
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery("SELECT unidade, autor_matricula FROM aviso_geral WHERE id = :id")
                .setParameter("id", id).getResultList();
        if (rows.isEmpty() || !texto(rows.get(0)[0]).equalsIgnoreCase(s.unidade())) return erro(Response.Status.NOT_FOUND, "Aviso não encontrado nesta unidade.");
        if (!s.administrador() && !texto(rows.get(0)[1]).equalsIgnoreCase(s.matricula())) {
            return erro(Response.Status.FORBIDDEN, "Só quem enviou o aviso (ou a administração) mexe nele.");
        }
        return null;
    }

    // ---------------------------------------------------------------- recebimento (qualquer autenticado)

    @SuppressWarnings("unchecked")
    private List<Object[]> ativosSemCiencia(Sessao s, Long somenteId) {
        return em.createNativeQuery("""
                SELECT a.id, a.titulo, a.mensagem, a.destinos, a.somente_equipe, a.autor_nome,
                       to_char(a.criado_em, 'YYYY-MM-DD"T"HH24:MI:SS'), a.autor_matricula, a.resposta_de
                FROM aviso_geral a
                WHERE a.unidade = :u AND a.cancelado_em IS NULL AND a.expira_em > now()
                  AND upper(a.autor_matricula) <> upper(:m)
                  AND (CAST(:id AS bigint) IS NULL OR a.id = CAST(:id AS bigint))
                  AND NOT EXISTS (SELECT 1 FROM aviso_geral_ciencia c WHERE c.aviso_id = a.id AND upper(c.matricula) = upper(:m))
                ORDER BY a.criado_em
                """).setParameter("u", s.unidade()).setParameter("m", s.matricula()).setParameter("id", somenteId).getResultList();
    }

    private boolean valeParaSessao(Sessao s, Object[] r, Set<String> minhasEquipes) {
        Map<String, Boolean> perms = s.usuario().permissions() == null ? Map.of() : s.usuario().permissions();
        return vale(texto(r[3]).split("\\|"), Boolean.TRUE.equals(r[4]), s.matricula(), minhasEquipes, perms);
    }

    /** Avisos ativos da unidade da sessão que valem para quem está logado e ainda sem "Entendido". */
    @GET
    @Path("meus")
    @Transactional
    public Response meus() {
        Sessao s = sessao();
        if (s == null) return Response.ok(List.of()).build();
        List<Object[]> rows = ativosSemCiencia(s, null);
        if (rows.isEmpty()) return Response.ok(List.of()).build();
        Set<String> minhasEquipes = setoresDe(s.unidade(), s.matricula(), false);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            if (!valeParaSessao(s, r, minhasEquipes)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) r[0]).longValue());
            m.put("titulo", texto(r[1]));
            m.put("mensagem", texto(r[2]));
            m.put("autor", texto(r[5]));
            m.put("criadoEm", texto(r[6]));
            m.put("individual", individual(texto(r[3]).split("\\|")));
            m.put("resposta", r[8] != null);
            out.add(m);
        }
        return Response.ok(out).build();
    }

    /**
     * Regra de destino (sem banco, testável). Usa as permissões cruas da sessão: o superusuário não recebe
     * aviso de setor/categoria só por ser superusuário.
     */
    static boolean vale(String[] destinos, boolean somenteEquipe, String matricula, Set<String> minhasEquipes, Map<String, Boolean> perms) {
        for (String d : destinos) {
            if (TODOS.equals(d)) return true;
            if (d.startsWith(PESSOA) && d.substring(PESSOA.length()).equalsIgnoreCase(matricula)) return true;
            if (d.startsWith(CATEGORIA) && Boolean.TRUE.equals(perms.get(d.substring(CATEGORIA.length())))) return true;
            if (d.startsWith(SETOR)) {
                String setor = d.substring(SETOR.length());
                if (minhasEquipes.contains(setor)) return true;
                if (!somenteEquipe && RegrasCoordenacaoSetor.permissoesDoGrupo(setor).stream().anyMatch(k -> Boolean.TRUE.equals(perms.get(k)))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** "Entendido". Corpo opcional: resposta (só no aviso individual; vira aviso individual para quem enviou). */
    @POST
    @Path("meus/{id}/ciente")
    @Transactional
    public Response ciente(@PathParam("id") long id, Map<String, Object> dto) {
        Sessao s = sessao();
        if (s == null) return erro(Response.Status.UNAUTHORIZED, "Sessão não identificada.");
        List<Object[]> rows = ativosSemCiencia(s, id);
        Object[] aviso = rows.isEmpty() ? null : rows.get(0);
        if (aviso == null) {
            // Já ciente, cancelado ou expirado: nada a fazer (o modal some).
            return Response.ok(Map.of("id", id, "ciente", true)).build();
        }
        if (!valeParaSessao(s, aviso, setoresDe(s.unidade(), s.matricula(), false))) {
            return erro(Response.Status.FORBIDDEN, "Este aviso não é para você.");
        }
        String resposta = corta(texto(dto == null ? null : dto.get("resposta")), 1000);
        boolean individual = individual(texto(aviso[3]).split("\\|"));
        if (!resposta.isBlank() && !individual) return erro(Response.Status.BAD_REQUEST, "Só o aviso individual aceita resposta.");
        em.createNativeQuery("""
                INSERT INTO aviso_geral_ciencia (aviso_id, matricula, nome, resposta) VALUES (:id, :m, :n, :r)
                ON CONFLICT (aviso_id, matricula) DO NOTHING
                """).setParameter("id", id).setParameter("m", s.matricula()).setParameter("n", corta(s.nome(), 80))
                .setParameter("r", resposta.isBlank() ? null : resposta).executeUpdate();
        if (!resposta.isBlank()) {
            String tituloOrigem = texto(aviso[1]).replaceFirst("^Resposta: ", "");
            long novo = inserir(s, "Resposta: " + tituloOrigem, resposta, Set.of(PESSOA + texto(aviso[7])), false,
                    VALIDADE_RESPOSTA_HORAS, id);
            logSistema(s, "RESPONDEU o AVISO #" + id + " (resposta #" + novo + " para matrícula " + texto(aviso[7]) + ")");
        }
        return Response.ok(Map.of("id", id, "ciente", true)).build();
    }

    private void logSistema(Sessao s, String acao) {
        try {
            LogDto dto = new LogDto();
            dto.setData(java.time.LocalDate.now());
            dto.setHora(java.time.LocalTime.now().format(HORA_LOG));
            dto.setEvento("AVISO GERAL | " + acao + " | por " + (s.nome().isBlank() ? "-" : s.nome())
                    + " (matrícula " + s.matricula() + ") | unidade " + s.unidade()
                    + " | usuario=" + (s.nome().isBlank() ? "Usuario autenticado" : s.nome()) + " | matricula=" + s.matricula());
            dto.setUnidade(corta(s.unidade(), 20));
            logService.salvarLogAsync(dto);
        } catch (Exception e) {
            LOG.warnf("Falha ao registrar log do aviso geral: %s", e.getMessage());
        }
    }
}
