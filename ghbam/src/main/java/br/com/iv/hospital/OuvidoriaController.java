package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("ouvidoria")
public class OuvidoriaController extends HospControle {

    static final List<String> ACESSO = List.of("pouvidoria", "kadm");

    @Inject
    OuvidoriaService service;

    @GET
    public List<Map<String, Object>> lista() {
        return service.lista(ator(ACESSO));
    }

    @GET
    @Path("indicadores")
    public Map<String, Object> indicadores(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.indicadores(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @GET
    @Path("{id}")
    public Map<String, Object> detalhe(@PathParam("id") long id) {
        return service.detalhe(ator(ACESSO), id);
    }

    @POST
    public Map<String, Object> registrar(Map<String, Object> corpo) {
        return service.registrar(ator(ACESSO), new Entrada(corpo));
    }

    /** So registra no log: a lista ja esta na tela de quem imprime. */
    @POST
    @Path("impressao")
    public Map<String, Object> imprimirLista(Map<String, Object> corpo) {
        service.imprimirLista(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("pesquisas")
    public Map<String, Object> pesquisar(Map<String, Object> corpo) {
        service.pesquisar(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("{id}/{acao}")
    public Map<String, Object> agir(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        return service.agir(ator(ACESSO), id, acao, new Entrada(corpo));
    }
}
