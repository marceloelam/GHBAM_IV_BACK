package br.com.iv.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.AssinaturaGovBrService;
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
 * Sessao de assinatura com certificado ICP-Brasil em nuvem (BirdID) do PROPRIO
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
    AssinaturaGovBrService assinaturaGovBrService;

    @Inject
    SecurityPermissionService securityPermissionService;

    @Context
    ContainerRequestContext requestContext;

    public static class AbrirSessaoRequest {
        public String provedor;
        public String codigo;
    }

    public static class RetornoGovBrRequest {
        public String code;
        public String state;
    }

    @GET
    public Response status() {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        return Response.ok(statusCompleto(matricula)).build();
    }

    /** Inicia a autorizacao gov.br: devolve a URL que o navegador abre (janela do gov.br). */
    @POST
    @Path("/govbr/autorizar")
    public Response autorizarGovBr() {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        try {
            return Response.ok(Map.of("url", assinaturaGovBrService.urlAutorizacao(matricula))).build();
        } catch (IllegalStateException e) {
            return erro(Response.Status.CONFLICT, e.getMessage());
        }
    }

    /** Retorno do gov.br (code + state), chamado pela rota do front /assinatura-govbr/retorno. */
    @POST
    @Path("/govbr/retorno")
    public Response retornoGovBr(RetornoGovBrRequest req) {
        String matricula = matricula();
        if (matricula.isBlank()) {
            return semToken();
        }
        try {
            assinaturaGovBrService.concluirAutorizacao(matricula, req == null ? null : req.code, req == null ? null : req.state);
            return Response.ok(statusCompleto(matricula)).build();
        } catch (IllegalArgumentException e) {
            return erro(Response.Status.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            return erro(Response.Status.CONFLICT, e.getMessage());
        }
    }

    /** Status do ICP em nuvem + gov.br num so formato (o front ja le provedores/sessaoAtiva). */
    private Map<String, Object> statusCompleto(String matricula) {
        Map<String, Object> r = new LinkedHashMap<>(assinaturaIcpService.status(matricula));
        if (assinaturaGovBrService.disponivel()) {
            r.put("habilitado", true);
            @SuppressWarnings("unchecked")
            List<Map<String, String>> provs = new ArrayList<>((List<Map<String, String>>) r.getOrDefault("provedores", List.of()));
            provs.add(Map.of("codigo", AssinaturaGovBrService.CODIGO, "nome", "gov.br (assinatura avançada)", "tipo", "redirect"));
            r.put("provedores", provs);
            Map<String, Object> govbr = assinaturaGovBrService.sessao(matricula);
            r.put("sessaoGovBrAtiva", govbr != null);
            if (govbr != null && !Boolean.TRUE.equals(r.get("sessaoAtiva"))) {
                r.putAll(govbr);
            }
        }
        return r;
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
        assinaturaGovBrService.encerrar(matricula);
        return Response.ok(statusCompleto(matricula)).build();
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
