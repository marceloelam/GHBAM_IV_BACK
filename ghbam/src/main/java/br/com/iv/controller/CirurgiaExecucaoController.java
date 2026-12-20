package br.com.iv.controller;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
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

import br.com.iv.entity.CirurgiaChecklist;
import br.com.iv.entity.CirurgiaContagem;
import br.com.iv.entity.CirurgiaOpme;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.CirurgiaBalancoService;
import br.com.iv.service.CirurgiaExecucaoService;
import br.com.iv.service.CirurgiaPreparoService;
import br.com.iv.service.CirurgiaRastroService;
import br.com.iv.service.CirurgiaSrpaService;
import br.com.iv.service.PendenciaJustificavelException;

@Path("centro-cirurgico/execucao")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class CirurgiaExecucaoController {

    // Sincronizado com "centro-cirurgico/execucao" de RoutePermissionCatalog.java.
    private static final List<String> LEITURA = List.of("pcentrocirurgico", "kmedico", "kenfermagem",
            "pcirurgiaexecutar", "pcirurgiaopme", "pcirurgiaanestesia", "kadm");
    /** Beira-leito: preparo e recuperação são registrados pela enfermagem e pela equipe médica. */
    private static final List<String> CUIDAR = List.of("pcirurgiaexecutar", "pcentrocirurgico", "pcirurgiaanestesia",
            "kmedico", "kenfermagem", "kadm");
    /** Alta da recuperação é ato do anestesista ou do médico plantonista (Resolução CFM 2.174/2017, art. 7º, par. 5º). */
    private static final List<String> ALTA_SRPA = List.of("pcirurgiaanestesia", "kmedico");
    private static final List<String> EXECUTAR = List.of("pcirurgiaexecutar", "pcentrocirurgico", "kadm");
    private static final List<String> OPME = List.of("pcirurgiaopme", "pcirurgiaexecutar", "pcentrocirurgico", "kadm");

    @Context
    ContainerRequestContext context;

    @Inject
    CirurgiaExecucaoService execucaoService;

    @Inject
    CirurgiaPreparoService preparoService;

    @Inject
    CirurgiaSrpaService srpaService;

    @Inject
    CirurgiaBalancoService balancoService;

    @Inject
    CirurgiaRastroService rastroService;

    /** Executa a ação e devolve 200, ou 400 com o motivo e se aceita justificativa. */
    private Response responder(Supplier<Object> acao) {
        try {
            return Response.ok(acao.get()).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    private static String campo(Map<String, Object> corpo, String chave) {
        Object v = corpo == null ? null : corpo.get(chave);
        return v == null ? null : String.valueOf(v);
    }

    private AuthenticatedUser user(List<String> permissoes) {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || !a.hasAnyPermission(permissoes)) {
            throw new ForbiddenException();
        }
        return a;
    }

    private Response erro(IllegalArgumentException e) {
        return Response.status(Response.Status.BAD_REQUEST)
                .entity(Map.of("erro", e.getMessage(), "podeJustificar", e instanceof PendenciaJustificavelException)).build();
    }

    @POST
    @Path("/{idcirurgia}/checklist")
    public Response salvarChecklist(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(EXECUTAR);
        try {
            String momento = corpo == null ? null : String.valueOf(corpo.get("momento"));
            Object respostas = corpo == null ? null : corpo.get("respostasJson");
            boolean conforme = corpo != null && Boolean.TRUE.equals(corpo.get("conforme"));
            String pendencias = corpo == null || corpo.get("pendencias") == null
                    ? null
                    : String.valueOf(corpo.get("pendencias"));
            CirurgiaChecklist ck = execucaoService.salvarChecklist(idcirurgia, momento,
                    respostas == null ? null : String.valueOf(respostas), conforme, pendencias, u);
            return Response.ok(ck).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/checklist")
    public Response listarChecklist(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(CirurgiaChecklist.list("idcirurgia", idcirurgia)).build();
    }

    /** Corpo opcional: {"horario": "aaaa-MM-ddTHH:mm", "justificativa": "..."}. */
    @POST
    @Path("/{idcirurgia}/tempo/{marco}")
    public Response registrarMarco(@PathParam("idcirurgia") int idcirurgia, @PathParam("marco") String marco,
            Map<String, Object> corpo) {
        AuthenticatedUser u = user(EXECUTAR);
        return responder(() -> execucaoService.registrarMarco(idcirurgia, marco, campo(corpo, "horario"),
                campo(corpo, "justificativa"), u));
    }

    @GET
    @Path("/{idcirurgia}/prontidao")
    public Response prontidao(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return responder(() -> preparoService.prontidao(idcirurgia));
    }

    @PUT
    @Path("/{idcirurgia}/preparo")
    public Response salvarPreparo(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(CUIDAR);
        return responder(() -> preparoService.salvar(idcirurgia, corpo, u));
    }

    /** Leitura da etiqueta: amarra o pacote esterilizado ao paciente e à cirurgia. */
    @POST
    @Path("/{idcirurgia}/cme/{codigo}")
    public Response usarPacote(@PathParam("idcirurgia") int idcirurgia, @PathParam("codigo") String codigo) {
        AuthenticatedUser u = user(EXECUTAR);
        return responder(() -> preparoService.usarPacote(idcirurgia, codigo, u));
    }

    @POST
    @Path("/{idcirurgia}/cme-liberar")
    public Response liberarCme(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(EXECUTAR);
        return responder(() -> preparoService.liberarCme(idcirurgia, campo(corpo, "justificativa"), u));
    }

    @GET
    @Path("/{idcirurgia}/srpa")
    public Response srpa(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return responder(() -> srpaService.situacao(idcirurgia));
    }

    @POST
    @Path("/{idcirurgia}/srpa/entrada")
    public Response entradaSrpa(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(CUIDAR);
        return responder(() -> srpaService.entrada(idcirurgia, corpo, u));
    }

    @POST
    @Path("/{idcirurgia}/srpa/avaliacao")
    public Response avaliarSrpa(@PathParam("idcirurgia") int idcirurgia, CirurgiaSrpaAvaliacao dados) {
        AuthenticatedUser u = user(CUIDAR);
        return responder(() -> srpaService.avaliar(idcirurgia, dados, u));
    }

    @POST
    @Path("/{idcirurgia}/srpa/alta")
    public Response altaSrpa(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(ALTA_SRPA);
        return responder(() -> srpaService.alta(idcirurgia, corpo, u));
    }

    @GET
    @Path("/{idcirurgia}/balanco")
    public Response balanco(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return responder(() -> balancoService.obter(idcirurgia));
    }

    @POST
    @Path("/{idcirurgia}/balanco")
    public Response lancarBalanco(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(CUIDAR);
        return responder(() -> balancoService.lancar(idcirurgia, corpo, u));
    }

    /** Quem fez o quê nesta cirurgia, do mais recente para o mais antigo. */
    @GET
    @Path("/{idcirurgia}/historico")
    public Response historico(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(rastroService.historico(idcirurgia)).build();
    }

    /** Impressão tira dado clínico do sistema: registra quem imprimiu e o quê. */
    @POST
    @Path("/{idcirurgia}/impressao")
    public Response impressao(@PathParam("idcirurgia") int idcirurgia, Map<String, Object> corpo) {
        AuthenticatedUser u = user(LEITURA);
        return responder(() -> {
            preparoService.registrarImpressao(idcirurgia, campo(corpo, "documento"), u);
            return Map.of("registrado", true);
        });
    }

    @GET
    @Path("/{idcirurgia}/tempo")
    public Response tempos(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(CirurgiaTempo.find("idcirurgia", idcirurgia).firstResult()).build();
    }

    @POST
    @Path("/{idcirurgia}/contagem")
    public Response registrarContagem(@PathParam("idcirurgia") int idcirurgia, CirurgiaContagem dados) {
        AuthenticatedUser u = user(EXECUTAR);
        try {
            return Response.status(Response.Status.CREATED)
                    .entity(execucaoService.registrarContagem(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/contagem")
    public Response listarContagem(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(CirurgiaContagem.list("idcirurgia", idcirurgia)).build();
    }

    @POST
    @Path("/{idcirurgia}/opme")
    public Response registrarOpme(@PathParam("idcirurgia") int idcirurgia, CirurgiaOpme dados) {
        AuthenticatedUser u = user(OPME);
        try {
            return Response.status(Response.Status.CREATED)
                    .entity(execucaoService.registrarOpme(idcirurgia, dados, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/opme")
    public Response listarOpme(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(CirurgiaOpme.list("idcirurgia", idcirurgia)).build();
    }

    @DELETE
    @Path("/{idcirurgia}/opme/{idopme}")
    public Response removerOpme(@PathParam("idcirurgia") int idcirurgia, @PathParam("idopme") int idopme) {
        AuthenticatedUser u = user(OPME);
        try {
            execucaoService.removerOpme(idcirurgia, idopme, u);
            return Response.noContent().build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @GET
    @Path("/{idcirurgia}/pendencias")
    public Response pendencias(@PathParam("idcirurgia") int idcirurgia) {
        user(LEITURA);
        return Response.ok(execucaoService.pendenciasParaEncerrar(idcirurgia)).build();
    }

    /** Corpo: {"idprocedimento": true|false}. Id omitido mantem o valor atual. */
    @POST
    @Path("/{idcirurgia}/procedimentos/realizados")
    public Response confirmarRealizados(@PathParam("idcirurgia") int idcirurgia, Map<String, Boolean> corpo) {
        AuthenticatedUser u = user(EXECUTAR);
        try {
            return Response.ok(execucaoService.confirmarRealizados(idcirurgia, corpo, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    @POST
    @Path("/{idcirurgia}/encerrar")
    public Response encerrar(@PathParam("idcirurgia") int idcirurgia) {
        AuthenticatedUser u = user(EXECUTAR);
        try {
            return Response.ok(execucaoService.encerrar(idcirurgia, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }

    /** Regera a producao de cirurgia ja encerrada cujo envio ao faturamento falhou. */
    @POST
    @Path("/{idcirurgia}/producao")
    public Response reprocessarProducao(@PathParam("idcirurgia") int idcirurgia) {
        AuthenticatedUser u = user(EXECUTAR);
        try {
            return Response.ok(execucaoService.reprocessarProducao(idcirurgia, u)).build();
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
    }
}
