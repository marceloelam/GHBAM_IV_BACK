package br.com.iv.hospital;

import io.vertx.ext.web.RoutingContext;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import java.util.List;
import java.util.Map;

/** Pagina publica da ouvidoria (sem login, liberada no RbacRequestFilter). Protocolo e chave so no corpo, nunca na URL. */
@Path("ouvidoria-publica")
public class OuvidoriaPublicaController {

    @Inject
    OuvidoriaService service;
    @Inject
    OuvidoriaLimite limite;

    @GET
    @Path("unidades")
    public List<Map<String, Object>> unidades() {
        return service.unidades();
    }

    @POST
    public Map<String, Object> registrar(Map<String, Object> corpo, @Context RoutingContext contexto) {
        String ip = ip(contexto);
        limite.exigir("envio:", ip, OuvidoriaLimite.ENVIOS);
        Map<String, Object> r = service.registrarPublica(new Entrada(corpo));
        limite.contar("envio:", ip);
        return r;
    }

    @POST
    @Path("acompanhar")
    public Map<String, Object> acompanhar(Map<String, Object> corpo, @Context RoutingContext contexto) {
        String ip = ip(contexto);
        limite.exigir("chave:", ip, OuvidoriaLimite.CHAVES_ERRADAS);
        try {
            return service.acompanhar(new Entrada(corpo));
        } catch (HospErro e) {
            limite.contar("chave:", ip);
            throw e;
        }
    }

    // Endereco da conexao: o Quarkus so aceita o do cabecalho quando vem de proxy confiavel.
    private static String ip(RoutingContext c) {
        return c == null || c.request() == null || c.request().remoteAddress() == null ? "-" : String.valueOf(c.request().remoteAddress().host());
    }
}
