package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.List;
import java.util.Map;

/** Alerta de acao pendente da ouvidoria, so para quem tem a chave de ser notificado. */
@Path("ouvidoria-alerta")
public class OuvidoriaAlertaController extends HospControle {

    static final List<String> ACESSO = List.of("pouvidorianotifica");

    @Inject
    OuvidoriaService service;

    @GET
    public List<Map<String, Object>> alertas() {
        return service.alertas(ator(ACESSO));
    }

    @POST
    @Path("{id}/ciencia")
    public Map<String, Object> ciencia(@PathParam("id") long id, Map<String, Object> corpo) {
        service.ciencia(ator(ACESSO), id, new Entrada(corpo));
        return Map.of("ok", true);
    }
}
