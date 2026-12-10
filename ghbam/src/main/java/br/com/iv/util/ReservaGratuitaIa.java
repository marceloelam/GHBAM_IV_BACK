package br.com.iv.util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import br.gov.secure.AppSecrets;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Saude da lista de reserva gratuita (OPENROUTER_MODELS). Os gratuitos do OpenRouter mudam o tempo todo:
 * saem do ar, deixam de ser gratuitos ou passam a treinar com os dados (o que o data_collection=deny recusa).
 *
 * - Testa cada modelo da lista com texto ficticio (nunca dado de paciente) e sempre com deny.
 * - 404 marca o modelo como inativo e o gateway passa a pula-lo; 200 reativa; 429/5xx/timeout nao mudam nada.
 * - Procura gratuitos novos que aceitem deny e so AVISA no log: incluir na lista e decisao humana.
 * Se todos ficarem inativos, {@link #ativos(String)} devolve a lista inteira (melhor tentar do que ficar sem reserva).
 */
@ApplicationScoped
public class ReservaGratuitaIa {

    private static final Logger LOG = Logger.getLogger(ReservaGratuitaIa.class);
    private static final String CHAT_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final String CATALOGO_URL = "https://openrouter.ai/api/v1/models";
    private static final int MAX_CANDIDATOS_POR_RODADA = 5;

    /** Modelos que responderam 404 no ultimo teste. Estatico: o AcessoIa tambem e criado com "new". */
    private static final Set<String> INATIVOS = ConcurrentHashMap.newKeySet();
    /** Gratuitos do catalogo ja avaliados (recusados pelo deny ou ja avisados): nao testar de novo ate reiniciar. */
    private static final Set<String> AVALIADOS = ConcurrentHashMap.newKeySet();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    /** Modelo que devolveu 429 (limite do provedor) descansa este tempo: some da frente da fila, sem ser desativado. */
    private static final long DESCANSO_429_MS = 120_000;
    private static final Map<String, Long> DESCANSO_ATE = new ConcurrentHashMap<>();

    /** Chamado quando uma chamada real devolve 429: o proximo pedido nao perde tempo com este modelo. */
    public static void registrarLimite(String modelo) {
        if (modelo != null) DESCANSO_ATE.put(modelo, System.currentTimeMillis() + DESCANSO_429_MS);
    }

    /**
     * Lista na ordem configurada, sem os inativos (404) e sem os que estao descansando (429).
     * Se nenhum sobrar, cai para o que nao esta inativo; se ainda assim nada, a lista completa.
     */
    public static List<String> ativos(String listaConfigurada) {
        List<String> todos = AcessoIa.listaModelos(listaConfigurada);
        List<String> ok = todos.stream().filter(m -> !INATIVOS.contains(m)).toList();
        if (ok.isEmpty()) return todos;
        long agora = System.currentTimeMillis();
        List<String> livres = ok.stream().filter(m -> DESCANSO_ATE.getOrDefault(m, 0L) <= agora).toList();
        return livres.isEmpty() ? ok : livres;
    }

    @Scheduled(every = "6h", delayed = "3m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void verificar() {
        String chave = AppSecrets.OPENROUTER_API_KEY;
        if (chave == null || chave.isBlank()) return;
        try {
            List<String> lista = AcessoIa.listaModelos(AppSecrets.OPENROUTER_MODELS);
            for (String modelo : lista) {
                int status = testar(chave, modelo);
                if (status == 404) {
                    if (INATIVOS.add(modelo)) LOG.warn("[ReservaGratuitaIa] " + modelo + " saiu da reserva: 404 (sumiu, deixou de ser gratuito ou treina com os dados).");
                } else if (status == 200) {
                    if (INATIVOS.remove(modelo)) LOG.info("[ReservaGratuitaIa] " + modelo + " voltou para a reserva.");
                }
            }
            long ativos = lista.stream().filter(m -> !INATIVOS.contains(m)).count();
            if (ativos <= 1) {
                LOG.warn("[ReservaGratuitaIa] ATENCAO: restam " + ativos + " modelo(s) ativo(s) na reserva gratuita de " + lista.size() + ".");
            }
            procurarCandidatos(chave, lista);
        } catch (Exception e) {
            LOG.warn("[ReservaGratuitaIa] verificacao falhou: " + e.getClass().getSimpleName());
        }
    }

    private void procurarCandidatos(String chave, List<String> lista) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(CATALOGO_URL)).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) return;
        List<String> novos = new ArrayList<>();
        for (JsonNode m : mapper.readTree(r.body()).path("data")) {
            String id = m.path("id").asText("");
            if (id.endsWith(":free") && !lista.contains(id) && !AVALIADOS.contains(id)) novos.add(id);
        }
        for (String id : novos.stream().limit(MAX_CANDIDATOS_POR_RODADA).toList()) {
            int status = testar(chave, id);
            if (status == 200) {
                LOG.info("[ReservaGratuitaIa] CANDIDATO: " + id + " aceita data_collection=deny. Para usar, acrescente ao OPENROUTER_MODELS (decisao humana).");
                AVALIADOS.add(id); // avisou uma vez; nao repetir a cada rodada
            } else if (status == 404) {
                AVALIADOS.add(id);
            }
        }
    }

    /** Chamada minima, texto ficticio e sempre com deny. Devolve o status HTTP, ou -1 se nao chegou resposta. */
    int testar(String chave, String modelo) {
        try {
            ObjectNode corpo = mapper.createObjectNode();
            corpo.put("model", modelo);
            corpo.put("max_tokens", 256);
            corpo.putObject("provider").put("data_collection", "deny");
            corpo.putArray("messages").addObject().put("role", "user").put("content", "Responda apenas OK.");
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(CHAT_URL))
                    .header("Authorization", "Bearer " + chave)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(corpo))).build(),
                    HttpResponse.BodyHandlers.ofString());
            return r.statusCode();
        } catch (Exception e) {
            return -1;
        }
    }
}
