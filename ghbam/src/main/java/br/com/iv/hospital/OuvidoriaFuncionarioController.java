package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import java.util.List;
import java.util.Map;

/** "Falar com a Ouvidoria": qualquer pessoa com login registra e ve so as proprias manifestacoes identificadas. */
@Path("ouvidoria-funcionario")
public class OuvidoriaFuncionarioController extends HospControle {

    @Inject
    OuvidoriaService service;

    @POST
    public Map<String, Object> registrar(Map<String, Object> corpo) {
        return service.registrarFuncionario(atorLogado(), new Entrada(corpo));
    }

    @GET
    @Path("minhas")
    public List<Map<String, Object>> minhas() {
        return service.minhas(atorLogado());
    }
}
