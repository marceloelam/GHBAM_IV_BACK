package br.com.iv.controller;

import java.time.LocalDate;
import java.util.Map;
import java.util.function.Supplier;

import br.com.iv.entity.ConsultorioDespesa;
import br.com.iv.service.ConsultorioDespesaService;
import br.com.iv.service.ConsultorioFluxoCaixaService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Contas a pagar e fluxo de caixa projetado do consultório. Sob financeiroconsultorio/ p/ herdar o RBAC. */
@Path("financeiroconsultorio")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class ConsultorioDespesaController {

    @Inject
    ConsultorioDespesaService despesaService;

    @Inject
    ConsultorioFluxoCaixaService fluxoService;

    @GET
    @Path("/despesa/unidade/{unidade}")
    public Response listar(@PathParam("unidade") String unidade, @QueryParam("status") String status) {
        return executar(() -> despesaService.listar(unidade, status));
    }

    @POST
    @Path("/despesa")
    public Response salvar(ConsultorioDespesa corpo, @QueryParam("usuario") String usuario) {
        return executar(() -> despesaService.salvar(corpo, usuario));
    }

    @PUT
    @Path("/despesa/{id}/pagar")
    public Response pagar(@PathParam("id") Integer id, Map<String, Object> corpo) {
        return executar(() -> {
            String data = texto(corpo, "dataPagamento");
            return despesaService.pagar(id, texto(corpo, "unidade"),
                    data == null || data.isBlank() ? null : LocalDate.parse(data),
                    texto(corpo, "formaPagamento"), texto(corpo, "usuario"));
        });
    }

    @PUT
    @Path("/despesa/{id}/cancelar")
    public Response cancelar(@PathParam("id") Integer id, Map<String, Object> corpo) {
        return executar(() -> despesaService.cancelar(id, texto(corpo, "unidade"), texto(corpo, "usuario")));
    }

    @GET
    @Path("/fluxo/unidade/{unidade}")
    public Response fluxo(@PathParam("unidade") String unidade) {
        return executar(() -> fluxoService.projetar(unidade));
    }

    private Response executar(Supplier<Object> acao) {
        try {
            return Response.ok(acao.get()).build();
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        }
    }

    private static String texto(Map<String, Object> corpo, String chave) {
        Object v = corpo == null ? null : corpo.get(chave);
        return v == null ? null : String.valueOf(v);
    }
}
