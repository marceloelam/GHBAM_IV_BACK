package br.com.iv.controller;

import br.com.iv.dto.NotificacaoSinanDto;
import br.com.iv.entity.NotificacaoSinan;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.NotificacaoSinanService;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import org.jboss.logging.Logger;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Set;

@Path("notificacoes-sinan")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class NotificacaoSinanController {
    private static final Logger LOG = Logger.getLogger(NotificacaoSinanController.class);
    @Inject NotificacaoSinanService service;

    private static final Set<String> TIPOS_VALIDOS = Set.of(
        "NOTIFICACAO_INDIVIDUAL", "ACIDENTE_TRABALHO_GRAVE", "SIFILIS_CONGENITA",
        "SIFILIS_GESTANTE", "INTOXICACAO_EXOGENA", "GESTANTE_HIV",
        "DENGUE_CHIKUNGUNYA", "VIOLENCIA_INTERPESSOAL", "RAIVA_HUMANA",
        "ACIDENTE_MATERIAL_BIOLOGICO", "ACIDENTE_TRANSITO", "AIDS_ADULTO",
        "AIDS_CRIANCA", "ANIMAIS_PECONHENTOS", "BOTULISMO", "CHAGAS_AGUDA",
        "CHAGAS_CRONICA", "COLERA", "COQUELUCHE", "CRIANCA_EXPOSTA_HIV",
        "ESQUISTOSSOMOSE", "EXANTEMATICA", "FEBRE_AMARELA", "FEBRE_MACULOSA",
        "FEBRE_TIFOIDE", "SINDROME_GRIPAL_COVID", "HANSENIASE", "HEPATITES_VIRAIS",
        "LEPTOSPIROSE", "LTA", "LV", "MALARIA", "MENINGITE", "SRC", "SURTO",
        "SURTO_DTA", "PLANILHA_SURTO", "TOXOPLASMOSE_CONGENITA",
        "TOXOPLASMOSE_GESTACIONAL", "TUBERCULOSE",
        // Fichas do catalogo do front (sinanFichasCatalogo.js), 02/12/2026.
        "SRAG_HOSPITALIZADO", "ATENDIMENTO_ANTIRRABICO", "DIFTERIA", "TETANO_ACIDENTAL",
        "TETANO_NEONATAL", "HANTAVIROSE", "PESTE", "PFA_POLIOMIELITE", "FEBRE_NILO",
        "DRT_LER_DORT", "DRT_PAIR", "DRT_PNEUMOCONIOSE", "DRT_CANCER",
        "DRT_DERMATOSES", "DRT_TRANSTORNO_MENTAL", "ESUS_SINAN",
        // 20/12/2026
        "ROTAVIRUS", "CORRIMENTO_URETRAL", "EPIZOOTIA", "MPOX_INVESTIGACAO", "ESAVI", "ANOMALIA_CONGENITA"
    );

    @GET
    public Response listar(@QueryParam("unidade") String unidade) {
        if (unidade == null || unidade.isBlank()) return Response.status(Response.Status.BAD_REQUEST).entity("{\"erro\":\"Unidade obrigatoria\"}").build();
        return Response.ok(service.listarPorUnidade(unidade)).build();
    }

    /** Mesmas permissoes da visao do municipio no mapa epidemiologico. */
    private static final java.util.List<String> PERFIS_MUNICIPIO = java.util.List.of("pvigilanciaepidemiologica", "pccih", "kadm");

    @Context ContainerRequestContext requestContext;
    @Inject SecurityPermissionService securityPermissionService;

    /**
     * Analise de casos do municipio: fichas de todas as unidades desde a data pedida (padrao: 1o de janeiro de
     * dois anos atras, para o ano anterior ter com o que comparar), sem dados que identifiquem o paciente.
     * Liberado so para vigilancia epidemiologica, CCIH e administracao; os demais recebem 403.
     */
    @GET
    @Path("municipio")
    public Response listarMunicipio(@QueryParam("desde") String desde) {
        AuthenticatedUser usuario;
        try {
            usuario = securityPermissionService.resolve(requestContext);
        } catch (RuntimeException semSessao) {
            usuario = null;
        }
        if (usuario == null || !usuario.hasAnyPermission(PERFIS_MUNICIPIO)) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(java.util.Map.of("erro", "A visao do municipio e liberada para vigilancia epidemiologica, CCIH e administracao.")).build();
        }
        java.time.LocalDate inicio;
        try {
            inicio = desde == null || desde.isBlank()
                    ? java.time.LocalDate.now().minusYears(2).withDayOfYear(1)
                    : java.time.LocalDate.parse(desde.trim());
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(java.util.Map.of("erro", "Data invalida (use aaaa-MM-dd)")).build();
        }
        if (inicio.isBefore(java.time.LocalDate.of(2000, 1, 1))) inicio = java.time.LocalDate.of(2000, 1, 1);
        java.util.Map<String, Object> resposta = service.listarMunicipio(inicio);
        LOG.infof("Analise SINAN do municipio consultada: matricula=%s, unidade=%s, desde=%s, fichas=%s",
                usuario.matricula(), usuario.unidade(), inicio, resposta.get("total"));
        return Response.ok(resposta).build();
    }

    @POST
    public Response salvar(NotificacaoSinanDto dto) {
        if (dto == null || dto.getTipo() == null || dto.getTipo().isBlank() || dto.getDados() == null || dto.getDados().isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("{\"erro\":\"Tipo e dados da notificacao sao obrigatorios\"}").build();
        }
        if (!TIPOS_VALIDOS.contains(dto.getTipo())) {
            return Response.status(Response.Status.BAD_REQUEST).entity("{\"erro\":\"Tipo de notificacao invalido\"}").build();
        }
        try {
            NotificacaoSinan item = service.salvar(dto);
            return Response.status(Response.Status.CREATED).entity(item).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(java.util.Map.of("erro", e.getMessage())).build();
        }
    }

    @PUT
    @Path("{id}")
    public Response atualizar(@PathParam("id") Long id, NotificacaoSinanDto dto) {
        if (dto == null || dto.getDados() == null || dto.getDados().isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("{\"erro\":\"Dados da notificacao sao obrigatorios\"}").build();
        }
        try {
            NotificacaoSinan item = service.atualizar(id, dto);
            if (item == null) {
                return Response.status(Response.Status.NOT_FOUND).entity("{\"erro\":\"Notificacao nao encontrada\"}").build();
            }
            return Response.ok(item).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(java.util.Map.of("erro", e.getMessage())).build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(java.util.Map.of("erro", e.getMessage())).build();
        }
    }

    @DELETE
    @Path("{id}")
    public Response excluir(@PathParam("id") Long id) {
        try {
            boolean removido = service.excluir(id);
            if (!removido) {
                return Response.status(Response.Status.NOT_FOUND).entity("{\"erro\":\"Notificacao nao encontrada\"}").build();
            }
            return Response.noContent().build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(java.util.Map.of("erro", e.getMessage())).build();
        }
    }
}
