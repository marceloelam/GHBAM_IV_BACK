package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("hemoterapia")
public class HemoterapiaController extends HospControle {

    static final List<String> ASSISTENCIA = List.of("phemoterapia", "phemoagencia", "kmedico", "kenfermagem", "ktcenfermagem", "kadm");
    static final List<String> AGENCIA = List.of("phemoagencia", "kadm");

    @Inject
    HemoterapiaService service;

    private Map<String, Object> painelDe(Ator a) {
        Map<String, Object> r = service.painel(a);
        ((List<?>) r.get("transfusoes")).forEach(t -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) t;
            m.put("alertas", service.alertas(m));
        });
        return r;
    }

    @GET
    @Path("painel")
    public Map<String, Object> painel() {
        return painelDe(ator(ASSISTENCIA));
    }

    @GET
    @Path("estoque")
    public List<Map<String, Object>> estoque() {
        return service.estoque(ator(ASSISTENCIA));
    }

    @POST
    @Path("estoque")
    public List<Map<String, Object>> receber(Map<String, Object> corpo) {
        Ator a = ator(AGENCIA);
        service.receberBolsa(a, new Entrada(corpo));
        return service.estoque(a);
    }

    @POST
    @Path("estoque/{id}/baixar")
    public List<Map<String, Object>> baixar(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(AGENCIA);
        service.baixarBolsa(a, id, new Entrada(corpo));
        return service.estoque(a);
    }

    @POST
    @Path("requisicoes")
    public Map<String, Object> requisitar(Map<String, Object> corpo) {
        Ator a = ator(ASSISTENCIA);
        service.requisitar(a, new Entrada(corpo));
        return painelDe(a);
    }

    @POST
    @Path("requisicoes/{id}/{acao}")
    public Map<String, Object> requisicao(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        Entrada e = new Entrada(corpo);
        Ator a = ator("amostra".equals(acao) || "cancelar".equals(acao) ? ASSISTENCIA : AGENCIA);
        switch (acao) {
            case "amostra" -> service.amostra(a, id, e);
            case "tipagem" -> service.tipagem(a, id, e);
            case "reservar" -> service.reservar(a, id, e);
            case "encerrar" -> service.encerrarRequisicao(a, id);
            case "cancelar" -> {
                a.exigir("Cancelar é do médico ou da agência.", "kmedico", "phemoagencia", "kadm");
                service.cancelarRequisicao(a, id, e);
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        return painelDe(a);
    }

    @POST
    @Path("transfusoes/{id}/reacao")
    public Map<String, Object> reacao(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ASSISTENCIA);
        service.reacao(a, id, new Entrada(corpo));
        return painelDe(a);
    }

    @POST
    @Path("transfusoes/{id}/{acao}")
    public Map<String, Object> agir(@PathParam("id") long id, @PathParam("acao") String acao, Map<String, Object> corpo) {
        Ator a = ator(ASSISTENCIA);
        service.agir(a, id, acao, new Entrada(corpo));
        return painelDe(a);
    }

    @GET
    @Path("hemovigilancia")
    public Map<String, Object> hemovigilancia(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.hemovigilancia(ator(AGENCIA), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @POST
    @Path("reacoes/{id}/notivisa")
    public Map<String, Object> notivisa(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(AGENCIA);
        service.notivisa(a, id, new Entrada(corpo));
        return Map.of("ok", true);
    }
}
