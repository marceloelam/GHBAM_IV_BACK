package br.com.iv.biofingertech;

import java.util.Map;

import br.com.iv.plataforma.municipio.MunicipioRoteamento;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import jakarta.inject.Inject;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Dispara a carga de biometria do biometrico de Itaguai. Superusuario e somente Itaguai (validado aqui). */
@Path("servidor/biometria-itaguai")
@Produces(MediaType.APPLICATION_JSON)
public class BiometricoItaguaiResource {

    @Inject
    BiometricoItaguaiSyncService sync;

    @Inject
    SecurityPermissionService securityPermissionService;

    @Inject
    MunicipioRoteamento municipios;

    @POST
    @Path("sincronizar")
    public Response sincronizar(@QueryParam("cpf") String cpf,
            @QueryParam("simular") @DefaultValue("true") boolean simular,
            @QueryParam("limite") @DefaultValue("200") int limite,
            @Context ContainerRequestContext context) {
        AuthenticatedUser usuario = (AuthenticatedUser) context.getProperty("ghbam.user");
        if (usuario == null) usuario = securityPermissionService.resolve(context);
        if (usuario == null || !usuario.hasPermission("superusuario")) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Restrito ao superusuario.")).build();
        }
        if (!BiometricoItaguaiSyncService.MUNICIPIO_ITAGUAI.equals(municipios.atual())) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("erro", "Disponivel somente para o municipio de Itaguai.")).build();
        }
        if (!sync.configurado()) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Token do biometrico nao configurado (ghbam.biometrico.itaguai.token).")).build();
        }
        return Response.ok(sync.sincronizar(cpf, simular, Math.max(1, Math.min(limite, 2000)))).build();
    }
}
