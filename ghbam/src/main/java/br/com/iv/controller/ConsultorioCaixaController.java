package br.com.iv.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Supplier;

import br.com.iv.service.ConsultorioCaixaService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Caixa do dia do consultório. Fica sob financeiroconsultorio/ para herdar o RBAC do financeiro. */
@Path("financeiroconsultorio/caixa")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class ConsultorioCaixaController {

    @Inject
    ConsultorioCaixaService service;

    @GET
    @Path("/unidade/{unidade}/data/{data}")
    public Response resumo(@PathParam("unidade") String unidade, @PathParam("data") String data) {
        return executar(() -> service.resumo(unidade, LocalDate.parse(data)));
    }

    @POST
    @Path("/unidade/{unidade}/abrir")
    public Response abrir(@PathParam("unidade") String unidade, Map<String, Object> corpo) {
        return executar(() -> service.abrir(unidade, decimal(corpo, "trocoInicial"), texto(corpo, "usuario")));
    }

    @POST
    @Path("/unidade/{unidade}/lancamento")
    public Response lancar(@PathParam("unidade") String unidade, Map<String, Object> corpo) {
        return executar(() -> service.lancar(unidade, texto(corpo, "tipo"), decimal(corpo, "valor"),
                texto(corpo, "observacao"), texto(corpo, "usuario")));
    }

    @POST
    @Path("/unidade/{unidade}/fechar")
    public Response fechar(@PathParam("unidade") String unidade, Map<String, Object> corpo) {
        return executar(() -> {
            String data = texto(corpo, "data");
            return service.fechar(unidade, data == null || data.isBlank() ? null : LocalDate.parse(data),
                    decimal(corpo, "dinheiroContado"), texto(corpo, "observacao"), texto(corpo, "usuario"));
        });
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

    private static BigDecimal decimal(Map<String, Object> corpo, String chave) {
        Object v = corpo == null ? null : corpo.get(chave);
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor invalido em " + chave);
        }
    }
}
