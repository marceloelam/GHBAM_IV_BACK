package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("residuos")
public class ResiduosController extends HospControle {

    static final List<String> ACESSO = List.of("presiduos", "kadm");

    @Inject
    ResiduosService service;

    @GET
    public Map<String, Object> painel(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.painel(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @POST
    @Path("pesagens")
    public Map<String, Object> pesar(Map<String, Object> corpo) {
        service.pesar(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("coletas")
    public Map<String, Object> coletar(Map<String, Object> corpo) {
        service.coletar(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("coletas/{id}/certificado")
    public Map<String, Object> certificado(@PathParam("id") long id, Map<String, Object> corpo) {
        service.certificado(ator(ACESSO), id, new Entrada(corpo));
        return Map.of("ok", true);
    }
}
