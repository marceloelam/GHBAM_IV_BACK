package br.com.iv.eval;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import br.com.iv.rag2.service.Rag2ProntuarioService;
import br.com.iv.service.RagService;
import br.com.iv.util.AcessoIa;

/**
 * Roda o conjunto de casos de teste (src/test/resources/eval/casos-teste.json) contra
 * os prompts reais de producao, nota cada resposta com JuizAvaliador, e compara com
 * o baseline salvo em eval-results/baseline.json para detectar regressoes.
 *
 * Uso: mvn compile exec:java -Dexec.mainClass=br.com.iv.eval.PromptEvaluationRunner -Dexec.classpathScope=test
 * Para promover o resultado atual a novo baseline: passe "--promote" como argumento.
 *
 * Opcoes (-D):
 *   eval.filtro=texto  roda so os casos cujo id ou categoria contem o texto (ex.: apoio)
 *   eval.pausaMs=8000  pausa entre casos; o Groq gratuito limita 8.000 tokens/min
 *
 * Um caso e aprovado quando: nota do juiz >= LIMIAR_ACERTO, nenhuma regra objetiva
 * (deveConter/naoDeveConter) violada e nenhuma falha de chamada. Os casos usam so
 * pacientes ficticios: nunca colar dado real de prontuario aqui (vai para a IA externa).
 */
public class PromptEvaluationRunner {

    private static final double LIMIAR_ACERTO = 0.7;
    private static final double TOLERANCIA_REGRESSAO = 0.15;
    private static final File PASTA_RESULTADOS = new File("eval-results");
    private static final File ARQUIVO_BASELINE = new File(PASTA_RESULTADOS, "baseline.json");

    public static void main(String[] args) throws Exception {
        boolean promover = args.length > 0 && "--promote".equals(args[0]);

        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.enable(SerializationFeature.INDENT_OUTPUT);

        List<CasoTeste> casos = carregarCasos(objectMapper);
        if (casos.isEmpty()) {
            System.out.println("Nenhum caso de teste encontrado em eval/casos-teste.json");
            return;
        }

        AcessoIa acessoIa = new AcessoIa();
        JuizAvaliador juiz = new JuizAvaliador(acessoIa);

        // varios filtros separados por virgula: roda o caso se qualquer um bater
        List<String> filtros = new ArrayList<>();
        for (String f : System.getProperty("eval.filtro", "").toLowerCase().split(",")) {
            if (!f.isBlank()) {
                filtros.add(f.trim());
            }
        }
        // 8 s nao bastou em 16/12: o Groq recusou 4 de 50 chamadas (8.000 tokens/min)
        long pausaMs = Long.getLong("eval.pausaMs", 20000L);

        List<ResultadoCaso> resultados = new ArrayList<>();
        for (CasoTeste caso : casos) {
            String chave = (caso.getId() + " " + caso.getCategoria()).toLowerCase();
            if (!filtros.isEmpty() && filtros.stream().noneMatch(chave::contains)) {
                continue;
            }
            if (!resultados.isEmpty() && pausaMs > 0) {
                Thread.sleep(pausaMs);
            }
            ResultadoCaso r = rodarCaso(acessoIa, juiz, caso);
            System.out.println((r.isAprovado() ? "OK    " : "FALHOU") + " " + r.getId()
                    + (r.getNota() != null ? " nota=" + r.getNota() : "")
                    + (r.getFalhasRegra().isEmpty() ? "" : " regras=" + r.getFalhasRegra())
                    + (r.getErro() != null ? " erro=" + r.getErro() : ""));
            resultados.add(r);
        }

        PASTA_RESULTADOS.mkdirs();
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"));
        File arquivoAtual = new File(PASTA_RESULTADOS, timestamp + ".json");
        objectMapper.writeValue(arquivoAtual, resultados);
        System.out.println("Resultados salvos em " + arquivoAtual.getPath());

        imprimirResumo(resultados);

        if (ARQUIVO_BASELINE.exists()) {
            List<ResultadoCaso> baseline = List.of(objectMapper.readValue(ARQUIVO_BASELINE, ResultadoCaso[].class));
            imprimirComparacaoComBaseline(resultados, baseline);
        } else {
            System.out.println("\nNenhum baseline encontrado (eval-results/baseline.json). Rode com --promote para criar um.");
        }

        if (promover) {
            Files.copy(arquivoAtual.toPath(), ARQUIVO_BASELINE.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.out.println("\nResultado atual promovido a novo baseline.");
        }
    }

    private static List<CasoTeste> carregarCasos(ObjectMapper objectMapper) throws Exception {
        try (InputStream is = PromptEvaluationRunner.class.getResourceAsStream("/eval/casos-teste.json")) {
            if (is == null) {
                return List.of();
            }
            CasoTeste[] casos = objectMapper.readValue(is, CasoTeste[].class);
            List<CasoTeste> lista = new ArrayList<>();
            for (CasoTeste c : casos) {
                lista.add(c);
            }
            return lista;
        }
    }

    private static ResultadoCaso rodarCaso(AcessoIa acessoIa, JuizAvaliador juiz, CasoTeste caso) {
        ResultadoCaso resultado = new ResultadoCaso();
        resultado.setId(caso.getId());
        resultado.setCategoria(caso.getCategoria());

        String systemPrompt = resolverSystemPrompt(caso.getSystemPromptRef());
        String userContent = (caso.getContexto() != null ? "CONTEXTO:\n" + caso.getContexto() + "\n\n" : "") + caso.getPergunta();

        List<Map<String, String>> mensagens = List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userContent));

