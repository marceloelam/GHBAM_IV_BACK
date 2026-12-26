package br.com.iv.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Segunda leitura por IA de um caso suspeito da vigilancia: le o atendimento inteiro (contexto, cronologia,
 * negacoes que a regra nao pega) e diz se o texto e compativel com a definicao de caso da regra.
 *
 * Nunca confirma nem descarta: so a vigilancia classifica (ClassificacaoCasoEpidemiologico). Trecho citado pela
 * IA que nao existe no texto enviado e descartado, para a tela nunca mostrar evidencia inventada.
 */
public final class SegundaLeituraCasoEpidemiologico {

    private SegundaLeituraCasoEpidemiologico() {}

    public static final Set<String> LEITURAS = Set.of("COMPATIVEL", "POUCO_PROVAVEL", "INSUFICIENTE");
    static final int LIMITE_SECAO = 1500;
    static final int LIMITE_TOTAL = 6000;
    private static final int MAXIMO_ITENS = 5;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> CONECTIVOS = Set.of("de", "da", "do", "das", "dos", "e");

    public static String promptSistema(String nomeRegra, String definicaoCaso) {
        return """
                Voce apoia o nucleo de vigilancia epidemiologica hospitalar no Brasil (SUS). A regra automatica marcou
                este atendimento como possivel caso de: %s.
                Definicao de caso usada pela regra: %s.
                Leia o atendimento inteiro e responda se o TEXTO e compativel com essa definicao, considerando contexto:
                negacoes ("nega", "sem"), antecedentes antigos, sintomas ja resolvidos, sintomas de outro familiar,
                orientacao ao paciente, vacinacao, cronologia e diagnostico alternativo melhor explicado.
                Regras obrigatorias:
                - Voce NAO confirma nem descarta doenca: so a vigilancia, com exame ou investigacao, faz isso.
                - Use so o texto recebido. Nao invente dado. Cite trechos copiados literalmente do texto.
                - "COMPATIVEL": o texto preenche a definicao. "POUCO_PROVAVEL": o texto contradiz a definicao ou ha
                  explicacao melhor. "INSUFICIENTE": falta dado para dizer.
                Responda APENAS com JSON, sem Markdown, neste formato:
                {"leitura":"COMPATIVEL|POUCO_PROVAVEL|INSUFICIENTE","motivo":"ate 3 frases","aFavor":["trecho literal"],
                 "contra":["trecho literal"],"falta":["dado que falta para a vigilancia conferir"]}
                """.formatted(limpar(nomeRegra), limpar(definicaoCaso));
    }

