package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("lavanderia")
public class LavanderiaController extends HospControle {

    static final List<String> ACESSO = List.of("plavanderia", "kadm");

    @Inject
    LavanderiaService service;

    @GET
    public Map<String, Object> painel(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.painel(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @POST
    @Path("pecas")
    public Map<String, Object> peca(Map<String, Object> corpo) {
        service.peca(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("almoxarifado/receber")
    public Map<String, Object> receber(Map<String, Object> corpo) {
        service.receber(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("almoxarifado/dispensar")
    public Map<String, Object> dispensar(Map<String, Object> corpo) {
        service.dispensar(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }

    @POST
    @Path("movimentos")
    public Map<String, Object> mover(Map<String, Object> corpo) {
        service.mover(ator(ACESSO), new Entrada(corpo));
        return Map.of("ok", true);
    }
}
