package br.com.iv.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import br.com.iv.iaauditoria.IaAuditoriaService;
import br.gov.secure.AppSecrets;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.core.MediaType;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Singleton
public class AcessoIa {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    private static final String HF_ROUTER_URL = "https://router.huggingface.co/featherless-ai/v1/chat/completions";
    private static final String OPENROUTER_API_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final String GROQ_API_URL = "https://api.groq.com/openai/v1/chat/completions";
    private static final String DEFAULT_MODEL_HF = "Qwen/Qwen2.5-7B-Instruct";
    private static final String DEFAULT_MODEL_GROQ = "openai/gpt-oss-120b";
    private static final Duration TIMEOUT_GROQ = Duration.ofSeconds(15);
    private static final Duration TIMEOUT_HF = Duration.ofSeconds(12);
    private static final Duration TIMEOUT_OPENROUTER = Duration.ofSeconds(20);

    public AcessoIa() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        this.objectMapper = new ObjectMapper();
    }

    // ------------------------------------------------------------------ //
    //  Entradas publicas: toda chamada a LLM passa por auditado(...)       //
    // ------------------------------------------------------------------ //

    /** Provedor/modelo efetivamente usados na ultima tentativa (fallback Groq -> HF -> OpenRouter). */
    private static final ThreadLocal<String[]> DESTINO = new ThreadLocal<>();

    @Inject
    Instance<IaAuditoriaService> auditoria;

    @FunctionalInterface
    private interface ChamadaIa<T> {
        T executar() throws Exception;
    }

    public String enviarPergunta(String pergunta) throws Exception {
        return auditado(mensagemUsuario(pergunta), () -> enviarPerguntaSemAuditoria(pergunta));
    }

    public String enviarPergunta(String pergunta, String modelo) throws Exception {
        return auditado(mensagemUsuario(pergunta), () -> enviarPerguntaSemAuditoria(pergunta, modelo));
    }

    public String enviarMensagens(List<Map<String, String>> mensagens) throws Exception {
        return auditado(mensagens, () -> enviarMensagensSemAuditoria(mensagens));
    }

    public String enviarMensagens(List<Map<String, String>> mensagens, String modelo) throws Exception {
        return auditado(mensagens, () -> enviarMensagensSemAuditoria(mensagens, modelo));
    }

    public RespostaIa enviarMensagensComMetadados(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens) throws Exception {
        return auditado(mensagens, () -> enviarMensagensComMetadadosSemAuditoria(mensagens, modelo, temperatura, maxTokens));
    }

    /** Esforco de raciocinio ("low"/"medium"/"high") so para modelos gpt-oss no Groq; os demais ignoram. */
    private static final ThreadLocal<String> ESFORCO_RACIOCINIO = new ThreadLocal<>();

    /**
     * Igual a {@link #enviarMensagensComMetadados}, mas com o esforco de raciocinio do gpt-oss:
     * "low" responde bem mais rapido e gasta menos tokens (usado pelo RAG Prontuario).
     */
    public RespostaIa enviarMensagensComMetadados(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens, String esforcoRaciocinio) throws Exception {
        ESFORCO_RACIOCINIO.set(esforcoRaciocinio);
        try {
            return enviarMensagensComMetadados(mensagens, modelo, temperatura, maxTokens);
        } finally {
            ESFORCO_RACIOCINIO.remove();
        }
    }

    private <T> T auditado(List<Map<String, String>> mensagens, ChamadaIa<T> chamada) throws Exception {
        long inicio = System.nanoTime();
        DESTINO.remove();
        String chamador = classeChamadora();
        try {
            T resultado = chamada.executar();
            registrarAuditoria(mensagens, resultado, null, inicio, chamador);
            return resultado;
        } catch (Exception e) {
            registrarAuditoria(mensagens, null, e, inicio, chamador);
            throw e;
        } finally {
            DESTINO.remove();
        }
    }

    private void registrarAuditoria(List<Map<String, String>> mensagens, Object resultado, Throwable erro, long inicio, String chamador) {
        // Instanciado com "new AcessoIa()" (ferramentas de avaliacao de prompt): sem CDI, sem auditoria.
        if (auditoria == null || !auditoria.isResolvable()) {
            return;
        }
        String[] destino = DESTINO.get();
        String conteudo = null;
        Integer tokensEntrada = null;
        Integer tokensSaida = null;
        if (resultado instanceof RespostaIa r) {
            conteudo = r.conteudo();
            tokensEntrada = r.tokensPrompt();
            tokensSaida = r.tokensCompletion();
        } else if (resultado != null) {
            conteudo = resultado.toString();
        }
        auditoria.get().registrar(new IaAuditoriaService.Chamada(
                mensagens,
                destino != null ? destino[0] : null,
                destino != null ? destino[1] : null,
                conteudo, erro, inicio, tokensEntrada, tokensSaida, chamador));
    }

    private static String classeChamadora() {
        return StackWalker.getInstance().walk(frames -> frames
                .map(StackWalker.StackFrame::getClassName)
                .filter(c -> !c.equals(AcessoIa.class.getName()) && !c.startsWith(AcessoIa.class.getName() + "$"))
                .map(c -> c.substring(c.lastIndexOf('.') + 1))
                .findFirst()
                .orElse(null));
    }

    private static List<Map<String, String>> mensagemUsuario(String pergunta) {
        Map<String, String> msg = new HashMap<>();
        msg.put("role", "user");
        msg.put("content", pergunta);
        return List.of(msg);
    }

    // ------------------------------------------------------------------ //
    //  Implementacao (sem auditoria)                                      //
    // ------------------------------------------------------------------ //

    @FunctionalInterface
    private interface ChamadaModelo<T> {
        T executar(String modelo) throws Exception;
    }

    /** Lista de modelos separada por virgula, na ordem de tentativa. */
    public static List<String> listaModelos(String texto) {
        if (texto == null) return List.of();
        return Arrays.stream(texto.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Ultimo recurso: percorre OPENROUTER_MODELS, sempre com a exigencia de privacidade de comPrivacidade. */
    private <T> T reservaOpenRouter(ChamadaModelo<T> chamada) throws Exception {
        Exception ultima = null;
        for (String modelo : ReservaGratuitaIa.ativos(AppSecrets.OPENROUTER_MODELS)) {
            try {
                return chamada.executar(modelo);
            } catch (Exception e) {
                ultima = e;
                if (e.getMessage() != null && e.getMessage().contains(": 429 ")) ReservaGratuitaIa.registrarLimite(modelo);
                System.out.println("[AcessoIa] Reserva " + modelo + " falhou: " + e.getClass().getSimpleName());
            }
        }
        throw new IllegalStateException("IA indisponivel: Groq, Hugging Face e a lista do OpenRouter falharam", ultima);
    }

    /** O OpenRouter so encaminha para provedores que nao guardam nem treinam com os dados. */
    private String comPrivacidade(String json) throws Exception {
        ObjectNode corpo = (ObjectNode) objectMapper.readTree(json);
        corpo.putObject("provider").put("data_collection", "deny");
        return objectMapper.writeValueAsString(corpo);
    }

    private String enviarPerguntaSemAuditoria(String pergunta) throws Exception {
        if (AppSecrets.GROQ_API_KEY != null && !AppSecrets.GROQ_API_KEY.isBlank()) {
            try {
                return enviarPerguntaGroq(pergunta, DEFAULT_MODEL_GROQ);
            } catch (Exception e) {
                System.out.println("[AcessoIa] Groq falhou, tentando HF: " + e.getMessage());
            }
        }
        try {
            return enviarPerguntaHf(pergunta, AppSecrets.HF_MODEL != null && !AppSecrets.HF_MODEL.isBlank() ? AppSecrets.HF_MODEL : DEFAULT_MODEL_HF);
        } catch (Exception e) {
            System.out.println("[AcessoIa] HF falhou, tentando OpenRouter: " + e.getMessage());
        }
        return reservaOpenRouter(m -> enviarPerguntaOpenRouter(pergunta, m));
    }

    private String enviarPerguntaSemAuditoria(String pergunta, String modelo) throws Exception {
        if (modelo.startsWith("hf:")) {
            return enviarPerguntaHf(pergunta, modelo.replace("hf:", ""));
        } else if (modelo.startsWith("groq:") || modelo.startsWith("llama") || modelo.startsWith("mistral")) {
            return enviarPerguntaGroq(pergunta, modelo.replace("groq:", ""));
        } else {
            return enviarPerguntaOpenRouter(pergunta, modelo);
        }
    }

    private String enviarPerguntaOpenRouter(String pergunta, String modelo) throws Exception {
        DESTINO.set(new String[] {"openrouter", modelo});
        if (AppSecrets.OPENROUTER_API_KEY == null || AppSecrets.OPENROUTER_API_KEY.isBlank()) {
            throw new IllegalStateException("OpenRouter API key nao configurada em AppSecrets");
        }

        String json = comPrivacidade(montarJsonSimples(modelo, pergunta));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(OPENROUTER_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.OPENROUTER_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .header("HTTP-Referer", "https://ghbam.hospitalit.com.br")
                .header("X-OpenRouter-Title", "GHBAM")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(TIMEOUT_OPENROUTER)
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API OpenRouter: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String enviarPerguntaGroq(String pergunta, String modelo) throws Exception {
        DESTINO.set(new String[] {"groq", modelo});
        if (AppSecrets.GROQ_API_KEY == null || AppSecrets.GROQ_API_KEY.isBlank()) {
            throw new IllegalStateException("Groq API key nao configurada em AppSecrets");
        }

        String json = montarJsonSimples(modelo, pergunta);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(GROQ_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.GROQ_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(TIMEOUT_GROQ)
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API Groq: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String enviarPerguntaHf(String pergunta, String modelo) throws Exception {
        DESTINO.set(new String[] {"huggingface", modelo});
        if (AppSecrets.HF_API_TOKEN == null || AppSecrets.HF_API_TOKEN.isBlank()) {
            throw new IllegalStateException("HF_API_TOKEN nao configurado em AppSecrets");
        }

        String json = montarJsonSimples(modelo, pergunta);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(HF_ROUTER_URL))
                .header("Authorization", "Bearer " + AppSecrets.HF_API_TOKEN)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(TIMEOUT_HF)
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro no HF Router: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String enviarMensagensSemAuditoria(List<Map<String, String>> mensagens) throws Exception {
        if (AppSecrets.GROQ_API_KEY != null && !AppSecrets.GROQ_API_KEY.isBlank()) {
            try {
                return enviarMensagensGroq(mensagens, DEFAULT_MODEL_GROQ);
            } catch (Exception e) {
                System.out.println("[AcessoIa] Groq falhou, tentando HF: " + e.getMessage());
            }
        }
        try {
            String model = AppSecrets.HF_MODEL != null && !AppSecrets.HF_MODEL.isBlank() ? AppSecrets.HF_MODEL : DEFAULT_MODEL_HF;
            return enviarMensagensHf(mensagens, model);
        } catch (Exception e) {
            System.out.println("[AcessoIa] HF falhou, tentando OpenRouter: " + e.getMessage());
        }
        return reservaOpenRouter(m -> enviarMensagensOpenRouter(mensagens, m));
    }

    private String enviarMensagensSemAuditoria(List<Map<String, String>> mensagens, String modelo) throws Exception {
        if (modelo.startsWith("hf:")) {
            return enviarMensagensHf(mensagens, modelo.replace("hf:", ""));
        } else if (modelo.startsWith("groq:") || modelo.startsWith("llama") || modelo.startsWith("mistral")) {
            return enviarMensagensGroq(mensagens, modelo.replace("groq:", ""));
        } else {
            return enviarMensagensOpenRouter(mensagens, modelo);
        }
    }

    /**
     * Registro com o conteudo da resposta e metadados (provedor/tokens) para uso em
     * ferramentas de avaliacao/regressao de prompts. Nao usado pelo fluxo de producao.
     */
    public record RespostaIa(String conteudo, String provedor, Integer tokensPrompt, Integer tokensCompletion, Integer tokensTotal) {
    }

    private RespostaIa enviarMensagensComMetadadosSemAuditoria(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens) throws Exception {
        String modeloEfetivo = modelo;
        if (modeloEfetivo == null || modeloEfetivo.isBlank()) {
            if (AppSecrets.GROQ_API_KEY != null && !AppSecrets.GROQ_API_KEY.isBlank()) {
                try {
                    return enviarMensagensGroqComMetadados(mensagens, DEFAULT_MODEL_GROQ, temperatura, maxTokens);
                } catch (Exception e) {
                    System.out.println("[AcessoIa] Groq falhou, tentando HF: " + e.getMessage());
                }
            }
            try {
                String model = AppSecrets.HF_MODEL != null && !AppSecrets.HF_MODEL.isBlank() ? AppSecrets.HF_MODEL : DEFAULT_MODEL_HF;
                return enviarMensagensHfComMetadados(mensagens, model, temperatura, maxTokens);
            } catch (Exception e) {
                System.out.println("[AcessoIa] HF falhou, tentando OpenRouter: " + e.getMessage());
            }
            return reservaOpenRouter(m -> enviarMensagensOpenRouterComMetadados(mensagens, m, temperatura, maxTokens));
        }
        if (modeloEfetivo.startsWith("hf:")) {
            return enviarMensagensHfComMetadados(mensagens, modeloEfetivo.replace("hf:", ""), temperatura, maxTokens);
        } else if (modeloEfetivo.startsWith("groq:") || modeloEfetivo.startsWith("llama") || modeloEfetivo.startsWith("mistral")) {
            return enviarMensagensGroqComMetadados(mensagens, modeloEfetivo.replace("groq:", ""), temperatura, maxTokens);
        } else {
            return enviarMensagensOpenRouterComMetadados(mensagens, modeloEfetivo, temperatura, maxTokens);
        }
    }

    private RespostaIa enviarMensagensOpenRouterComMetadados(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens) throws Exception {
        DESTINO.set(new String[] {"openrouter", modelo});
        if (AppSecrets.OPENROUTER_API_KEY == null || AppSecrets.OPENROUTER_API_KEY.isBlank()) {
            throw new IllegalStateException("OpenRouter API key nao configurada em AppSecrets");
        }
        String json = comPrivacidade(montarJsonMensagens(modelo, mensagens, temperatura, maxTokens));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(OPENROUTER_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.OPENROUTER_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .header("HTTP-Referer", "https://ghbam.hospitalit.com.br")
                .header("X-OpenRouter-Title", "GHBAM")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(60))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API OpenRouter: " + response.statusCode() + " - " + response.body());
        }
        return montarRespostaComMetadados(response.body(), "openrouter");
    }

    private RespostaIa enviarMensagensGroqComMetadados(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens) throws Exception {
        DESTINO.set(new String[] {"groq", modelo});
        if (AppSecrets.GROQ_API_KEY == null || AppSecrets.GROQ_API_KEY.isBlank()) {
            throw new IllegalStateException("Groq API key nao configurada em AppSecrets");
        }
        String json = montarJsonMensagens(modelo, mensagens, temperatura, maxTokens);
        String esforco = ESFORCO_RACIOCINIO.get();
        if (esforco != null && !esforco.isBlank() && modelo != null && modelo.startsWith("openai/gpt-oss")) {
            ObjectNode corpo = (ObjectNode) objectMapper.readTree(json);
            corpo.put("reasoning_effort", esforco);
            json = objectMapper.writeValueAsString(corpo);
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(GROQ_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.GROQ_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(60))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        Integer menorMaxTokens = response.statusCode() == 413 ? maxTokensQueCabe(response.body(), maxTokens) : null;
        if (menorMaxTokens != null) {
            // 413 do Groq (tokens/min): entrada + max_tokens passou do limite. Tenta uma vez com
            // menos saida em vez de cair para HF/OpenRouter, bem mais lentos (visto no 119 em 29/11).
            System.out.println("[AcessoIa] Groq 413: repetindo com max_tokens=" + menorMaxTokens);
            ObjectNode corpo = (ObjectNode) objectMapper.readTree(json);
            corpo.put("max_tokens", menorMaxTokens);
            HttpRequest repeticao = HttpRequest.newBuilder()
                    .uri(URI.create(GROQ_API_URL))
                    .header("Authorization", "Bearer " + AppSecrets.GROQ_API_KEY)
                    .header("Content-Type", MediaType.APPLICATION_JSON)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(corpo)))
                    .timeout(Duration.ofSeconds(60))
                    .build();
            response = httpClient.send(repeticao, HttpResponse.BodyHandlers.ofString());
        }
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API Groq: " + response.statusCode() + " - " + response.body());
        }
        return montarRespostaComMetadados(response.body(), "groq");
    }

    private RespostaIa enviarMensagensHfComMetadados(List<Map<String, String>> mensagens, String modelo, Double temperatura, Integer maxTokens) throws Exception {
        DESTINO.set(new String[] {"huggingface", modelo});
        if (AppSecrets.HF_API_TOKEN == null || AppSecrets.HF_API_TOKEN.isBlank()) {
            throw new IllegalStateException("HF_API_TOKEN nao configurado em AppSecrets");
        }
        String json = montarJsonMensagens(modelo, mensagens, temperatura, maxTokens);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(HF_ROUTER_URL))
                .header("Authorization", "Bearer " + AppSecrets.HF_API_TOKEN)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(25))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro no HF Router: " + response.statusCode() + " - " + response.body());
        }
        return montarRespostaComMetadados(response.body(), "huggingface");
    }

    private static final java.util.regex.Pattern LIMITE_TPM =
            java.util.regex.Pattern.compile("Limit (\\d+), Requested (\\d+)");

    /** Le "Limit 8000, Requested 8386" do 413 e devolve um max_tokens que cabe (minimo 700), ou null. */
    static Integer maxTokensQueCabe(String corpo413, Integer maxTokens) {
        if (corpo413 == null) return null;
        java.util.regex.Matcher m = LIMITE_TPM.matcher(corpo413);
        if (!m.find()) return null;
        int limite = Integer.parseInt(m.group(1));
        int pedido = Integer.parseInt(m.group(2));
        int atual = maxTokens != null ? maxTokens : 4000;
        // folga de 500: na producao a contagem do Groq variou entre a 1a e a 2a tentativa
        int novo = atual - (pedido - limite) - 500;
        return novo >= 600 && novo < atual ? novo : null;
    }

    private RespostaIa montarRespostaComMetadados(String jsonResponse, String provedor) {
        String conteudo = extrairResposta(jsonResponse);
        Integer tokensPrompt = null;
        Integer tokensCompletion = null;
        Integer tokensTotal = null;
        try {
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode usage = root.get("usage");
            if (usage != null) {
                if (usage.has("prompt_tokens")) tokensPrompt = usage.get("prompt_tokens").asInt();
                if (usage.has("completion_tokens")) tokensCompletion = usage.get("completion_tokens").asInt();
                if (usage.has("total_tokens")) tokensTotal = usage.get("total_tokens").asInt();
            }
        } catch (Exception ignored) {
            // resposta sem campo "usage" parseavel: metadados de token ficam nulos
        }
        return new RespostaIa(conteudo, provedor, tokensPrompt, tokensCompletion, tokensTotal);
    }

    private String enviarMensagensOpenRouter(List<Map<String, String>> mensagens, String modelo) throws Exception {
        DESTINO.set(new String[] {"openrouter", modelo});
        if (AppSecrets.OPENROUTER_API_KEY == null || AppSecrets.OPENROUTER_API_KEY.isBlank()) {
            throw new IllegalStateException("OpenRouter API key nao configurada em AppSecrets");
        }

        String json = comPrivacidade(montarJsonMensagens(modelo, mensagens));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(OPENROUTER_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.OPENROUTER_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .header("HTTP-Referer", "https://ghbam.hospitalit.com.br")
                .header("X-OpenRouter-Title", "GHBAM")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API OpenRouter: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String enviarMensagensGroq(List<Map<String, String>> mensagens, String modelo) throws Exception {
        DESTINO.set(new String[] {"groq", modelo});
        if (AppSecrets.GROQ_API_KEY == null || AppSecrets.GROQ_API_KEY.isBlank()) {
            throw new IllegalStateException("Groq API key nao configurada em AppSecrets");
        }

        String json = montarJsonMensagens(modelo, mensagens);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(GROQ_API_URL))
                .header("Authorization", "Bearer " + AppSecrets.GROQ_API_KEY)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro na API Groq: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String enviarMensagensHf(List<Map<String, String>> mensagens, String modelo) throws Exception {
        DESTINO.set(new String[] {"huggingface", modelo});
        if (AppSecrets.HF_API_TOKEN == null || AppSecrets.HF_API_TOKEN.isBlank()) {
            throw new IllegalStateException("HF_API_TOKEN nao configurado em AppSecrets");
        }

        String json = montarJsonMensagens(modelo, mensagens);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(HF_ROUTER_URL))
                .header("Authorization", "Bearer " + AppSecrets.HF_API_TOKEN)
                .header("Content-Type", MediaType.APPLICATION_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(25))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Erro no HF Router: " + response.statusCode() + " - " + response.body());
        }
        return extrairResposta(response.body());
    }

    private String montarJsonSimples(String modelo, String pergunta) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", modelo);
            ArrayNode messages = body.putArray("messages");
            ObjectNode msg = messages.addObject();
            msg.put("role", "user");
            msg.put("content", pergunta);
            body.put("max_tokens", 4000);
            body.put("temperature", 0.7);
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new RuntimeException("Erro ao montar JSON: " + e.getMessage());
        }
    }

    private String montarJsonMensagens(String modelo, List<Map<String, String>> mensagens) {
        return montarJsonMensagens(modelo, mensagens, null, null);
    }

    private String montarJsonMensagens(String modelo, List<Map<String, String>> mensagens, Double temperatura, Integer maxTokens) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", modelo);
            ArrayNode msgs = body.putArray("messages");
            for (Map<String, String> m : mensagens) {
                ObjectNode msg = msgs.addObject();
                if (m.get("role") != null) msg.put("role", m.get("role"));
                if (m.get("content") != null) msg.put("content", m.get("content"));
            }
            body.put("max_tokens", maxTokens != null ? maxTokens : 4000);
            body.put("temperature", temperatura != null ? temperatura : 0.7);
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new RuntimeException("Erro ao montar JSON: " + e.getMessage());
        }
    }

    private String extrairResposta(String jsonResponse) {
        JsonNode content = null;
        try {
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && choices.size() > 0) {
                JsonNode first = choices.get(0);
                JsonNode message = first.get("message");
                if (message != null && message.has("content")) {
                    content = message.get("content");
                }
            }
        } catch (Exception e) {
            return "Erro ao processar resposta da API: " + e.getMessage();
        }
        if (content == null) return "Resposta nao encontrada na resposta da API";
        // "content": null (resposta cortada/vazia) virava o texto "null" e era tratado como sucesso;
        // falhar aqui deixa o fallback tentar o proximo provedor.
        if (content.isNull() || content.asText().isBlank()) {
            throw new IllegalStateException("Provedor de IA retornou resposta vazia");
        }
        return content.asText();
    }
}
