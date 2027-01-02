package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import org.jboss.logging.Logger;

@Path("lab-interface")
public class LabInterfaceController extends HospControle {

    private static final Logger LOG = Logger.getLogger(LabInterfaceController.class);
    static final List<String> BANCADA = List.of("plabinterface", "klaboratorio", "kadm");
    static final List<String> COLETA = List.of("plabinterface", "klaboratorio", "pcoleta", "kenfermagem", "ktcenfermagem", "kadm");
    static final List<String> CONFIGURAR = List.of("plabinterface", "kadm");

    @Inject
    LabInterfaceService service;

    /** Entrada dos aparelhos (tools/gateway-laboratorio): sem sessao, autenticada pela chave do aparelho. */
    @POST
    @Path("receber")
    @Consumes(MediaType.TEXT_PLAIN)
    @Produces(MediaType.TEXT_PLAIN)
    public Response receber(@HeaderParam("X-API-Key") String chave, String bruto) {
        Map<String, Object> aparelho = service.autenticar(chave);
        if (aparelho == null) return Response.status(401).entity("Chave do aparelho ausente ou inválida.").build();
        try {
            int n = service.receber(aparelho, bruto);
            return Response.ok("HL7".equals(aparelho.get("protocolo")) ? LabMensagem.ack(bruto, true, null) : "OK " + n).build();
        } catch (HospErro e) {
            LOG.warnf("Aparelho %s: mensagem recusada: %s", aparelho.get("id"), e.getMessage());
            return Response.status(422).entity("HL7".equals(aparelho.get("protocolo")) ? LabMensagem.ack(bruto, false, e.getMessage()) : e.getMessage()).build();
        }
    }

    @GET
    @Path("aparelhos")
    public List<Map<String, Object>> aparelhos() {
        return service.aparelhos(ator(BANCADA));
    }

    @POST
    @Path("aparelhos")
    public Map<String, Object> salvarAparelho(Map<String, Object> corpo) {
        return service.salvarAparelho(ator(CONFIGURAR), new Entrada(corpo));
    }

    @POST
    @Path("aparelhos/{id}/chave")
    public Map<String, Object> trocarChave(@PathParam("id") long id) {
        return service.trocarChave(ator(CONFIGURAR), id);
    }

    @POST
    @Path("aparelhos/{id}/exames")
    public List<Map<String, Object>> salvarExame(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(CONFIGURAR);
        service.salvarExame(a, id, new Entrada(corpo));
        return service.aparelhos(a);
    }

    @GET
    @Path("amostras")
    public List<Map<String, Object>> amostras() {
        return service.amostras(ator(COLETA));
    }

    @POST
    @Path("amostras")
    public Map<String, Object> novaAmostra(Map<String, Object> corpo) {
        return service.novaAmostra(ator(COLETA), new Entrada(corpo));
    }

    @POST
    @Path("amostras/{id}/recusar")
    public List<Map<String, Object>> recusar(@PathParam("id") long id, Map<String, Object> corpo) {
        Ator a = ator(BANCADA);
        service.recusarAmostra(a, id, new Entrada(corpo));
        return service.amostras(a);
    }

    @GET
    @Path("fila")
    public List<Map<String, Object>> fila() {
        return service.fila(ator(BANCADA));
    }

    @POST
    @Path("vincular")
    public List<Map<String, Object>> vincular(Map<String, Object> corpo) {
        Ator a = ator(BANCADA);
        service.vincular(a, new Entrada(corpo));
        return service.fila(a);
    }

    @POST
    @Path("rejeitar")
    public List<Map<String, Object>> rejeitar(Map<String, Object> corpo) {
        Ator a = ator(BANCADA);
        service.rejeitar(a, new Entrada(corpo));
        return service.fila(a);
    }

    @POST
    @Path("amostras/{id}/liberar")
    public Map<String, Object> liberar(@PathParam("id") long id, Map<String, Object> corpo) {
        return service.liberar(ator(BANCADA), id, new Entrada(corpo));
    }
}
