package br.com.iv.ccih;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import br.com.iv.security.AuthenticatedUser;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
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
 * Modulo da CCIH. A gestao (casos, isolamentos, decisao de antimicrobiano,
 * indicadores) e da chave pccih ("CCIH" no cadastro de servidores) e kadm.
 * "ccih/assistencia" atende quem cuida do paciente: medico solicita o
 * antimicrobiano restrito; medico e enfermagem veem isolamento e decisao.
 * Mesmas listas no RoutePermissionCatalog, checadas aqui tambem.
 */
@Path("ccih")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class CcihController {

    static final List<String> GESTAO = List.of("pccih", "kadm");
    static final List<String> ASSISTENCIA = List.of("kmedico", "kenfermagem", "ktcenfermagem", "pccih", "kadm");
    static final List<String> SOLICITAR = List.of("kmedico", "pccih", "kadm");
    /** Alerta de multirresistente: recepcao, triagem, NIR e assistencia (so le a marcacao). */
    static final List<String> ALERTA = List.of("krecepcao", "ktriagem", "pnir", "kmedico", "kenfermagem", "ktcenfermagem",
            "pccih", "kadm");

    @Context
    ContainerRequestContext context;

    @Inject
    CcihService service;

    @Inject
    CcihNotificacaoService notificacao;

    @Inject
    CcihIscService isc;

    @Inject
    CcihProfilaxiaService profilaxia;

    @Inject
    CcihHigieneService higiene;

    @Inject
    CcihBundleService bundles;

    @Inject
    CcihTriagemService triagem;

    @Inject
    CcihColonizacaoService colonizacao;

    @Inject
    CcihStewardshipService stewardship;

    @Inject
    CcihSurtoService surto;

    @Inject
    CcihPcihService pcih;

    @Inject
    CcihMicrobiologiaService microbiologia;

    private AuthenticatedUser user(List<String> permissoes) {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || !a.hasAnyPermission(permissoes)) {
            throw new ForbiddenException();
        }
        return a;
    }

    private Response executar(Response.Status sucesso, Supplier<Object> acao) {
        try {
            return Response.status(sucesso).entity(acao.get()).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(Map.of("erro", e.getMessage())).build();
        } catch (SecurityException e) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", e.getMessage())).build();
        }
    }

    private static String texto(Map<String, Object> payload, String chave) {
        Object v = payload == null ? null : payload.get(chave);
        return v == null ? null : String.valueOf(v);
    }

    // ---- Gestao da CCIH ----

    @GET
    @Path("catalogos")
    public Response catalogos() {
        user(ASSISTENCIA);
        return executar(Response.Status.OK, service::catalogos);
    }

    @GET
    @Path("painel")
    public Response painel() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.painel(u));
    }

    @GET
    @Path("casos")
    public Response casos(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim,
            @QueryParam("status") String status) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.listarCasos(u, inicio, fim, status));
    }

    @POST
    @Path("casos")
    public Response notificarCaso(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> service.notificarCaso(payload, u));
    }

    @POST
    @Path("casos/{id}/confirmar")
    public Response confirmarCaso(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.confirmarCaso(id, payload, u));
    }

    @POST
    @Path("casos/{id}/descartar")
    public Response descartarCaso(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.descartarCaso(id, texto(payload, "motivo"), u));
    }

    @GET
    @Path("isolamentos")
    public Response isolamentos(@QueryParam("todos") boolean todos) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.listarIsolamentos(u, todos));
    }

    @POST
    @Path("isolamentos")
    public Response iniciarIsolamento(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> service.iniciarIsolamento(payload, u));
    }

    @POST
    @Path("isolamentos/{id}/encerrar")
    public Response encerrarIsolamento(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.encerrarIsolamento(id, texto(payload, "motivo"), u));
    }

    @GET
    @Path("antimicrobianos")
    public Response antimicrobianos(@QueryParam("status") String status) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.listarAntimicrobianos(u, status));
    }

    @POST
    @Path("antimicrobianos/{id}/avaliar")
    public Response avaliarAntimicrobiano(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.avaliarAntimicrobiano(id, payload, u));
    }

    @GET
    @Path("indicadores")
    public Response indicadores(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.indicadores(inicio, fim, u));
    }

    @GET
    @Path("paciente/{idbam}")
    public Response pacienteDoBam(@PathParam("idbam") Integer idbam) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> service.pacienteDoBam(idbam, u));
    }

    // ---- Notificacao mensal ANVISA (NT 01/2026 e 02/2026) ----

    @GET
    @Path("notificacao")
    public Response notificacaoMensal(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.relatorio(competencia, u));
    }

    @GET
    @Path("notificacao/setores")
    public Response setoresUti() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.setores(u));
    }

    @POST
    @Path("notificacao/setores")
    public Response definirSetorUti(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.definirSetor(payload, u));
    }

    @GET
    @Path("notificacao/dias")
    public Response diasDoSetor(@QueryParam("competencia") String competencia, @QueryParam("setor") String setor) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.diasDoSetor(competencia, setor, u));
    }

    @POST
    @Path("notificacao/ajuste")
    public Response ajustarDia(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.ajustarDia(payload, u));
    }

    @POST
    @Path("notificacao/censo/capturar")
    public Response capturarCenso() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.capturarAgora(u));
    }

    @GET
    @Path("notificacao/ddd")
    public Response referenciaDdd() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.listarReferenciaDdd(u));
    }

    @POST
    @Path("notificacao/ddd")
    public Response definirDdd(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.definirDdd(payload, u));
    }

    @POST
    @Path("notificacao/produto")
    public Response definirProduto(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> notificacao.definirProduto(payload, u));
    }

    @POST
    @Path("notificacao/envio")
    public Response registrarEnvio(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> notificacao.registrarEnvio(payload, u));
    }

    // ---- Triagem eletronica ----

    @GET
    @Path("triagem")
    public Response painelTriagem(@QueryParam("horas") Integer horas) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> triagem.painel(horas, u));
    }

    @POST
    @Path("triagem/{idbam}/descartar")
    public Response descartarTriagem(@PathParam("idbam") Integer idbam, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> triagem.descartar(idbam, payload, u));
    }

    // ---- Stewardship de antimicrobianos ----

    @GET
    @Path("stewardship")
    public Response painelStewardship() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> stewardship.painel(u));
    }

    @GET
    @Path("stewardship/indicadores")
    public Response indicadoresStewardship(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> stewardship.indicadores(competencia, u));
    }

    @POST
    @Path("stewardship/intervencao")
    public Response registrarStewardship(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> stewardship.registrar(payload, u));
    }

    @POST
    @Path("stewardship/intervencao/{id}/desfecho")
    public Response desfechoStewardship(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> stewardship.desfecho(id, payload, u));
    }

    // ---- Investigacao de surto ----

    @GET
    @Path("surto")
    public Response painelSurto() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.painel(u));
    }

    @POST
    @Path("surto")
    public Response abrirSurto(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> surto.abrir(payload, u));
    }

    @GET
    @Path("surto/{id}")
    public Response detalheSurto(@PathParam("id") Long id) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.detalhe(id, u));
    }

    @POST
    @Path("surto/{id}/caso")
    public Response vincularCasoSurto(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> surto.vincular(id, payload, u));
    }

    @POST
    @Path("surto/{id}/caso/{vinculo}/remover")
    public Response removerCasoSurto(@PathParam("id") Long id, @PathParam("vinculo") Long vinculo, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.removerCaso(id, vinculo, payload, u));
    }

    @POST
    @Path("surto/{id}/caso/{vinculo}/classificacao")
    public Response classificarCasoSurto(@PathParam("id") Long id, @PathParam("vinculo") Long vinculo, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.classificar(id, vinculo, payload, u));
    }

    @POST
    @Path("surto/{id}/medida")
    public Response medidaSurto(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> surto.medida(id, payload, u));
    }

    @POST
    @Path("surto/{id}/notificacao")
    public Response notificacaoSurto(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.notificacao(id, payload, u));
    }

    @POST
    @Path("surto/{id}/situacao")
    public Response situacaoSurto(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> surto.situacao(id, payload, u));
    }

    // ---- PCIH (composicao, plano anual e reunioes) ----

    @GET
    @Path("pcih")
    public Response painelPcih(@QueryParam("ano") Integer ano) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> pcih.painel(ano, u));
    }

    @POST
    @Path("pcih/membro")
    public Response membroPcih(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> pcih.membro(payload, u));
    }

    @POST
    @Path("pcih/membro/{id}/desligar")
    public Response desligarMembroPcih(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> pcih.desligarMembro(id, payload, u));
    }

    @POST
    @Path("pcih/acao")
    public Response acaoPcih(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> pcih.acao(payload, u));
    }

    @POST
    @Path("pcih/acao/{id}/situacao")
    public Response situacaoAcaoPcih(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> pcih.situacaoAcao(id, payload, u));
    }

    @POST
    @Path("pcih/reuniao")
    public Response reuniaoPcih(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> pcih.reuniao(payload, u));
    }

    // ---- Microbiologia (culturas e antibiograma cumulativo) ----

    @GET
    @Path("microbiologia")
    public Response painelMicrobiologia(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> microbiologia.painel(inicio, fim, u));
    }

    @POST
    @Path("microbiologia/cultura")
    public Response registrarCultura(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> microbiologia.registrar(payload, u));
    }

    @POST
    @Path("microbiologia/cultura/{id}/anular")
    public Response anularCultura(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> microbiologia.anular(id, payload, u));
    }

    // ---- Multirresistentes (marcacao permanente) ----

    @GET
    @Path("colonizacao")
    public Response painelColonizacao() {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> colonizacao.painel(u));
    }

    @POST
    @Path("colonizacao")
    public Response registrarColonizacao(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> colonizacao.registrar(payload, u));
    }

    @POST
    @Path("colonizacao/{id}/encerrar")
    public Response encerrarColonizacao(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> colonizacao.encerrar(id, texto(payload, "motivo"), u));
    }

    @GET
    @Path("alerta/pacientes")
    public Response alertaPacientes(@QueryParam("ids") String ids) {
        AuthenticatedUser u = user(ALERTA);
        return executar(Response.Status.OK, () -> colonizacao.alertas(ids, u));
    }

    // ---- Bundles ----

    @GET
    @Path("bundles")
    public Response painelBundles(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> bundles.painel(competencia, u));
    }

    @POST
    @Path("bundles")
    public Response registrarBundle(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> bundles.registrar(payload, u));
    }

    @POST
    @Path("bundles/{id}/excluir")
    public Response excluirBundle(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> bundles.excluir(id, payload, u));
    }

    // ---- Higiene das maos ----

    @GET
    @Path("higiene")
    public Response painelHigiene(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> higiene.painel(competencia, u));
    }

    @POST
    @Path("higiene/observacao")
    public Response observacaoHigiene(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> higiene.registrarObservacao(payload, u));
    }

    @POST
    @Path("higiene/observacao/{id}/excluir")
    public Response excluirObservacaoHigiene(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> higiene.excluirObservacao(id, payload, u));
    }

    @POST
    @Path("higiene/consumo")
    public Response consumoHigiene(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> higiene.registrarConsumo(payload, u));
    }

    // ---- Profilaxia antimicrobiana cirurgica ----

    @GET
    @Path("profilaxia")
    public Response listarProfilaxia(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> profilaxia.listar(competencia, u));
    }

    @POST
    @Path("profilaxia/{idcirurgia}/revisao")
    public Response revisarProfilaxia(@PathParam("idcirurgia") Integer idcirurgia, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> profilaxia.revisar(idcirurgia, payload, u));
    }

    @POST
    @Path("profilaxia/vigilancia/{id}/revisao")
    public Response revisarProfilaxiaVigilancia(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> profilaxia.revisarVigilancia(id, payload, u));
    }

    @POST
    @Path("profilaxia/vigilancia/{id}/registro")
    public Response registrarProfilaxia(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> profilaxia.registrar(id, payload, u));
    }

    // ---- Vigilancia de ISC pos-alta ----

    @GET
    @Path("isc")
    public Response listarIsc(@QueryParam("filtro") String filtro, @QueryParam("de") String de, @QueryParam("ate") String ate,
            @QueryParam("obrigatorias") boolean obrigatorias) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> isc.listar(filtro, de, ate, obrigatorias, u));
    }

    @POST
    @Path("isc/{id}/contato")
    public Response contatoIsc(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> isc.registrarContato(id, payload, u));
    }

    @POST
    @Path("isc/{id}/infeccao")
    public Response registrarIsc(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> isc.registrarIsc(id, payload, u));
    }

    @POST
    @Path("isc/{id}/situacao")
    public Response situacaoIsc(@PathParam("id") Long id, Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> isc.encerrar(id, payload, u));
    }

    @GET
    @Path("isc/indicadores")
    public Response indicadoresIsc(@QueryParam("competencia") String competencia) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.OK, () -> isc.indicadores(competencia, u));
    }

    @POST
    @Path("isc/envio")
    public Response envioIsc(Map<String, Object> payload) {
        AuthenticatedUser u = user(GESTAO);
        return executar(Response.Status.CREATED, () -> isc.registrarEnvio(payload, u));
    }

    // ---- Assistencia (prescricao e enfermagem) ----

    @GET
    @Path("assistencia/bam/{idbam}")
    public Response situacaoDoBam(@PathParam("idbam") Integer idbam) {
        AuthenticatedUser u = user(ASSISTENCIA);
        return executar(Response.Status.OK, () -> {
            // Abre a precaucao do colonizado antes de ler os isolamentos do BAM.
            List<Map<String, Object>> marcacoes = colonizacao.doBam(idbam, u);
            Map<String, Object> r = new java.util.LinkedHashMap<>(service.situacaoDoBam(idbam, u));
            r.put("colonizacoes", marcacoes);
            // Recomendacoes de stewardship ainda sem desfecho: a equipe ve na prescricao.
            r.put("recomendacoes", stewardship.doBam(idbam, u));
            return r;
        });
    }

    @POST
    @Path("assistencia/solicitar-antimicrobiano")
    public Response solicitarAntimicrobiano(Map<String, Object> payload) {
        AuthenticatedUser u = user(SOLICITAR);
        return executar(Response.Status.CREATED, () -> service.solicitarAntimicrobiano(payload, u));
    }
}
