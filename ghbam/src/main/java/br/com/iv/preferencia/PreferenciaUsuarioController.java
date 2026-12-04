package br.com.iv.preferencia;

import br.com.iv.security.AuthenticatedUser;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.Map;

/**
 * Preferencias de tela do proprio usuario. A matricula vem sempre do token, nunca do cliente:
 * ninguem le nem altera a preferencia de outra pessoa. Basta estar autenticado
 * (AUTHENTICATED_ONLY_PATHS do RbacRequestFilter), porque preferencia nao concede acesso.
 */
@Path("api/preferencias")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class PreferenciaUsuarioController {

    @Context
    ContainerRequestContext context;

    @Inject
    PreferenciaUsuarioService service;

    private String matricula() {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || a.matricula() == null || a.matricula().isBlank()) {
            throw new NotAuthorizedException("Bearer");
        }
        return a.matricula().trim();
    }

    private static Response invalido(String mensagem) {
        return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", mensagem)).build();
    }

    @GET
    @Path("{chave}")
    public Response ler(@PathParam("chave") String chave) {
        String matricula = matricula();
        if (!PreferenciaUsuarioService.chaveValida(chave)) return invalido("Preferência desconhecida.");
        Map<String, Object> r = new HashMap<>();
        r.put("chave", chave);
        r.put("valor", service.ler(matricula, chave));
        return Response.ok(r).build();
    }

    @PUT
    @Path("{chave}")
    public Response gravar(@PathParam("chave") String chave, Map<String, String> corpo) {
        String matricula = matricula();
        String valor = corpo == null ? null : corpo.get("valor");
        if (!PreferenciaUsuarioService.valorValido(chave, valor)) return invalido("Preferência inválida.");
        service.gravar(matricula, chave, valor);
        return Response.ok(Map.of("chave", chave, "valor", valor)).build();
    }
}
