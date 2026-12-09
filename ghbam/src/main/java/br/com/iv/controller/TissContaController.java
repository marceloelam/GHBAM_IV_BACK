package br.com.iv.controller;

import java.util.List;
import java.util.Map;

import br.com.iv.dto.TissContaDto;
import br.com.iv.dto.TissContaItemDto;
import br.com.iv.dto.TissGuiaConsultaDto;
import br.com.iv.entity.PacienteConvenio;
import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissContaItem;
import br.com.iv.entity.TissLote;
import br.com.iv.entity.TissOperadora;
import br.com.iv.entity.TissOperadoraProfissional;
import br.com.iv.entity.TissPlano;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.TissContaService;
import br.com.iv.service.TissConvenioService;
import br.com.iv.service.TissLoteService;
import br.com.iv.service.TissXmlBuilder;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Contas TISS (convenio). A unidade nunca e a que vem na URL ou no corpo: e sempre a da
 * sessao. URL com outra unidade, ou conta/lote de outra unidade, recebe 403. A permissao
 * (kfaturamento/kadm) continua no RoutePermissionCatalog.
 */
@Path("tiss/contas")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class TissContaController {

    @Inject
    TissContaService tissContaService;

    @Inject
    TissLoteService loteService;

    @Inject
    TissConvenioService convenioService;

    @Inject
    SecurityPermissionService security;

    @Inject
    br.com.iv.service.ModoFaturamentoService modoFaturamentoService;

    @Context
    ContainerRequestContext request;

    // --- escopo da sessao ---

    private AuthenticatedUser usuario() {
        AuthenticatedUser u = security.resolve(request);
        if (u == null) throw new NotAuthorizedException("Bearer");
        return u;
    }

    /** Unidade da sessao, normalizada (sigla em maiusculas). */
    private String unidadeSessao() {
        AuthenticatedUser u = usuario();
        String s = security.unidadeDaSessao(request);
        String unidade = normalizar(s == null || s.isBlank() ? u.unidade() : s);
        if (unidade.isEmpty()) throw new ForbiddenException("Unidade da sessao nao identificada.");
        return unidade;
    }

    /**
     * Unidade da sessao que fatura convenio (cadastro da unidade: modo CONVENIO ou AMBOS).
     * Unidade SUS nao cria guia, convenio nem lote: o bloqueio nao fica so no menu.
     */
    private String unidadeComConvenio() {
        String unidade = unidadeSessao();
        if (br.com.iv.service.ModoFaturamentoService.SUS.equals(modoFaturamentoService.modoDaUnidade(unidade))) {
            throw new ForbiddenException(Response.status(Response.Status.FORBIDDEN).type(MediaType.TEXT_PLAIN)
                    .entity("A unidade " + unidade + " está cadastrada como 100% SUS. Para usar convenio, o administrador"
                            + " muda o Modo de faturamento no cadastro da unidade.")
                    .build());
        }
        return unidade;
    }

    /** A unidade pedida tem de ser a da sessao. */
    private String exigirUnidade(String pedida) {
        String sessao = unidadeSessao();
        if (!sessao.equals(normalizar(pedida))) {
            throw new ForbiddenException("A operacao deve pertencer a unidade da sessao.");
        }
        return sessao;
    }

    private TissConta exigirConta(int id) {
        TissConta conta = tissContaService.buscarConta(id)
                .orElseThrow(() -> new jakarta.ws.rs.NotFoundException("Conta TISS nao encontrada"));
        if (!unidadeSessao().equals(normalizar(conta.getUnidade()))) {
            throw new ForbiddenException("Conta de outra unidade.");
        }
        return conta;
    }

    static String normalizar(String unidade) {
        return unidade == null ? "" : unidade.split(":")[0].trim().toUpperCase();
    }

    private static Response erro(IllegalArgumentException e) {
        return Response.status(Response.Status.BAD_REQUEST).entity(e.getMessage()).build();
    }

    // --- contas ---

    @GET
    @Path("/data1/{d1}/data2/{d2}/unidade/{unidade}")
    public Response listarPorPeriodoUnidade(@PathParam("d1") String d1, @PathParam("d2") String d2,
            @PathParam("unidade") String unidade) {
        return Response.ok(tissContaService.listarPorPeriodoUnidade(d1, d2, exigirUnidade(unidade))).build();
    }

    @GET
    @Path("/bam/{bam}")
    public Response listarPorBam(@PathParam("bam") int bam) {
        String sessao = unidadeSessao();
        List<TissConta> contas = tissContaService.listarPorBam(bam).stream()
                .filter(c -> sessao.equals(normalizar(c.getUnidade())))
                .toList();
        return Response.ok(contas).build();
    }

    @GET
    @Path("/{id}")
    public Response buscarConta(@PathParam("id") int id) {
        return Response.ok(exigirConta(id)).build();
    }

    @GET
    @Path("/{id}/itens")
    public Response listarItens(@PathParam("id") int id) {
        exigirConta(id);
        List<TissContaItem> itens = tissContaService.listarItens(id);
        return Response.ok(itens).build();
    }

    @GET
    @Path("/{id}/glosas")
    public Response glosas(@PathParam("id") int id) {
        exigirConta(id);
        return Response.ok(loteService.glosasDaConta(unidadeSessao(), id)).build();
    }

    @GET
    @Path("/conciliacao-bpa/data1/{d1}/data2/{d2}/unidade/{unidade}")
    public Response conciliarBpaIndividualizado(@PathParam("d1") String d1, @PathParam("d2") String d2,
            @PathParam("unidade") String unidade) {
        Map<String, Object> resultado = tissContaService.conciliarBpaIndividualizado(d1, d2, exigirUnidade(unidade));
        return Response.ok(resultado).build();
    }

    @POST
    @Path("/capturar-periodo/data1/{d1}/data2/{d2}/unidade/{unidade}")
    public Response capturarPeriodo(@PathParam("d1") String d1, @PathParam("d2") String d2,
            @PathParam("unidade") String unidade, TissContaDto dto) {
        try {
            return Response.ok(tissContaService.capturarPeriodo(d1, d2, exigirUnidade(unidade), dto)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/aplicar-padrao-periodo/data1/{d1}/data2/{d2}/unidade/{unidade}")
    public Response aplicarPadraoPeriodo(@PathParam("d1") String d1, @PathParam("d2") String d2,
            @PathParam("unidade") String unidade, TissContaDto dto) {
        try {
            return Response.ok(tissContaService.aplicarPadraoPeriodo(d1, d2, exigirUnidade(unidade), dto)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/validar-periodo/data1/{d1}/data2/{d2}/unidade/{unidade}")
    public Response validarPeriodo(@PathParam("d1") String d1, @PathParam("d2") String d2,
            @PathParam("unidade") String unidade) {
        try {
            return Response.ok(tissContaService.validarPeriodo(d1, d2, exigirUnidade(unidade))).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    public Response salvarConta(TissContaDto dto) {
        try {
            if (dto != null) dto.setUnidade(exigirUnidade(
                    dto.getUnidade() == null || dto.getUnidade().isBlank() ? unidadeSessao() : dto.getUnidade()));
            TissConta conta = tissContaService.salvarConta(dto);
            return Response.status(Response.Status.CREATED).entity(conta).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{id}/itens")
    public Response salvarItem(@PathParam("id") int id, TissContaItemDto dto) {
        exigirConta(id);
        try {
            TissContaItem item = tissContaService.salvarItem(id, dto);
            return Response.status(Response.Status.CREATED).entity(item).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{id}/validar")
    public Response validarConta(@PathParam("id") int id) {
        exigirConta(id);
        try {
            return Response.ok(tissContaService.validarConta(id)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    /** Modo de faturamento da unidade da sessao (SUS, CONVENIO ou AMBOS), para a tela esconder o que nao vale. */
    @GET
    @Path("/modo-unidade")
    public Map<String, String> modoUnidade() {
        String unidade = unidadeSessao();
        return Map.of("unidade", unidade, "modo", modoFaturamentoService.modoDaUnidade(unidade));
    }

    // --- guia de consulta (V281) ---

    @GET
    @Path("/consulta/cnes")
    public Map<String, String> cnesDaUnidade() {
        return Map.of("cnes", tissContaService.cnesDaUnidade(unidadeSessao()));
    }

    @GET
    @Path("/consulta/{id}")
    public Response buscarGuiaConsulta(@PathParam("id") int id) {
        try {
            return Response.ok(loteService.buscarGuiaConsulta(unidadeSessao(), id)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/consulta")
    public Response salvarGuiaConsulta(TissGuiaConsultaDto dto) {
        try {
            String unidade = unidadeComConvenio();
            return Response.ok(loteService.salvarGuiaConsulta(unidade, dto, usuario().matricula(),
                    tissContaService.cnesDaUnidade(unidade))).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    // --- operadoras da unidade ---

    @GET
    @Path("/operadoras")
    public List<TissOperadora> operadoras() {
        return loteService.listarOperadoras(unidadeSessao());
    }

    @POST
    @Path("/operadoras")
    public Response salvarOperadora(TissOperadora dados) {
        try {
            return Response.ok(loteService.salvarOperadora(unidadeComConvenio(), dados, usuario().matricula())).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    // --- planos, credenciados e carteirinha (V282) ---

    @GET
    @Path("/operadoras/{id}/planos")
    public Response planos(@PathParam("id") int id) {
        try {
            return Response.ok(convenioService.planos(unidadeSessao(), id)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/operadoras/{id}/planos")
    public Response salvarPlano(@PathParam("id") int id, TissPlano dados) {
        try {
            return Response.ok(convenioService.salvarPlano(unidadeComConvenio(), id, dados)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/operadoras/{id}/profissionais")
    public Response profissionais(@PathParam("id") int id) {
        try {
            return Response.ok(convenioService.profissionais(unidadeSessao(), id)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/operadoras/{id}/profissionais")
    public Response salvarProfissional(@PathParam("id") int id, TissOperadoraProfissional dados) {
        try {
            return Response.ok(convenioService.salvarProfissional(unidadeComConvenio(), id, dados)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/carteiras/paciente/{idpaciente}")
    public List<PacienteConvenio> carteiras(@PathParam("idpaciente") int idpaciente) {
        usuario();
        return convenioService.carteiras(idpaciente);
    }

    @POST
    @Path("/carteiras")
    public Response salvarCarteira(PacienteConvenio dados) {
        try {
            return Response.ok(convenioService.salvarCarteira(unidadeComConvenio(), dados, usuario().matricula())).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    // --- lotes XML ---

    @POST
    @Path("/lotes/gerar")
    public Response gerarLote(@QueryParam("registroans") String registroans, @QueryParam("data1") String d1,
            @QueryParam("data2") String d2, @QueryParam("tipoGuia") String tipoGuia) {
        try {
            return Response.ok(loteService.gerarLote(unidadeComConvenio(), registroans, d1, d2, usuario().matricula(),
                    tipoGuia)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/lotes")
    public List<TissLote> lotes() {
        return loteService.listarLotes(unidadeSessao());
    }

    @GET
    @Path("/lotes/{id}/xml")
    @Produces("application/xml")
    public Response baixarXml(@PathParam("id") int id) {
        try {
            TissLote lote = loteService.buscarLote(unidadeSessao(), id);
            String nome = "TISS_" + lote.getRegistroans() + "_lote" + lote.getNumeroLote() + ".xml";
            return Response.ok(lote.getXml().getBytes(TissXmlBuilder.CHARSET))
                    .type("application/xml; charset=ISO-8859-1")
                    .header("Content-Disposition", "attachment; filename=\"" + nome + "\"")
                    .build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/lotes/{id}/protocolo")
    public Response registrarProtocolo(@PathParam("id") int id, Map<String, String> corpo) {
        try {
            return Response.ok(loteService.registrarProtocolo(unidadeComConvenio(), id,
                    corpo == null ? null : corpo.get("protocolo"))).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    // --- retorno da operadora ---

    @POST
    @Path("/retorno")
    @Consumes({ MediaType.TEXT_PLAIN, "application/xml", "text/xml" })
    public Response importarRetorno(String xml) {
        try {
            if (xml == null || xml.isBlank()) throw new IllegalArgumentException("Envie o XML do demonstrativo");
            if (xml.length() > 20_000_000) throw new IllegalArgumentException("Arquivo grande demais (limite 20 MB)");
            return Response.ok(loteService.importarRetorno(unidadeComConvenio(), xml, usuario().matricula())).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }
}
