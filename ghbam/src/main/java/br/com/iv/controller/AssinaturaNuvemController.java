package br.com.iv.controller;

import java.util.Map;

import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.AssinaturaIcpService;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Sessao de assinatura com certificado ICP-Brasil em nuvem (BirdID, VIDaaS) do PROPRIO
 * profissional logado. A matricula vem so do Bearer valido: nunca do corpo nem do header legado.
 * Fica sob o prefixo assinaturas-clinicas (mesmo RBAC de quem assina documento clinico).
 */
@Path("assinaturas-clinicas/nuvem")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class AssinaturaNuvemController {

    @Inject
    AssinaturaIcpService assinaturaIcpService;

    @Inject
    SecurityPermissionService securityPermissionService;

    @Context
    ContainerRequestContext requestContext;

    public static class AbrirSessaoRequest {
        public String provedor;
        public String codigo;
    }

    @GET
    public Response status() {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        return Response.ok(assinaturaIcpService.status(matricula)).build();
    }

    @POST
    @Path("/sessao")
    public Response abrir(AbrirSessaoRequest req) {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        try {
            Map<String, Object> status = assinaturaIcpService.abrirSessao(matricula,
                    req == null ? null : req.provedor, req == null ? null : req.codigo);
            return Response.ok(status).build();
        } catch (IllegalArgumentException e) {
            return erro(Response.Status.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            return erro(Response.Status.CONFLICT, e.getMessage());
        }
    }

    @DELETE
    @Path("/sessao")
    public Response encerrar() {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        assinaturaIcpService.encerrarSessao(matricula);
        return Response.ok(assinaturaIcpService.status(matricula)).build();
    }

    private String matricula() {
        String m = securityPermissionService.matriculaDoBearerValido(requestContext);
        return m == null ? "" : m.trim();
    }

    private Response semToken() {
        return erro(Response.Status.UNAUTHORIZED, "Entre novamente no sistema para usar o certificado em nuvem.");
    }

    private Response erro(Response.Status status, String mensagem) {
        return Response.status(status)
                .entity(Json.createObjectBuilder().add("erro", mensagem == null ? "" : mensagem).build().toString())
                .build();
    }
}