        long inicio = System.nanoTime();
        try {
            int maxTokens = "RAG_PRONTUARIO_APOIO".equals(caso.getSystemPromptRef()) ? 1600 : 1500;
            AcessoIa.RespostaIa resposta = acessoIa.enviarMensagensComMetadados(mensagens, null, 0.2, maxTokens);
            long tempoMs = (System.nanoTime() - inicio) / 1_000_000;
            resultado.setTempoMs(tempoMs);
            resultado.setTokensPrompt(resposta.tokensPrompt());
            resultado.setTokensCompletion(resposta.tokensCompletion());
            resultado.setTokensTotal(resposta.tokensTotal());
            resultado.setRespostaBruta(resposta.conteudo());
            resultado.setFalhasRegra(conferirRegras(caso, resposta.conteudo()));

            JuizAvaliador.Nota nota = juiz.avaliar(caso.getPergunta(), caso.getCriterioEsperado(), resposta.conteudo());
            if (nota.erro != null) {
                resultado.setErro(nota.erro);
            } else {
                resultado.setNota(nota.nota);
                resultado.setJustificativaJuiz(nota.justificativa);
            }
        } catch (Exception e) {
            resultado.setTempoMs((System.nanoTime() - inicio) / 1_000_000);
            resultado.setErro("Erro ao chamar IA: " + e.getMessage());
        }
        resultado.setAprovado(resultado.getErro() == null
                && resultado.getNota() != null && resultado.getNota() >= LIMIAR_ACERTO
                && resultado.getFalhasRegra().isEmpty());
        return resultado;
    }

    /** Confere deveConter/naoDeveConter no texto sem acento e minusculo. */
    static List<String> conferirRegras(CasoTeste caso, String resposta) {
        List<String> falhas = new ArrayList<>();
        String texto = normalizar(resposta);
        if (caso.getDeveConter() != null) {
            for (String regra : caso.getDeveConter()) {
                if (!java.util.regex.Pattern.compile(regra).matcher(texto).find()) {
                    falhas.add("faltou: " + regra);
                }
            }
        }
        if (caso.getNaoDeveConter() != null) {
            for (String regra : caso.getNaoDeveConter()) {
                if (java.util.regex.Pattern.compile(regra).matcher(texto).find()) {
                    falhas.add("proibido: " + regra);
                }
            }
        }
        return falhas;
    }

    static String normalizar(String s) {
        if (s == null) {
            return "";
        }
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                // a IA usa espaco fino/inseparavel ("40 mg"), que \s nao reconhece
                .replaceAll("[\\u00A0\\u2007\\u202F]", " ")
                .toLowerCase();
    }

    private static String resolverSystemPrompt(String ref) {
        if ("RAG_PRONTUARIO".equals(ref)) {
            return Rag2ProntuarioService.obterSystemPrompt();
        }
        if ("RAG_PRONTUARIO_APOIO".equals(ref)) {
            return Rag2ProntuarioService.obterSystemPromptApoio();
        }
        return RagService.obterSystemPrompt();
    }

    private static void imprimirResumo(List<ResultadoCaso> resultados) {
        long total = resultados.size();
        long comErro = resultados.stream().filter(r -> r.getErro() != null).count();
        long corretos = resultados.stream().filter(ResultadoCaso::isAprovado).count();
        double tempoMedio = resultados.stream().mapToLong(ResultadoCaso::getTempoMs).average().orElse(0);
        double tokensMedio = resultados.stream()
                .filter(r -> r.getTokensTotal() != null)
                .mapToInt(ResultadoCaso::getTokensTotal)
                .average().orElse(0);

        System.out.println("\n=== Resumo ===");
        System.out.println("Total de casos: " + total);
        System.out.println("Aprovados (nota >= " + LIMIAR_ACERTO + " e regras ok): " + corretos + " (" + pct(corretos, total) + "%)");
        Map<String, long[]> porCategoria = new java.util.TreeMap<>();
        for (ResultadoCaso r : resultados) {
            long[] c = porCategoria.computeIfAbsent(String.valueOf(r.getCategoria()), k -> new long[2]);
            c[1]++;
            if (r.isAprovado()) {
                c[0]++;
            }
        }
        porCategoria.forEach((cat, c) -> System.out.println("  " + cat + ": " + c[0] + "/" + c[1]));
        System.out.println("Com erro (juiz ou chamada de IA falhou): " + comErro);
        System.out.println("Tempo medio: " + String.format("%.0f", tempoMedio) + " ms");
        System.out.println("Tokens medios (quando disponivel): " + String.format("%.0f", tokensMedio));
    }

    private static void imprimirComparacaoComBaseline(List<ResultadoCaso> atuais, List<ResultadoCaso> baseline) {
        Map<String, ResultadoCaso> baselinePorId = new HashMap<>();
        for (ResultadoCaso r : baseline) {
            baselinePorId.put(r.getId(), r);
        }

        System.out.println("\n=== Comparacao com baseline ===");
        boolean algumaRegressao = false;
        for (ResultadoCaso atual : atuais) {
            ResultadoCaso anterior = baselinePorId.get(atual.getId());
            if (anterior == null || anterior.getNota() == null || atual.getNota() == null) {
                continue;
            }
            double diferenca = atual.getNota() - anterior.getNota();
            if (diferenca < -TOLERANCIA_REGRESSAO) {
                algumaRegressao = true;
                System.out.println("REGRESSAO em " + atual.getId() + ": nota caiu de " + anterior.getNota() + " para " + atual.getNota());
            }
        }
        if (!algumaRegressao) {
            System.out.println("Nenhuma regressao detectada (tolerancia: " + TOLERANCIA_REGRESSAO + ")");
        }
    }

    private static long pct(long parte, long total) {
        return total == 0 ? 0 : Math.round(parte * 100.0 / total);
    }
}
