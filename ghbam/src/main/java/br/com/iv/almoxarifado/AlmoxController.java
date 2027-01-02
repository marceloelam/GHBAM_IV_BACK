package br.com.iv.almoxarifado;

import br.com.iv.security.AuthenticatedUser;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Almoxarifado. "almoxarifado/setor/*" (pedir material e ver os proprios pedidos)
 * exige palmoxpedir, palmoxarifado ou kadm; o resto exige palmoxarifado ou kadm
 * (RoutePermissionCatalog), checado aqui tambem.
 */
@Path("almoxarifado")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class AlmoxController {

    private static final List<String> GESTAO = List.of("palmoxarifado", "kadm");
    private static final List<String> PEDIR = List.of("palmoxpedir", "palmoxarifado", "kadm");

    @Context
    ContainerRequestContext context;

    @Inject
    AlmoxService service;

    @Inject
    AlmoxGestaoService gestao;

    @Inject
    AlmoxPerdaDevolucaoService lotes;

    @Inject
    AlmoxInventarioService inventario;

    @Inject
    AlmoxFechamentoService fechamento;

    @Inject
    AlmoxEmpenhoService empenho;

    @Inject
    AlmoxRecebimentoService recebimento;

    @Inject
    AlmoxTransferenciaService transferencia;

    @Inject
    AlmoxEstornoService estorno;

    @Inject
    AlmoxCodigoService codigos;

    @Inject
    AlmoxNotaService notas;

    @Inject
    AlmoxReposicaoService reposicao;

    private AuthenticatedUser logado() {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || a.matricula() == null || a.matricula().isBlank()) {
            throw new NotAuthorizedException("Bearer");
        }
        return a;
    }

    private AuthenticatedUser solicitante() {
        AuthenticatedUser a = logado();
        if (!a.hasAnyPermission(PEDIR)) throw new ForbiddenException();
        return a;
    }

    private AuthenticatedUser gestor() {
        AuthenticatedUser a = logado();
        if (!a.hasAnyPermission(GESTAO)) throw new ForbiddenException();
        return a;
    }

    private String unidade(AuthenticatedUser u, String solicitada) {
        String doUsuario = u.unidade() == null ? "" : u.unidade().trim();
        String escolhida = !doUsuario.isBlank() && !"TODAS".equalsIgnoreCase(doUsuario) ? doUsuario
                : solicitada == null ? "" : solicitada.trim();
        if (escolhida.isBlank() || "TODAS".equalsIgnoreCase(escolhida)) {
            throw new BadRequestException("Informe a unidade do almoxarifado.");
        }
        return escolhida.toUpperCase();
    }

    private Response executar(Response.Status sucesso, Supplier<Object> acao) {
        try {
            return Response.status(sucesso).entity(acao.get()).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(Map.of("erro", e.getMessage())).build();
        }
    }

    // ---- Setor (permissao Pedir material) ----

    @GET
    @Path("setor/catalogo")
    public Response catalogo(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = solicitante();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.listarItens(un, true).stream()
                .map(i -> Map.of("iditem", i.iditem, "descricao", i.descricao, "unidadeMedida", i.unidadeMedida, "grupo", i.grupo))
                .toList());
    }

    @GET
    @Path("setor/setores")
    public Response setores(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = solicitante();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.setoresDaUnidade(un));
    }

    /** Pedidos do setor escolhido; sem setor, nada (um setor nao ve o pedido do outro). */
    @GET
    @Path("setor/pedidos")
    public Response meusPedidos(@QueryParam("unidade") String unidade, @QueryParam("setor") String setor) {
        AuthenticatedUser u = solicitante();
        String un = unidade(u, unidade);
        if (setor == null || setor.isBlank()) return Response.ok(List.of()).build();
        return executar(Response.Status.OK, () -> service.requisicoesDoSetor(un, setor, u.matricula()));
    }

    @POST
    @Path("setor/pedidos")
    public Response pedir(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = solicitante();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> service.criarRequisicao(un, payload, u));
    }

    @POST
    @Path("setor/pedidos/{id}/cancelar")
    public Response cancelarPedido(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = solicitante();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.cancelar(un, id, u.matricula()));
    }

    // ---- Gestao do almoxarifado ----

    @GET
    @Path("itens")
    public Response itens(@QueryParam("unidade") String unidade, @QueryParam("todos") boolean todos) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.listarItens(un, !todos));
    }

    @POST
    @Path("itens")
    public Response criarItem(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> service.salvarItem(un, null, payload, u.matricula()));
    }

    @PUT
    @Path("itens/{id}")
    public Response alterarItem(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.salvarItem(un, id, payload, u.matricula()));
    }

    // ---- Setores que pedem material (lista propria do almoxarifado) ----

    @GET
    @Path("setores")
    public Response listarSetores(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.listarSetores(un));
    }

    @POST
    @Path("setores")
    public Response incluirSetor(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> service.incluirSetor(un, payload, u.matricula()));
    }

    @POST
    @Path("setores/comuns")
    public Response incluirSetoresComuns(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.incluirSetoresComuns(un, u.matricula()));
    }

    @POST
    @Path("setores/{id}/remover")
    public Response removerSetor(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.removerSetor(un, id, u.matricula()));
    }

    @GET
    @Path("alertas")
    public Response alertas(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.abaixoDoMinimo(un));
    }

    @POST
    @Path("entradas")
    public Response entrada(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> service.entrada(un, payload, u.matricula()));
    }

    @POST
    @Path("ajustes")
    public Response ajuste(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> service.ajustar(un, payload, u.matricula()));
    }

    @GET
    @Path("movimentacoes")
    public Response movimentacoes(@QueryParam("unidade") String unidade, @QueryParam("iditem") Long iditem,
            @QueryParam("de") String de, @QueryParam("ate") String ate) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.movimentacoes(un, iditem,
                de == null || de.isBlank() ? null : java.time.LocalDate.parse(de),
                ate == null || ate.isBlank() ? null : java.time.LocalDate.parse(ate)));
    }

    @GET
    @Path("requisicoes")
    public Response requisicoes(@QueryParam("unidade") String unidade, @QueryParam("status") String status) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.listarRequisicoes(un, status));
    }

    @POST
    @Path("requisicoes/{id}/atender")
    public Response atender(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.atender(un, id, payload, u.matricula()));
    }

    @POST
    @Path("requisicoes/{id}/devolver")
    public Response devolver(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.devolver(un, id, payload, u.matricula()));
    }

    // ---- Empenho ----

    @GET
    @Path("empenhos")
    public Response empenhos(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> empenho.listar(un));
    }

    @POST
    @Path("empenhos")
    public Response criarEmpenho(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> empenho.salvar(un, null, payload, u.matricula()));
    }

    @PUT
    @Path("empenhos/{id}")
    public Response alterarEmpenho(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> empenho.salvar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("empenhos/{id}/movimentos")
    public Response movimentarEmpenho(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> empenho.movimentar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("empenhos/{id}/encerrar")
    public Response encerrarEmpenho(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> empenho.encerrar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("compras/{id}/empenho")
    public Response vincularEmpenho(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> empenho.vincular(un, id, payload, u.matricula()));
    }

    @POST
    @Path("recebimentos/{id}/conferir")
    public Response conferirRecebimento(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> recebimento.conferir(un, id, payload, u.matricula()));
    }

    // ---- Estorno de entrada ----

    @GET
    @Path("estornos")
    public Response estornavel(@QueryParam("unidade") String unidade, @QueryParam("idmovimentacao") Long idmovimentacao, @QueryParam("idrecebimento") Long idrecebimento) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> estorno.consultar(un, idmovimentacao, idrecebimento));
    }

    @POST
    @Path("estornos")
    public Response estornar(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> estorno.estornar(un, payload, u.matricula()));
    }

    // ---- Codigo de barras ----

    @GET
    @Path("leitura")
    public Response lerCodigo(@QueryParam("unidade") String unidade, @QueryParam("codigo") String codigo) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> codigos.ler(un, codigo));
    }

    @GET
    @Path("itens/{id}/codigos")
    public Response codigosDoItem(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> codigos.listar(un, id));
    }

    @POST
    @Path("itens/{id}/codigos")
    public Response incluirCodigo(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> codigos.incluir(un, id, payload, u.matricula()));
    }

    @POST
    @Path("codigos/{id}/remover")
    public Response removerCodigo(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> codigos.remover(un, id, u.matricula()));
    }

    // ---- Nota fiscal eletronica (XML) ----

    @POST
    @Path("notas/ler")
    public Response lerNota(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> notas.ler(un, payload));
    }

    @POST
    @Path("notas/importar")
    public Response importarNota(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> notas.importar(un, payload, u.matricula()));
    }

    @GET
    @Path("recebimentos/{id}/xml")
    public Response xmlDoRecebimento(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> notas.baixar(un, id));
    }

    // ---- Transferencia entre unidades ----

    @GET
    @Path("transferencias")
    public Response transferencias(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> transferencia.listar(un));
    }

    @GET
    @Path("transferencias/unidades")
    public Response unidadesDestino(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> transferencia.destinos(un));
    }

    @POST
    @Path("transferencias")
    public Response enviarTransferencia(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> transferencia.enviar(un, payload, u.matricula()));
    }

    @POST
    @Path("transferencias/{id}/receber")
    public Response receberTransferencia(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> transferencia.receber(un, id, payload, u.matricula()));
    }

    @POST
    @Path("transferencias/{id}/resolver")
    public Response resolverTransferencia(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> transferencia.resolver(un, id, payload, u.matricula()));
    }

    @POST
    @Path("transferencias/{id}/cancelar")
    public Response cancelarTransferencia(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> transferencia.cancelar(un, id, payload, u.matricula()));
    }

    // ---- Inventario ----

    @GET
    @Path("inventarios")
    public Response inventarios(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.listar(un));
    }

    @POST
    @Path("inventarios")
    public Response abrirInventario(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> inventario.abrir(un, payload, u.matricula()));
    }

    @GET
    @Path("inventarios/{id}")
    public Response verInventario(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.detalhar(un, id));
    }

    @POST
    @Path("inventarios/{id}/contagens")
    public Response contar(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.contar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("inventarios/{id}/encontrado")
    public Response loteEncontrado(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.encontrado(un, id, payload, u.matricula()));
    }

    @POST
    @Path("inventarios/{id}/fechar")
    public Response fecharInventario(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.fechar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("inventarios/{id}/cancelar")
    public Response cancelarInventario(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> inventario.cancelar(un, id, payload, u.matricula()));
    }

    // ---- Fechamento mensal ----

    @GET
    @Path("fechamentos")
    public Response mes(@QueryParam("unidade") String unidade, @QueryParam("competencia") String competencia) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> fechamento.consultar(un, competencia));
    }

    @POST
    @Path("fechamentos")
    public Response fecharMes(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> fechamento.fechar(un, AlmoxService.texto(payload, "competencia"), u.matricula()));
    }

    // ---- Lotes e validade ----

    @GET
    @Path("lotes")
    public Response lotes(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.listarLotes(un));
    }

    @POST
    @Path("lotes/{id}/identificar")
    public Response identificarLote(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.identificar(un, id, payload, u.matricula()));
    }

    @POST
    @Path("lotes/{id}/perda")
    public Response perda(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> lotes.perda(un, id, payload, u.matricula()));
    }

    @POST
    @Path("lotes/{id}/bloquear")
    public Response bloquearLote(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.bloquear(un, id, payload, u.matricula()));
    }

    @POST
    @Path("lotes/{id}/liberar")
    public Response liberarLote(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.liberar(un, id, payload, u.matricula()));
    }

    @GET
    @Path("lotes/rastrear")
    public Response rastrearLote(@QueryParam("unidade") String unidade, @QueryParam("lote") String lote) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> lotes.rastrear(un, lote));
    }

    @GET
    @Path("reposicao")
    public Response reposicao(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> reposicao.consultar(un));
    }

    @POST
    @Path("reposicao/parametros")
    public Response reposicaoParametros(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> reposicao.salvarParametros(un, payload, u.matricula()));
    }

    @POST
    @Path("reposicao/aplicar")
    public Response reposicaoAplicar(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> reposicao.aplicar(un, payload, u.matricula()));
    }

    @GET
    @Path("curva-abc")
    public Response curvaAbc(@QueryParam("unidade") String unidade, @QueryParam("dias") Integer dias) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.curvaAbc(un, dias == null ? 90 : dias));
    }

    @GET
    @Path("consumo-setores")
    public Response consumoSetores(@QueryParam("unidade") String unidade, @QueryParam("dias") Integer dias) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> service.consumoPorSetor(un, dias == null ? 90 : dias));
    }

    // ---- Fornecedores, compras e patrimonio (gestao) ----

    @GET
    @Path("fornecedores")
    public Response fornecedores(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.listarFornecedores(un));
    }

    @POST
    @Path("fornecedores")
    public Response criarFornecedor(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> gestao.salvarFornecedor(un, null, payload, u.matricula()));
    }

    @PUT
    @Path("fornecedores/{id}")
    public Response alterarFornecedor(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.salvarFornecedor(un, id, payload, u.matricula()));
    }

    @GET
    @Path("compras")
    public Response compras(@QueryParam("unidade") String unidade, @QueryParam("status") String status) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.listarCompras(un, status));
    }

    @POST
    @Path("compras")
    public Response criarCompra(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> gestao.criarCompra(un, payload, u.matricula()));
    }

    @POST
    @Path("compras/ponto-de-pedido")
    public Response gerarCompra(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> gestao.gerarCompraDoPontoDePedido(un, payload, u.matricula()));
    }

    @POST
    @Path("compras/{id}/enviar")
    public Response enviarCompra(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.enviarCompra(un, id, u.matricula()));
    }

    @POST
    @Path("compras/{id}/cancelar")
    public Response cancelarCompra(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.cancelarCompra(un, id, u.matricula()));
    }

    @POST
    @Path("compras/{id}/receber")
    public Response receberCompra(@PathParam("id") Long id, @QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> recebimento.receber(un, id, payload, u.matricula()));
    }

    @GET
    @Path("patrimonio")
    public Response patrimonio(@QueryParam("unidade") String unidade, @QueryParam("status") String status) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.listarPatrimonio(un, status));
    }

    @POST
    @Path("patrimonio")
    public Response cadastrarBem(@QueryParam("unidade") String unidade, Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.CREATED, () -> gestao.cadastrarBem(un, payload, u.matricula()));
    }

    @GET
    @Path("patrimonio/{id}")
    public Response historicoBem(@PathParam("id") Long id, @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.historicoBem(un, id));
    }

    @POST
    @Path("patrimonio/{id}/{acao}")
    public Response acaoBem(@PathParam("id") Long id, @PathParam("acao") String acao, @QueryParam("unidade") String unidade,
            Map<String, Object> payload) {
        AuthenticatedUser u = gestor();
        String un = unidade(u, unidade);
        return executar(Response.Status.OK, () -> gestao.acaoBem(un, id, acao, payload, u.matricula()));
    }
}
