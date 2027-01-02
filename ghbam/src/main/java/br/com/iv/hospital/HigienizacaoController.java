package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Path("higienizacao-leito")
public class HigienizacaoController extends HospControle {

    static final List<String> EQUIPE = List.of("phigienizacao", "phigienizacaogestao", "kenfermagem", "pnir", "kadm");
    static final List<String> GESTAO = List.of("phigienizacaogestao", "kadm");
    /** Quem aloca paciente precisa saber que o leito ainda nao foi liberado. */
    static final List<String> SITUACAO = List.of("phigienizacao", "phigienizacaogestao", "kenfermagem", "ktcenfermagem", "kmedico",
            "krecepcao", "pnir", "penfermariaseleitos", "kadm");

    @Inject
    HigienizacaoService service;

    @GET
    @Path("painel")
    public Map<String, Object> painel() {
        Ator a = ator(EQUIPE);
        service.sincronizar(a.unidade());
        return service.painel(a);
    }

    @GET
    @Path("situacao")
    public List<Map<String, Object>> situacao() {
        Ator a = ator(SITUACAO);
        return service.situacao(a.unidade());
    }

    @GET
    @Path("indicadores")
    public Map<String, Object> indicadores(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.indicadores(ator(GESTAO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @POST
    @Path("config")
    public Map<String, Object> configurar(Map<String, Object> corpo) {
        return service.configurar(ator(GESTAO), new Entrada(corpo));
    }

    @POST
    public Map<String, Object> solicitar(Map<String, Object> corpo) {
        return service.solicitar(ator(EQUIPE), new Entrada(corpo));
    }

    @POST
    @Path("{id}/{acao}")
    public Map<String, Object> agir(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        return service.agir(ator(EQUIPE), id, acao, new Entrada(corpo));
    }
}
