package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.List;
import java.util.Map;

@Path("regulacao-externa")
public class RegulacaoExternaController extends HospControle {

    static final List<String> ACESSO = List.of("pregulacaoexterna", "kadm");

    @Inject
    RegulacaoExternaService service;

    @GET
    public List<Map<String, Object>> lista() {
        return service.lista(ator(ACESSO));
    }

    @GET
    @Path("{id}/eventos")
    public List<Map<String, Object>> eventos(@PathParam("id") long id) {
        return service.eventos(ator(ACESSO), id);
    }

    @POST
    public List<Map<String, Object>> criar(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.criar(a, new Entrada(corpo));
        return service.lista(a);
    }

    @POST
    @Path("{id}/situacao")
    public List<Map<String, Object>> atualizar(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.atualizar(a, id, new Entrada(corpo));
        return service.lista(a);
    }

    @POST
    @Path("importar")
    public Map<String, Object> importar(Map<String, Object> corpo) {
        return service.importar(ator(ACESSO), new Entrada(corpo));
    }
}
