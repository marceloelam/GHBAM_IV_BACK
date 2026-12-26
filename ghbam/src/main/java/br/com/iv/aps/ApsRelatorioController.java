package br.com.iv.aps;

import static br.com.iv.aps.ApsHttp.ACS;
import static br.com.iv.aps.ApsHttp.APS;
import static br.com.iv.aps.ApsHttp.GESTAO;
import static br.com.iv.aps.ApsHttp.VACINA;
import static br.com.iv.aps.ApsHttp.executar;
import static br.com.iv.aps.ApsHttp.pode;
import static br.com.iv.aps.ApsHttp.proibido;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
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
 * GHBAM APS - relatorios (consolidados, producao, gerenciais), acompanhamentos e indicadores.
 */
@Path("api/aps/relatorios")
@Produces(MediaType.APPLICATION_JSON)
// Sem unidade usa a da sessao (ApsHttp.unidade): unidade vazia nao e' "todas".
@br.com.iv.security.UnidadePadraoSessao
public class ApsRelatorioController {

    @Inject
    SecurityPermissionService sps;
    @Inject
    ApsRelatorioService relatorios;
    @Inject
    br.com.iv.service.AuditoriaAcaoServidor auditoria;

    @Context
    ContainerRequestContext ctx;

    private AuthenticatedUser u() {
        return ApsHttp.usuario(ctx, sps);
    }

    private String unidade(String informada) {
        return ApsHttp.unidade(ctx, u(), informada);
    }

    private static LocalDate de(String s) {
        return ApsHttp.data(s, LocalDate.now().withDayOfMonth(1));
    }

    private static LocalDate ate(String s) {
        return ApsHttp.data(s, LocalDate.now());
    }

    @GET
    @Path("/acompanhamento")
    public Response acompanhamento(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe,
            @QueryParam("microarea") String microarea, @QueryParam("condicao") String condicao, @QueryParam("codigo") String codigo,
            @QueryParam("idadeMin") Integer idadeMin, @QueryParam("idadeMax") Integer idadeMax, @QueryParam("sexo") Integer sexo,
            @QueryParam("semAtendimentoDias") Integer semDias) {
        if (!pode(u(), APS, GESTAO, ACS)) {
            return proibido("Acompanhamentos");
        }
        return executar(() -> relatorios.listaTematica(unidade(unidade), idEquipe, microarea, condicao, codigo, idadeMin, idadeMax,
                sexo, semDias));
    }

    @GET
    @Path("/vinculados")
    public Response vinculados(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe,
            @QueryParam("microarea") String microarea) {
        if (!pode(u(), APS, GESTAO, ACS)) {
            return proibido("Acompanhamentos");
        }
        return executar(() -> relatorios.cidadaosVinculados(unidade(unidade), idEquipe, microarea));
    }

