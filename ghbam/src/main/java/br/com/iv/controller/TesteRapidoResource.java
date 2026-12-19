package br.com.iv.controller;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.jboss.logging.Logger;

import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.TesteRapidoRegra;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Teste rapido do atendimento. Permissao pela entrada "testes-rapidos" do RoutePermissionCatalog. */
@Path("testes-rapidos")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class TesteRapidoResource {
    private static final Logger LOG = Logger.getLogger(TesteRapidoResource.class);

    @Inject EntityManager em;
    @Inject SecurityPermissionService securityPermissionService;
    @Context ContainerRequestContext requestContext;

    private record Sessao(String unidade, String matricula, String nome) {}

    /** Mesma regra do registro de surtos: unidade da sessao, nunca a informada pelo navegador. */
    private Sessao sessao() {
        var usuario = securityPermissionService.resolve(requestContext);
        if (usuario == null || texto(usuario.matricula()).isBlank()) return null;
        String unidade = texto(securityPermissionService.unidadeDaSessao(requestContext));
        if (unidade.isBlank()) unidade = texto(usuario.unidade());
        unidade = unidade.split(":")[0].trim();
        return unidade.isBlank() ? null : new Sessao(unidade, usuario.matricula(), texto(usuario.nome()));
    }

    private static String texto(Object valor) {
        return valor == null ? "" : String.valueOf(valor).trim();
    }

    private static String campo(Map<String, Object> dto, String nome) {
        return dto == null ? "" : texto(dto.get(nome));
    }

    private static Response erro(Response.Status status, String mensagem) {
        return Response.status(status).entity(Map.of("erro", mensagem)).build();
    }

    private static Response semSessao() {
        return erro(Response.Status.UNAUTHORIZED, "Unidade ou profissional não identificados na sessão.");
    }

    @GET
    @Transactional
    public Response listar(@QueryParam("bam") int bam) {
        Sessao sessao = sessao();
        if (sessao == null) return semSessao();
        @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
                SELECT id, teste, resultado, CAST(realizado_em AS varchar), lote, profissional, CAST(criado_em AS varchar),
                       CAST(cancelado_em AS varchar), cancelado_por, motivo_cancelamento
                FROM teste_rapido WHERE idbam = :bam AND UPPER(unidade) = UPPER(:unidade) ORDER BY id DESC
                """).setParameter("bam", bam).setParameter("unidade", sessao.unidade()).getResultList();
        String[] chaves = { "id", "teste", "resultado", "realizadoEm", "lote", "profissional", "criadoEm", "canceladoEm", "canceladoPor", "motivoCancelamento" };
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            for (int i = 0; i < chaves.length; i++) item.put(chaves[i], row[i]);
            out.add(item);
        }
        return Response.ok(out).build();
    }

    @POST
    @Transactional
    public Response registrar(Map<String, Object> dto) {
        Sessao sessao = sessao();
        if (sessao == null) return semSessao();
        String teste = campo(dto, "teste").toUpperCase(Locale.ROOT);
        String resultado = campo(dto, "resultado").toUpperCase(Locale.ROOT);
        String data = campo(dto, "realizadoEm");
        String lote = campo(dto, "lote");
        String invalido = TesteRapidoRegra.validar(teste, resultado, data, lote, LocalDate.now());
        if (invalido != null) return erro(Response.Status.BAD_REQUEST, invalido);
        int bam;
        try {
            bam = Integer.parseInt(campo(dto, "bam"));
        } catch (NumberFormatException e) {
            return erro(Response.Status.BAD_REQUEST, "Atendimento (BAM) não informado.");
        }
        @SuppressWarnings("unchecked") List<Object[]> atendimento = em.createNativeQuery("SELECT unidade, paciente_idpaciente FROM bam WHERE idbam = :bam")
                .setParameter("bam", bam).getResultList();
        if (atendimento.isEmpty()) return erro(Response.Status.NOT_FOUND, "BAM não encontrado.");
        if (!sessao.unidade().equalsIgnoreCase(texto(atendimento.get(0)[0]))) {
            return erro(Response.Status.FORBIDDEN, "Este BAM não pertence à unidade da sessão.");
        }
        Object id = em.createNativeQuery("""
                INSERT INTO teste_rapido (idbam, idpaciente, unidade, teste, resultado, realizado_em, lote, matricula, profissional)
                VALUES (:bam, CAST(NULLIF(:paciente, '') AS integer), :unidade, :teste, :resultado, :data, :lote, :matricula, :profissional)
                RETURNING id
                """)
                .setParameter("bam", bam).setParameter("paciente", texto(atendimento.get(0)[1]))
                .setParameter("unidade", sessao.unidade()).setParameter("teste", TesteRapidoRegra.TESTES.get(teste))
                .setParameter("resultado", resultado).setParameter("data", LocalDate.parse(data)).setParameter("lote", lote)
                .setParameter("matricula", sessao.matricula()).setParameter("profissional", sessao.nome())
                .getSingleResult();
        LOG.infof("Teste rapido registrado: id=%s, bam=%d, teste=%s, matricula=%s", id, bam, teste, sessao.matricula());
        return Response.status(Response.Status.CREATED).entity(Map.of("id", id)).build();
    }

    /** Nada e apagado: o registro cancelado continua visivel, com autor e motivo, e deixa de ser evidencia. */
    @POST @Path("{id}/cancelar")
    @Transactional
    public Response cancelar(@PathParam("id") long id, Map<String, Object> dto) {
        Sessao sessao = sessao();
        if (sessao == null) return semSessao();
        String motivo = campo(dto, "motivo");
        if (motivo.isBlank()) return erro(Response.Status.BAD_REQUEST, "Informe o motivo do cancelamento.");
        int alterados = em.createNativeQuery("""
                UPDATE teste_rapido SET cancelado_em = now(), cancelado_por = :quem, motivo_cancelamento = :motivo
                WHERE id = :id AND UPPER(unidade) = UPPER(:unidade) AND cancelado_em IS NULL
                """)
                .setParameter("quem", sessao.nome().isBlank() ? sessao.matricula() : sessao.nome()).setParameter("motivo", motivo)
                .setParameter("id", id).setParameter("unidade", sessao.unidade()).executeUpdate();
        if (alterados == 0) return erro(Response.Status.NOT_FOUND, "Teste não encontrado nesta unidade ou já cancelado.");
        LOG.infof("Teste rapido cancelado: id=%d, matricula=%s", id, sessao.matricula());
        return Response.ok(Map.of("id", id)).build();
    }
}
