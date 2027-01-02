package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("engenharia-clinica")
public class EngClinicaController extends HospControle {

    static final List<String> CHAMADO = List.of("pengclinica", "pengchamado", "kadm");
    static final List<String> GESTAO = List.of("pengclinica", "kadm");

    @Inject
    EngClinicaService service;

    @GET
    @Path("equipamentos")
    public List<Map<String, Object>> equipamentos() {
        return service.equipamentos(ator(CHAMADO));
    }

    @POST
    @Path("equipamentos")
    public List<Map<String, Object>> salvar(Map<String, Object> corpo) {
        Ator a = ator(GESTAO);
        service.salvar(a, new Entrada(corpo));
        return service.equipamentos(a);
    }

    @GET
    @Path("patrimonio")
    public List<Map<String, Object>> patrimonio() {
        return service.patrimonio(ator(GESTAO));
    }

    @POST
    @Path("patrimonio")
    public Map<String, Object> importar(Map<String, Object> corpo) {
        return Map.of("incluidos", service.importar(ator(GESTAO), new Entrada(corpo)));
    }

    @GET
    @Path("ordens")
    public List<Map<String, Object>> ordens() {
        return service.ordens(ator(CHAMADO));
    }

    @POST
    @Path("ordens")
    public List<Map<String, Object>> abrir(Map<String, Object> corpo) {
        Ator a = ator(CHAMADO);
        service.abrir(a, new Entrada(corpo));
        return service.ordens(a);
    }

    @POST
    @Path("ordens/{id}/{acao}")
    public List<Map<String, Object>> agir(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        Ator a = ator(GESTAO);
        service.agir(a, id, acao, new Entrada(corpo));
        return service.ordens(a);
    }

    @GET
    @Path("pecas")
    public Map<String, Object> pecas() {
        return service.pecas(ator(GESTAO));
    }

    @GET
    @Path("indicadores")
    public Map<String, Object> indicadores(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.indicadores(ator(GESTAO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }
}
