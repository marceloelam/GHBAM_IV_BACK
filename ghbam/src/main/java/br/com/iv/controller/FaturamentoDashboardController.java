package br.com.iv.controller;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;

import br.com.iv.dto.UnidadeResumoDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.FaturamentoCompetenciaService;
import br.com.iv.service.FaturamentoGestaoMunicipalService;
import br.com.iv.service.FaturamentoProducaoService;

@Path("faturamento/dashboard")
@Produces(MediaType.APPLICATION_JSON)
public class FaturamentoDashboardController {

    @Context
    ContainerRequestContext context;

    @Inject
    FaturamentoProducaoService producaoService;

    @Inject
    FaturamentoCompetenciaService competenciaService;

    @Inject
    FaturamentoGestaoMunicipalService gestaoMunicipalService;

    private AuthenticatedUser user() {
        Object u = context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser a) || !a.hasAnyPermission(List.of("kfaturamento", "kadm"))) {
            throw new ForbiddenException();
        }
        return a;
    }

    @GET
    public Map<String, Object> dashboard(@QueryParam("idcompetencia") Integer idcompetencia,
            @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = user();
        return producaoService.montarDashboard(idcompetencia, unidadeDoDashboard(u, unidade));
    }


    // Painel de fechamento (substitui a esteira de 6 etapas como porta de entrada do
    // modulo). Uma chamada devolve tudo que a tela precisa.
    @GET
    @Path("painel")
    public Map<String, Object> painel(@QueryParam("idcompetencia") Integer idcompetencia,
            @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = user();
        return producaoService.montarPainel(idcompetencia, unidadeDoDashboard(u, unidade));
    }
    // Acompanhamento do robo do faturamento (tela unica): o que ele fez nas ultimas
    // rodadas, tirado da auditoria (acoes AUTOMACAO_*), e o que esta ligado. So leitura.
    @GET
    @Path("robo")
    public Map<String, Object> robo(@QueryParam("unidade") String unidade) {
        AuthenticatedUser u = user();
        String alvo = unidadeDoDashboard(u, unidade);
        List<br.com.iv.entity.FaturamentoAuditoria> ultimas = (alvo == null || alvo.isBlank()
                ? br.com.iv.entity.FaturamentoAuditoria.find("acao like 'AUTOMACAO%' order by criadoEm desc")
                : br.com.iv.entity.FaturamentoAuditoria.find(
                        "acao like 'AUTOMACAO%' and upper(unidade) = ?1 order by criadoEm desc", alvo.toUpperCase()))
                .page(0, 15).list();
        List<Map<String, Object>> eventos = new java.util.ArrayList<>();
        for (br.com.iv.entity.FaturamentoAuditoria a : ultimas) {
            Map<String, Object> e = new java.util.LinkedHashMap<>();
            e.put("quando", a.getCriadoEm());
            e.put("acao", a.getAcao());
            e.put("status", a.getStatus());
            e.put("competencia", a.getValorNovo());
            e.put("motivo", a.getMotivo());
            e.put("detalhes", a.getDetalhes());
            eventos.add(e);
        }
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("eventos", eventos);
        r.put("tarefas", automacaoJob.tarefasLigadas());
        r.put("pedidoPendente", automacaoJob.pedidoPendente(alvo));
        // Etapa em andamento (null = parado): a tela acende a chave e mostra o texto.
        // So a da unidade consultada (ou a da madrugada, que passa por todas).
        Map<String, Object> andamento = automacaoJob.andamento();
        Object unidadeEtapa = andamento == null ? null : andamento.get("unidade");
        boolean daUnidade = andamento != null && (unidadeEtapa == null || alvo == null || alvo.isBlank()
                || alvo.equalsIgnoreCase(String.valueOf(unidadeEtapa).trim()));
        r.put("andamento", daUnidade ? andamento : null);
        return r;
    }

    // Sempre a unidade logada (do token), nunca uma vinda da tela: o robo manual
    // so mexe no faturamento de quem pediu.
    @jakarta.ws.rs.POST
    @Path("robo/executar")
    public Map<String, Object> executarRobo() {
        AuthenticatedUser u = user();
        String unidade = u == null ? null : u.unidade();
        if (unidade == null || unidade.isBlank()) {
            throw new jakarta.ws.rs.BadRequestException("Unidade do usuário não identificada.");
        }
        automacaoJob.pedirExecucao(unidade);
        return Map.of("agendado", true, "unidade", unidade);
    }

    @Inject
    br.com.iv.scheduler.FaturamentoAutomacaoJob automacaoJob;

    // Fase 6 - visao "todas as unidades" (secao 40 do escopo).
    @GET
    @Path("unidades")
    public List<UnidadeResumoDto> resumoPorUnidade(@QueryParam("idcompetencia") int idcompetencia,
            @QueryParam("unidade") String unidade) {
        AuthenticatedUser u = user();
        return gestaoMunicipalService.resumoPorUnidade(idcompetencia, unidadeDaGestao(u, unidade));
    }

    private String unidadeRestrita(AuthenticatedUser user) {
        if (user == null || user.hasPermission("kadm")) {
            return null;
        }
        return user.unidade();
    }

    private String unidadeDaGestao(AuthenticatedUser user, String unidadeSolicitada) {
        if (user == null || !user.hasPermission("kadm")) {
            return user == null ? null : user.unidade();
        }
        return unidadeSolicitada == null || unidadeSolicitada.isBlank() ? null : unidadeSolicitada;
    }

    private String unidadeDoDashboard(AuthenticatedUser user, String unidadeSolicitada) {
        if (user == null || !user.hasPermission("kadm")) {
            return user == null ? null : user.unidade();
        }
        return unidadeSolicitada;
    }
}
