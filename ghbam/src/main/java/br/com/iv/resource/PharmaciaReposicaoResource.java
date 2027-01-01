package br.com.iv.resource;

import br.com.iv.entity.PharmaciaReposicaoParametro;
import br.com.iv.service.PharmaciaReposicaoService;
import br.com.iv.service.PharmaciaRequestScope;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.*;
import java.util.Map;

@Path("/pharmacia/reposicao/parametros")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
public class PharmaciaReposicaoResource {
    @Inject PharmaciaReposicaoService service;
    @Inject PharmaciaRequestScope scope;
    @Context ContainerRequestContext request;

    /** Objeto vazio = unidade sem parametro proprio. */
    @GET public Object ler(@QueryParam("unidade") String unidade) {
        scope.exigirUnidade(request, unidade);
        PharmaciaReposicaoParametro p = service.ler(unidade);
        return p == null ? Map.of() : p;
    }
    // Vale para a unidade inteira: so quem responde pelo estoque muda.
    @PUT public Object salvar(@QueryParam("unidade") String unidade, PharmaciaReposicaoParametro body) {
        String matricula = scope.exigirArea(request, unidade, PharmaciaRequestScope.ESTOQUE).matricula();
        try { return service.salvar(unidade, matricula, body); }
        catch (IllegalArgumentException e) { throw new BadRequestException(Response.status(400).entity(Map.of("message", e.getMessage())).build()); }
    }
}
