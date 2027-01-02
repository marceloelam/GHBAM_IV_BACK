package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("custos")
public class CustosController extends HospControle {

    static final List<String> ACESSO = List.of("pcustos", "kadm");

    @Inject
    CustosService service;

    @GET
    @Path("cadastro")
    public Map<String, Object> cadastro() {
        return service.cadastro(ator(ACESSO));
    }

    @POST
    @Path("centros")
    public Map<String, Object> salvarCentro(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.salvarCentro(a, new Entrada(corpo));
        return service.cadastro(a);
    }

    @POST
    @Path("centros/{id}/rateio")
    public Map<String, Object> rateio(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.salvarRateio(a, id, new Entrada(corpo));
        return service.cadastro(a);
    }

    @GET
    @Path("lancamentos")
    public List<Map<String, Object>> lancamentos(@QueryParam("competencia") String competencia) {
        return service.lancamentos(ator(ACESSO), HospPeriodo.competencia(competencia));
    }

    @POST
    @Path("lancamentos")
    public List<Map<String, Object>> lancar(@QueryParam("competencia") String competencia, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        String c = HospPeriodo.competencia(competencia);
        service.lancar(a, c, new Entrada(corpo));
        return service.lancamentos(a, c);
    }

    @POST
    @Path("lancamentos/{id}/estornar")
    public Map<String, Object> estornar(@PathParam("id") long id) {
        service.estornar(ator(ACESSO), id);
        return Map.of("ok", true);
    }

    @POST
    @Path("producao")
    public Map<String, Object> producao(@QueryParam("competencia") String competencia, Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        String c = HospPeriodo.competencia(competencia);
        service.producao(a, c, new Entrada(corpo));
        return service.apuracao(a, c);
    }

    @GET
    @Path("apuracao")
    public Map<String, Object> apuracao(@QueryParam("competencia") String competencia) {
        return service.apuracao(ator(ACESSO), HospPeriodo.competencia(competencia));
    }

    @GET
    @Path("pacientes")
    public Map<String, Object> pacientes(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.pacientes(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @GET
    @Path("diarias")
    public List<Map<String, Object>> diarias() {
        return service.diariasInformadas(ator(ACESSO));
    }

    @POST
    @Path("diarias")
    public List<Map<String, Object>> salvarDiarias(Map<String, Object> corpo) {
        Ator a = ator(ACESSO);
        service.salvarDiarias(a, new Entrada(corpo));
        return service.diariasInformadas(a);
    }
}
