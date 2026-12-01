package br.com.iv.plataforma;

import java.util.List;
import java.util.Map;

import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Cadastro de sistemas integradores. So o superusuario (administrador da plataforma). */
@Path("/plataforma/clientes-api")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ApiClienteAdminResource {

    private static final List<String> PLATAFORMA = List.of("ksuperusuario", "superusuario");

    @Inject
    ApiClienteService service;

    @Inject
    SecurityPermissionService security;

    public static class NovoClienteRequest {
        public String nome;
        public String unidade;
        public String permissoes;
        /** leitura | escrita | leitura_escrita (vazio = leitura). */
        public String acesso;
        /** 1d | 7d | 30d | 365d | sem | data:AAAA-MM-DD (vazio = sem prazo). */
        public String validade;
    }

    public static class ValidadeRequest {
        public String validade;
    }

    @GET
    public Response listar(@Context ContainerRequestContext ctx) {
        if (!plataforma(ctx)) {
            return negado();
        }
        return Response.ok(service.listar()).build();
    }

    @POST
    public Response criar(NovoClienteRequest req, @Context ContainerRequestContext ctx) {
        if (!plataforma(ctx)) {
            return negado();
        }
        // Unidade da sessao (token), nunca a do corpo: a tela bloqueia o campo e o servidor garante.
        String unidadeSessao = unidadeDaSessao(ctx);
        if (unidadeSessao.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "Unidade da sessao nao identificada. Entre novamente.")).build();
        }
        try {
            ApiClienteService.Criado criado = service.criar(req == null ? null : req.nome,
                    unidadeSessao, req == null ? null : req.permissoes, req == null ? null : req.acesso,
                    req == null ? null : req.validade, usuario(ctx).matricula());
            // O segredo so aparece aqui, uma vez: guardar no sistema integrador.
            return Response.status(Response.Status.CREATED).entity(Map.of("clientId", criado.clientId(),
                    "clientSecret", criado.clientSecret(),
                    "aviso", "Guarde o clientSecret agora: ele nao pode ser consultado depois.")).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        }
    }

    /** Renova (ou muda) a validade sem gerar segredo novo. */
    @PUT
    @Path("/{clientId}/validade")
    public Response renovar(@PathParam("clientId") String clientId, ValidadeRequest req,
            @Context ContainerRequestContext ctx) {
        if (!plataforma(ctx)) {
            return negado();
        }
        try {
            return service.renovar(clientId, req == null ? null : req.validade) ? Response.noContent().build()
                    : Response.status(Response.Status.NOT_FOUND).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        }
    }

    @DELETE
    @Path("/{clientId}")
    public Response desativar(@PathParam("clientId") String clientId, @Context ContainerRequestContext ctx) {
        if (!plataforma(ctx)) {
            return negado();
        }
        return service.desativar(clientId) ? Response.noContent().build()
                : Response.status(Response.Status.NOT_FOUND).build();
    }

    /** Unidade escolhida na sessao (claim do token); sem ela, a do cadastro do servidor. */
    private String unidadeDaSessao(ContainerRequestContext ctx) {
        String s = ctx == null ? "" : security.unidadeDaSessao(ctx);
        String unidade = s == null || s.isBlank() ? usuario(ctx).unidade() : s;
        return unidade == null ? "" : unidade.split(":")[0].trim().toUpperCase();
    }

    private static AuthenticatedUser usuario(ContainerRequestContext ctx) {
        return ctx != null && ctx.getProperty("ghbam.user") instanceof AuthenticatedUser u ? u : AuthenticatedUser.empty();
    }

    // Defesa em profundidade: o RBAC ja exige superusuario nessa rota; cliente de integracao nunca gerencia clientes.
    static boolean plataforma(ContainerRequestContext ctx) {
        AuthenticatedUser u = usuario(ctx);
        return !u.matricula().isBlank() && !u.matricula().startsWith(ApiClienteService.PREFIXO)
                && u.hasAnyPermission(PLATAFORMA);
    }

    private static Response negado() {
        return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Somente o superusuario")).build();
    }
}