    @GET
    @Path("/consolidado/individual")
    public Response consolidadoIndividual(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe,
            @QueryParam("microarea") String microarea) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.consolidadoCadastroIndividual(unidade(unidade), idEquipe, microarea));
    }

    @GET
    @Path("/consolidado/domiciliar")
    public Response consolidadoDomiciliar(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe,
            @QueryParam("microarea") String microarea) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.consolidadoDomiciliar(unidade(unidade), idEquipe, microarea));
    }

    @GET
    @Path("/territorio")
    public Response territorio(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe) {
        if (!pode(u(), GESTAO, APS, ACS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.situacaoTerritorio(unidade(unidade), idEquipe));
    }

    /** Faturamento da APS (SISAB) por competencia: competencia=aaaa-mm (padrao: mes atual). */
    @GET
    @Path("/faturamento")
    public Response faturamento(@QueryParam("competencia") String competencia) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        LocalDate inicio = competencia != null && competencia.matches("\\d{4}-\\d{2}")
                ? LocalDate.parse(competencia + "-01") : LocalDate.now();
        return executar(() -> relatorios.faturamento(unidade(null), inicio));
    }

    @GET
    @Path("/producao/resumo")
    public Response resumo(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate,
            @QueryParam("idEquipe") Long idEquipe) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.resumoProducao(unidade(unidade), de(de), ate(ate), idEquipe));
    }

    @GET
    @Path("/producao/profissionais")
    public Response porProfissional(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate,
            @QueryParam("tipo") Integer tipo, @QueryParam("idEquipe") Long idEquipe) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.producaoPorProfissional(unidade(unidade), de(de), ate(ate), tipo, idEquipe));
    }

    @GET
    @Path("/producao/tipo/{tipo}")
    public Response detalhada(@PathParam("tipo") int tipo, @QueryParam("unidade") String unidade, @QueryParam("de") String de,
            @QueryParam("ate") String ate, @QueryParam("idEquipe") Long idEquipe) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.producaoDetalhada(unidade(unidade), de(de), ate(ate), tipo, idEquipe));
    }

    @GET
    @Path("/vacinacao")
    public Response vacinacao(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate) {
        if (!pode(u(), GESTAO, VACINA)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.vacinacao(unidade(unidade), de(de), ate(ate)));
    }

    @GET
    @Path("/absenteismo")
    public Response absenteismo(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.absenteismo(unidade(unidade), de(de), ate(ate)));
    }

    @GET
    @Path("/atendimentos")
    public Response atendimentos(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.atendimentos(unidade(unidade), de(de), ate(ate)));
    }

    @GET
    @Path("/cuidado-compartilhado")
    public Response cuidado(@QueryParam("unidade") String unidade, @QueryParam("de") String de, @QueryParam("ate") String ate) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Relatorios");
        }
        return executar(() -> relatorios.cuidadoCompartilhado(unidade(unidade), de(de), ate(ate)));
    }

    @GET
    @Path("/indicadores")
    public Response indicadores(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Indicadores");
        }
        return executar(() -> relatorios.indicadores(unidade(unidade), idEquipe));
    }

    /** Equipes que pararam de registrar/transmitir e ACS sem visita (tela Hoje). */
    @GET
    @Path("/alertas-envio")
    public Response alertasEnvio(@QueryParam("unidade") String unidade) {
        if (!pode(u(), GESTAO, APS)) {
            return proibido("Alertas de envio");
        }
        return executar(() -> relatorios.alertasEnvio(unidade(unidade)));
    }

    /** Quem esta pendente numa boa pratica (C2-C7). ACS entra: a lista e' o roteiro de visitas da microarea. */
    @GET
    @Path("/busca-ativa")
    public Response buscaAtiva(@QueryParam("unidade") String unidade, @QueryParam("idEquipe") Long idEquipe,
            @QueryParam("microarea") String microarea, @QueryParam("indicador") String indicador, @QueryParam("letra") String letra) {
        if (!pode(u(), GESTAO, APS, ACS)) {
            return proibido("Busca ativa");
        }
        String und = unidade(unidade);
        return executar(() -> {
            Map<String, Object> r = relatorios.buscaAtiva(und, idEquipe, microarea, indicador, letra);
            // LGPD: lista nominal de cidadaos - registra quem consultou, o recorte e quantos nomes viu.
            auditoria.registrar("CONSULTOU_BUSCA_ATIVA", "APS", "relatorios/busca-ativa", 0, null,
                    recorte(r.get("indicador"), r.get("letra"), idEquipe, microarea)
                            + " cidadaos=" + (r.get("cidadaos") instanceof List<?> l ? l.size() : 0), und);
            return r;
        });
    }

    /**
     * Exportacao (CSV) e impressao do roteiro acontecem no navegador: o front avisa aqui para ficar no log.
     * body: { acao: EXPORTOU_CSV | IMPRIMIU_ROTEIRO, indicador, letra, microarea, quantidade }
     */
    @POST
    @Path("/busca-ativa/registro")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response registrarBuscaAtiva(Map<String, Object> body) {
        if (!pode(u(), GESTAO, APS, ACS)) {
            return proibido("Busca ativa");
        }
        Map<String, Object> b = body == null ? Map.of() : body;
        String acao = String.valueOf(b.get("acao"));
        if (!Set.of("EXPORTOU_CSV", "IMPRIMIU_ROTEIRO").contains(acao)) {
            return executar(() -> { throw new IllegalArgumentException("Ação de busca ativa inválida."); });
        }
        String und = unidade(null);
        auditoria.registrar(acao.equals("EXPORTOU_CSV") ? "EXPORTOU_BUSCA_ATIVA" : "IMPRIMIU_BUSCA_ATIVA", "APS", "relatorios/busca-ativa", 0, null,
                recorte(b.get("indicador"), b.get("letra"), null, b.get("microarea") == null ? null : String.valueOf(b.get("microarea")))
                        + " cidadaos=" + (b.get("quantidade") instanceof Number n ? n.intValue() : 0), und);
        return Response.noContent().build();
    }

    private static String recorte(Object indicador, Object letra, Long idEquipe, String microarea) {
        // So codigos curtos e numeros: nada digitado livremente vai para o texto do log.
        String ind = String.valueOf(indicador).replaceAll("[^A-Za-z0-9]", "");
        String le = String.valueOf(letra).replaceAll("[^A-Za-z]", "");
        String ma = microarea == null ? "" : microarea.replaceAll("[^0-9A-Za-z]", "");
        return "indicador=" + (ind.length() > 4 ? ind.substring(0, 4) : ind) + (le.isEmpty() ? "" : "(" + le.substring(0, 1) + ")")
                + (idEquipe == null ? "" : " equipe=" + idEquipe) + (ma.isEmpty() ? " microarea=todas" : " microarea=" + (ma.length() > 3 ? ma.substring(0, 3) : ma));
    }
}
