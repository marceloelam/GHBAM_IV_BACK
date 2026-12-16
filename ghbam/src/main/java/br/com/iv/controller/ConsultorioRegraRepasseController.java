package br.com.iv.controller;

import java.math.BigDecimal;
import java.time.LocalDate;

import br.com.iv.entity.ConsultorioRegraRepasse;
import br.com.iv.service.ConsultorioRegraRepasseService;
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

/**
 * Regras de repasse do consultório. Fica sob "financeiroconsultorio/" para herdar o RBAC
 * (kconsultorio_admin, kconsultorio_financeiro, kadm) e o módulo CONSULTORIO.
 */
@Path("financeiroconsultorio/regras-repasse")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class ConsultorioRegraRepasseController {

    @Inject
    ConsultorioRegraRepasseService service;

    @GET
    @Path("/unidade/{unidade}")
    public Response listar(@PathParam("unidade") String unidade) {
        return Response.ok(service.listar(unidade)).build();
    }

    @POST
    @Path("/unidade/{unidade}")
    public Response salvar(@PathParam("unidade") String unidade, @QueryParam("usuario") String usuario, ConsultorioRegraRepasse dados) {
        return Response.status(Response.Status.CREATED).entity(service.salvar(unidade, dados, usuario)).build();
    }

    @PUT
    @Path("/{id}/unidade/{unidade}")
    public Response atualizar(@PathParam("id") int id, @PathParam("unidade") String unidade,
            @QueryParam("usuario") String usuario, ConsultorioRegraRepasse dados) {
        return Response.ok(service.atualizar(id, unidade, dados, usuario)).build();
    }

    @PUT
    @Path("/{id}/unidade/{unidade}/ativo/{ativo}")
    public Response alterarAtivo(@PathParam("id") int id, @PathParam("unidade") String unidade,
            @PathParam("ativo") boolean ativo, @QueryParam("usuario") String usuario) {
        return Response.ok(service.alterarAtivo(id, unidade, ativo, usuario)).build();
    }

    /** Repasse que a cobrança deve ter, com a origem do cálculo (REGRA ou TABELA_PRECO). */
    @GET
    @Path("/calcular/unidade/{unidade}")
    public Response calcular(@PathParam("unidade") String unidade,
            @QueryParam("profissional") String profissional,
            @QueryParam("convenio") String convenio,
            @QueryParam("idprocedimento") Integer idprocedimento,
            @QueryParam("tipoCobranca") String tipoCobranca,
            @QueryParam("plano") String plano,
            @QueryParam("valorBase") BigDecimal valorBase,
            @QueryParam("data") String data) {
        LocalDate dia = data == null || data.isBlank() ? null : LocalDate.parse(data.trim());
        return Response.ok(service.calcular(unidade, profissional, convenio, idprocedimento, tipoCobranca, plano, valorBase, dia)).build();
    }
}
