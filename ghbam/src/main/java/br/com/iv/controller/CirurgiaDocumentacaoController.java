package br.com.iv.controller;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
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

import br.com.iv.entity.CirurgiaDescricao;
import br.com.iv.entity.CirurgiaFichaAnestesica;
import br.com.iv.entity.CirurgiaMonitorizacao;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.CirurgiaAnestesiaService;
import br.com.iv.service.CirurgiaDocumentacaoService;

@Path("centro-cirurgico/documentacao")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class CirurgiaDocumentacaoController {

    // Sincronizado com "centro-cirurgico/documentacao" de RoutePermissionCatalog.java.
    private static final List<String> LEITURA = List.of("pcentrocirurgico", "kmedico", "kenfermagem",
            "pcirurgiadescrever", "pcirurgiaanestesia", "kadm");
    private static final List<String> DESCREVER = List.of("pcirurgiadescrever", "kmedico", "kadm");
    private static final List<String> ANESTESIA = List.of("pcirurgiaanestesia", "kmedico", "kadm");
    private static final List<String> CONSENTIR = List.of("pcirurgiadescrever", "pcirurgiaanestesia", "kmedico",
            "kenfermagem", "kadm");

    @Context
    ContainerRequestContext context;

    @Inject
    CirurgiaDocumentacaoService documentacaoService;

    @Inject
    CirurgiaAnestesiaService anestesiaService;

    private AuthenticatedUser user(List<String> permissoes) {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || !a.hasAnyPermission(permissoes)) {
            throw new ForbiddenException();
        }
        return a;
    }

    private Response erro(IllegalArgumentException e) {
        return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
    }

    @GET
    @Path("/{idcirurgia}/descricao")
    public Response obterDescricao(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(documentacaoService.obterDescricao(idcirurgia)).build();
    }

    @PUT
    @Path("/{idcirurgia}/descricao")
    public Response salvarDescricao(@PathParam("idcirurgia") int idcirurgia, CirurgiaDescricao dados) {
        AuthenticatedUser u = user(DESCREVER);
        try {
            return Response.ok(documentacaoService.salvarDescricao(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/descricao/assinar")
    public Response assinarDescricao(@PathParam("idcirurgia") int idcirurgia) {
        AuthenticatedUser u = user(DESCREVER);
        try {
            return Response.ok(documentacaoService.assinarDescricao(idcirurgia, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    /** Ficha anestésica completa do mesmo BAM, para não digitar duas vezes. */
    @GET
    @Path("/{idcirurgia}/ficha-completa")
    public Response fichaCompleta(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        try {
            return Response.ok(documentacaoService.fichaCompleta(idcirurgia)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/ficha-anestesica")
    public Response obterFicha(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(documentacaoService.obterFicha(idcirurgia)).build();
    }

    @PUT
    @Path("/{idcirurgia}/ficha-anestesica")
    public Response salvarFicha(@PathParam("idcirurgia") int idcirurgia, CirurgiaFichaAnestesica dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(documentacaoService.salvarFicha(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/monitorizacao")
    public Response obterMonitorizacao(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(anestesiaService.monitorizacao(idcirurgia)).build();
    }

    @PUT
    @Path("/{idcirurgia}/avaliacao-pre")
    public Response salvarAvaliacaoPre(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(anestesiaService.salvarAvaliacao(idcirurgia, dados, false, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/avaliacao-pre/assinar")
    public Response assinarAvaliacaoPre(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(anestesiaService.salvarAvaliacao(idcirurgia, dados, true, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/avaliacao-pre/reabrir")
    public Response reabrirAvaliacaoPre(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(anestesiaService.reabrirAvaliacao(idcirurgia, dados == null ? null : String.valueOf(dados.getOrDefault("motivo", "")), u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/consentimento")
    public Response registrarConsentimento(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> dados) {
        AuthenticatedUser u = user(CONSENTIR);
        try {
            return Response.ok(anestesiaService.registrarConsentimento(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/consentimento/{id}/cancelar")
    public Response cancelarConsentimento(@PathParam("idcirurgia") int idcirurgia, @PathParam("id") long id, Map<String, Object> dados) {
        AuthenticatedUser u = user(CONSENTIR);
        try {
            return Response.ok(anestesiaService.cancelarConsentimento(idcirurgia, id, dados == null ? null : String.valueOf(dados.getOrDefault("motivo", "")), u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/monitorizacao")
    public Response registrarMonitorizacao(@PathParam("idcirurgia") int idcirurgia, CirurgiaMonitorizacao dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(anestesiaService.registrar(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/monitorizacao/{id}/cancelar")
    public Response cancelarMonitorizacao(@PathParam("idcirurgia") int idcirurgia, @PathParam("id") long id, Map<String, Object> dados) {
        AuthenticatedUser u = user(ANESTESIA);
        try {
            return Response.ok(anestesiaService.cancelarRegistro(idcirurgia, id, dados == null ? null : String.valueOf(dados.getOrDefault("motivo", "")), u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }
}
