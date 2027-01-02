package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.List;
import java.util.Map;

@Path("quimioterapia")
public class QuimioterapiaController extends HospControle {

    /** Alem desta permissao, cada etapa exige a da categoria (medico, farmaceutico ou enfermagem). */
    static final List<String> ACESSO = List.of("pquimioterapia", "kadm");

    @Inject
    QuimioterapiaService service;

    @GET
    @Path("protocolos")
    public List<Map<String, Object>> protocolos() {
        return service.protocolos(ator(ACESSO));
    }

    @POST
    @Path("protocolos")
    public List<Map<String, Object>> salvarProtocolo(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.salvarProtocolo(a, new Entrada(corpo));
        return service.protocolos(a);
    }

    @POST
    @Path("protocolos/{id}/{acao}")
    public List<Map<String, Object>> decidirProtocolo(@PathParam("id") long id, @PathParam("acao") String acao) {
        Ator a = ator(ACESSO);
        service.decidirProtocolo(a, id, acao);
        return service.protocolos(a);
    }

    @GET
    @Path("planos")
    public List<Map<String, Object>> planos() {
        return service.planos(ator(ACESSO));
    }

    @POST
    @Path("planos")
    public List<Map<String, Object>> abrirPlano(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.abrirPlano(a, new Entrada(corpo));
        return service.planos(a);
    }

    @POST
    @Path("planos/{id}/encerrar")
    public List<Map<String, Object>> encerrarPlano(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.encerrarPlano(a, id, new Entrada(corpo));
        return service.planos(a);
    }

    @GET
    @Path("ciclos")
    public List<Map<String, Object>> ciclos() {
        return service.ciclos(ator(ACESSO));
    }

    @POST
    @Path("ciclos")
    public Map<String, Object> prescrever(Map<String, Object> corpo) {
        return service.prescrever(ator(ACESSO), new Entrada(corpo));
    }

    @POST
    @Path("ciclos/{id}/{acao}")
    public List<Map<String, Object>> agir(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.agir(a, id, acao, new Entrada(corpo));
        return service.ciclos(a);
    }
}
