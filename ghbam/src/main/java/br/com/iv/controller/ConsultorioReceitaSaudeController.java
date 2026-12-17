package br.com.iv.controller;

import java.time.LocalDate;
import java.util.Map;

import br.com.iv.service.ConsultorioReceitaSaudeService;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Base do Receita Saúde do consultório. Sob financeiroconsultorio/ para herdar o RBAC do financeiro. */
@Path("financeiroconsultorio/receita-saude")
@Produces(MediaType.APPLICATION_JSON)
public class ConsultorioReceitaSaudeController {

    @Inject
    ConsultorioReceitaSaudeService service;

    @GET
    @Path("/unidade/{unidade}")
    public Response relatorio(@PathParam("unidade") String unidade,
            @QueryParam("inicio") String inicio, @QueryParam("fim") String fim) {
        if (inicio == null || fim == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "Informe inicio e fim (aaaa-MM-dd)")).build();
        }
        try {
            return Response.ok(service.relatorio(unidade, LocalDate.parse(inicio), LocalDate.parse(fim))).build();
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        }
    }
}
