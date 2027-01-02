package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("hemodialise")
public class HemodialiseController extends HospControle {

    static final List<String> ACESSO = List.of("phemodialise", "kadm");

    @Inject
    HemodialiseService service;

    @GET
    public Map<String, Object> painel() {
        return service.painel(ator(ACESSO));
    }

    @GET
    @Path("indicadores")
    public Map<String, Object> indicadores(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.indicadores(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @POST
    @Path("pacientes")
    public Map<String, Object> salvarPaciente(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.salvarPaciente(a, new Entrada(corpo));
        return service.painel(a);
    }

    @POST
    @Path("sessoes")
    public Map<String, Object> iniciar(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.iniciar(a, new Entrada(corpo));
        return service.painel(a);
    }

    @POST
    @Path("sessoes/{id}/monitor")
    public Map<String, Object> monitorar(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.monitorar(a, id, new Entrada(corpo));
        return service.painel(a);
    }

    @POST
    @Path("sessoes/{id}/encerrar")
    public Map<String, Object> encerrar(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.encerrar(a, id, new Entrada(corpo));
        return service.painel(a);
    }

    @POST
    @Path("agua")
    public Map<String, Object> agua(Map<String, Object> corpo) {
        return service.agua(ator(ACESSO), new Entrada(corpo));
    }
}