    /** Texto do atendimento por secao, sem HTML e sem o nome do paciente, cortado para caber no limite do provedor. */
    public static String montarTexto(Map<String, String> secoes, String nomePaciente) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> secao : secoes.entrySet()) {
            String conteudo = semNome(limpar(secao.getValue()), nomePaciente);
            if (conteudo.isBlank()) continue;
            if (conteudo.length() > LIMITE_SECAO) conteudo = conteudo.substring(0, LIMITE_SECAO) + "...";
            String bloco = secao.getKey() + ": " + conteudo + "\n";
            if (out.length() + bloco.length() > LIMITE_TOTAL) {
                int resta = LIMITE_TOTAL - out.length();
                if (resta > 80) out.append(bloco, 0, resta).append("...\n");
                break;
            }
            out.append(bloco);
        }
        return out.toString().trim();
    }

    /** Resposta da IA conferida: leitura valida, trechos que existem no texto, listas curtas. */
    public static Map<String, Object> interpretar(String respostaIa, String textoEnviado) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode raiz = null;
        String bruto = respostaIa == null ? "" : respostaIa;
        int inicio = bruto.indexOf('{');
        int fim = bruto.lastIndexOf('}');
        if (inicio >= 0 && fim > inicio) {
            try {
                raiz = JSON.readTree(bruto.substring(inicio, fim + 1));
            } catch (Exception ignorado) {
                raiz = null;
            }
        }
        if (raiz == null || !raiz.isObject()) {
            out.put("leitura", "INSUFICIENTE");
            out.put("motivo", "A IA não devolveu uma leitura válida. Confira o atendimento manualmente.");
            out.put("aFavor", List.of());
            out.put("contra", List.of());
            out.put("falta", List.of());
            out.put("trechosDescartados", 0);
            return out;
        }
        String leitura = normalizar(texto(raiz.get("leitura"))).toUpperCase(Locale.ROOT).replace(' ', '_');
        out.put("leitura", LEITURAS.contains(leitura) ? leitura : "INSUFICIENTE");
        String motivo = texto(raiz.get("motivo"));
        out.put("motivo", motivo.length() > 600 ? motivo.substring(0, 600) + "..." : motivo);
        String base = normalizar(textoEnviado);
        int[] descartados = {0};
        out.put("aFavor", trechosDoTexto(raiz.get("aFavor"), base, descartados));
        out.put("contra", trechosDoTexto(raiz.get("contra"), base, descartados));
        List<String> falta = new ArrayList<>();
        if (raiz.get("falta") != null && raiz.get("falta").isArray()) {
            for (JsonNode item : raiz.get("falta")) {
                String valor = texto(item);
                if (!valor.isBlank() && falta.size() < MAXIMO_ITENS) falta.add(valor.length() > 200 ? valor.substring(0, 200) + "..." : valor);
            }
        }
        out.put("falta", falta);
        out.put("trechosDescartados", descartados[0]);
        return out;
    }

    private static List<String> trechosDoTexto(JsonNode lista, String base, int[] descartados) {
        List<String> out = new ArrayList<>();
        if (lista == null || !lista.isArray()) return out;
        String comEspacos = " " + base + " ";
        for (JsonNode item : lista) {
            String trecho = texto(item);
            String chave = normalizar(trecho);
            if (chave.length() < 3) continue;
            if (!comEspacos.contains(" " + chave + " ")) {
                descartados[0]++;
                continue;
            }
            if (out.size() < MAXIMO_ITENS) out.add(trecho.length() > 240 ? trecho.substring(0, 240) + "..." : trecho);
        }
        return out;
    }

    /** Minusculo, sem acento e sem pontuacao, para comparar o trecho citado com o texto enviado. */
    static String normalizar(String valor) {
        String semAcento = Normalizer.normalize(valor == null ? "" : valor, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return semAcento.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    static String limpar(String valor) {
        if (valor == null) return "";
        String semTags = valor.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ").replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
        // Editores ricos gravam acentos como entidade (&aacute;, &ccedil;): vira letra acentuada de novo.
        Matcher entidade = Pattern.compile("&([a-zA-Z])(acute|grave|circ|tilde|cedil|uml);").matcher(semTags);
        StringBuilder decodificado = new StringBuilder();
        while (entidade.find()) {
            String marca = switch (entidade.group(2)) {
                case "acute" -> "\u0301"; case "grave" -> "\u0300"; case "circ" -> "\u0302";
                case "tilde" -> "\u0303"; case "cedil" -> "\u0327"; default -> "\u0308";
            };
            entidade.appendReplacement(decodificado, Matcher.quoteReplacement(Normalizer.normalize(entidade.group(1) + marca, Normalizer.Form.NFC)));
        }
        entidade.appendTail(decodificado);
        return decodificado.toString().replaceAll("\\s+", " ").trim();
    }

    /** Troca cada parte do nome (3+ letras, sem conectivos) por [paciente]: a IA nao precisa saber quem e. */
    static String semNome(String texto, String nomePaciente) {
        String out = texto;
        if (nomePaciente == null) return out;
        for (String parte : nomePaciente.trim().split("\\s+")) {
            if (parte.length() < 3 || CONECTIVOS.contains(parte.toLowerCase(Locale.ROOT))) continue;
            out = Pattern.compile("(?iu)(?<![\\p{L}])" + Pattern.quote(parte) + "(?![\\p{L}])").matcher(out)
                    .replaceAll(Matcher.quoteReplacement("[paciente]"));
        }
        return out;
    }

    private static String texto(JsonNode no) {
        return no == null || no.isNull() ? "" : no.asText("").trim();
    }
}
