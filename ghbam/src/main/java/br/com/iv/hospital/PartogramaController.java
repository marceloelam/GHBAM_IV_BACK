package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.List;
import java.util.Map;

@Path("partograma")
public class PartogramaController extends HospControle {

    static final List<String> ACESSO = List.of("ppartograma", "kmedico", "kenfermagem", "kadm");

    @Inject
    PartogramaService service;

    @GET
    public List<Map<String, Object>> lista() {
        return service.lista(ator(ACESSO));
    }

    @GET
    @Path("{id}")
    public Map<String, Object> detalhe(@PathParam("id") long id) {
        return service.detalhe(ator(ACESSO), id);
    }

    /** O que o sistema ja sabe desta gestacao: pre-natal, partograma anterior, admissao do RN e parto registrado. */
    @GET
    @Path("historia/{bam}")
    public Map<String, Object> historia(@PathParam("bam") int bam) {
        return service.historia(ator(ACESSO), bam);
    }

    private Ator assistencia() {
        Ator a = ator(ACESSO);
        a.exigir("O partograma é preenchido pelo médico ou pelo enfermeiro.", "kmedico", "kenfermagem");
        return a;
    }

    @POST
    public Map<String, Object> abrir(Map<String, Object> corpo) {
        return service.abrir(assistencia(), new Entrada(corpo));
    }

    @POST
    @Path("{id}/registros")
    public Map<String, Object> registrar(@PathParam("id") long id, Map<String, Object> corpo) {
        return service.registrar(assistencia(), id, new Entrada(corpo));
    }

    @POST
    @Path("{id}/registros/{registro}/anular")
    public Map<String, Object> anular(@PathParam("id") long id, @PathParam("registro") long registro, Map<String, Object> corpo) {
        return service.anular(assistencia(), id, registro, new Entrada(corpo));
    }

    @POST
    @Path("{id}/expulsivo")
    public Map<String, Object> expulsivo(@PathParam("id") long id, Map<String, Object> corpo) {
        return service.expulsivo(assistencia(), id, new Entrada(corpo));
    }

    @POST
    @Path("{id}/encerrar")
    public Map<String, Object> encerrar(@PathParam("id") long id, Map<String, Object> corpo) {
        return service.encerrar(assistencia(), id, new Entrada(corpo));
    }
}
