package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

/** Relatorios dos servicos hospitalares num lugar so, para a administracao. Somente leitura. */
@Path("relatorios-hospitalares")
public class RelatoriosHospitalaresController extends HospControle {

    /** Sem kadm de proposito: reune custo, ouvidoria e dados clinicos, entao so entra quem tem a chave marcada. */
    static final List<String> ACESSO = List.of("prelatorioshospitalares");

    @Inject
    RelatoriosHospitalaresService service;

    @GET
    public List<Map<String, Object>> resumo(@QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.resumo(ator(ACESSO), HospPeriodo.de(de), HospPeriodo.ate(ate));
    }

    @GET
    @Path("{servico}")
    public Map<String, Object> relatorio(@PathParam("servico") String servico, @QueryParam("de") String de, @QueryParam("ate") String ate) {
        return service.relatorio(ator(ACESSO), servico, HospPeriodo.de(de), HospPeriodo.ate(ate));
    }
}
