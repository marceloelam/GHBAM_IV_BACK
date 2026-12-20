package br.com.iv.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/** Descreve em frases o que mudou na SAE entre duas gravacoes, para o log do sistema. */
final class SaeAlteracoes {
    private static final int LIMITE_TEXTO = 400;

    private static final Map<String, String> ROTULOS = campos(
            "queixa", "Queixa principal",
            "alergias", "Alergias",
            "riscoQueda", "Risco de queda",
            "morseEscore", "Escore de Morse",
            "riscoLesaoPressao", "Risco de lesão por pressão",
            "bradenEscore", "Escore de Braden",
            "dor", "Dor",
            "consciencia", "Nível de consciência",
            "respiratorio", "Respiratório",
            "dispositivos", "Dispositivos",
            "eliminacoes", "Eliminações",
            "mobilidade", "Mobilidade",
            "pele", "Pele e integridade",
            "nutricao", "Nutrição",
            "sono", "Sono e repouso",
            "emocional", "Estado emocional",
            "observacoes", "Observações",
            "responsavelPediatrico", "Responsável/acompanhante",
            "escalaDorPediatrica", "Escala de dor pediátrica",
            "desenvolvimentoPediatrico", "Desenvolvimento/comunicação",
            "alimentacaoPediatrica", "Alimentação pediátrica",
            "imunizacaoPediatrica", "Imunização e precauções",
            "humptyDumptyEscore", "Escore Humpty Dumpty",
            "medidasQuedaPediatrica", "Medidas de prevenção de quedas",
            "glasgow", "Glasgow",
            "rass", "RASS",
            "camIcu", "CAM-ICU",
            "dorSedacaoCti", "Dor e sedação",
            "suporteCti", "Ventilação/dispositivos",
            "perfusaoCti", "Perfusão e suporte vasoativo",
            "renalBalancoCti", "Função renal e balanço",
            "bundlesCti", "Bundles do turno",
            "metasCti", "Metas do turno");

    private static final Map<String, String> CAMPOS_DIAGNOSTICO = campos("descricao", "descrição", "status", "avaliação",
            "prioridade", "prioridade", "resultadoEsperado", "resultado esperado", "relacionadoA", "relacionado a",
            "evidenciadoPor", "evidenciado por");
    private static final Map<String, String> CAMPOS_CUIDADO = campos("descricao", "descrição", "meta", "meta",
            "frequencia", "frequência", "status", "situação");
    private static final Map<String, String> CAMPOS_PRESCRICAO = campos("descricao", "descrição",
            "frequencia", "frequência", "horario", "horários");

    private SaeAlteracoes() {
    }

    static List<String> historico(JsonNode antes, JsonNode depois) {
        Set<String> chaves = new LinkedHashSet<>(ROTULOS.keySet());
        depois.fieldNames().forEachRemaining(chaves::add);
        antes.fieldNames().forEachRemaining(chaves::add);
        List<String> frases = new ArrayList<>();
        for (String chave : chaves) {
            // Os itens marcados das escalas ja aparecem pelo escore.
            if (antes.path(chave).isObject() || depois.path(chave).isObject()) continue;
            String de = valor(antes.path(chave));
            String para = valor(depois.path(chave));
            if (!de.equals(para)) {
                frases.add("alterou a avaliação, " + ROTULOS.getOrDefault(chave, chave) + ": " + mudanca(de, para));
            }
        }
        return frases;
    }

    static List<String> diagnosticos(JsonNode antes, JsonNode depois) {
        return lista("o diagnóstico", CAMPOS_DIAGNOSTICO, antes, depois);
    }

    static List<String> cuidados(JsonNode antes, JsonNode depois) {
        return lista("o cuidado do plano", CAMPOS_CUIDADO, antes, depois);
    }

    static List<String> prescricoes(JsonNode antes, JsonNode depois) {
        List<String> frases = lista("o item da prescrição", CAMPOS_PRESCRICAO, antes, depois);
        Map<String, JsonNode> antigos = porUuid(antes);
        for (JsonNode item : depois) {
            JsonNode antigo = antigos.get(item.path("uuid").asText(""));
            if (!item.path("checado").asBoolean(false) || (antigo != null && antigo.path("checado").asBoolean(false))) continue;
            frases.add(item.path("naoRealizado").asBoolean(false)
                    ? "registrou como NÃO REALIZADO o item da prescrição " + nome(item) + ", justificativa: "
                            + aspas(valor(item.path("justificativa")))
                    : "checou como realizado o item da prescrição " + nome(item));
        }
        return frases;
    }

    static List<String> evolucoes(JsonNode antes, JsonNode depois) {
        Map<String, JsonNode> antigos = porUuid(antes);
        List<String> frases = new ArrayList<>();
        for (JsonNode item : depois) {
            if (!antigos.containsKey(item.path("uuid").asText(""))) {
                frases.add("registrou evolução de enfermagem: " + aspas(valor(item.path("relato"))));
            }
        }
        return frases;
    }

    private static Map<String, JsonNode> porUuid(JsonNode lista) {
        Map<String, JsonNode> mapa = new LinkedHashMap<>();
        if (lista != null && lista.isArray()) {
            lista.forEach(item -> mapa.put(item.path("uuid").asText(""), item));
        }
        return mapa;
    }

    private static List<String> lista(String rotulo, Map<String, String> campos, JsonNode antes, JsonNode depois) {
        Map<String, JsonNode> antigos = porUuid(antes);
        Map<String, JsonNode> novos = porUuid(depois);
        List<String> frases = new ArrayList<>();
        novos.forEach((uuid, novo) -> {
            JsonNode antigo = antigos.get(uuid);
            List<String> detalhes = new ArrayList<>();
            campos.forEach((campo, nomeCampo) -> {
                String para = valor(novo.path(campo));
                if (antigo == null) {
                    if (!"descricao".equals(campo) && !para.isEmpty()) detalhes.add(nomeCampo + " " + aspas(para));
                } else {
                    String de = valor(antigo.path(campo));
                    if (!de.equals(para)) detalhes.add(nomeCampo + " " + mudanca(de, para));
                }
            });
            if (antigo == null) {
                frases.add("incluiu " + rotulo + " " + nome(novo)
                        + (detalhes.isEmpty() ? "" : " (" + String.join("; ", detalhes) + ")"));
            } else if (!detalhes.isEmpty()) {
                frases.add("alterou " + rotulo + " " + nome(antigo) + ": " + String.join("; ", detalhes));
            }
        });
        antigos.forEach((uuid, antigo) -> {
            if (novos.containsKey(uuid)) return;
            frases.add("excluiu " + rotulo + " " + nome(antigo) + (antigo.path("checado").asBoolean(false)
                    ? ", que já estava checado por " + valor(antigo.path("checadoPor")) + " em " + valor(antigo.path("checadoEm"))
                    : ""));
        });
        return frases;
    }

    private static Map<String, String> campos(String... pares) {
        Map<String, String> mapa = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) mapa.put(pares[i], pares[i + 1]);
        return mapa;
    }

    private static String nome(JsonNode item) {
        return aspas(valor(item.path("descricao")));
    }

    private static String mudanca(String de, String para) {
        return de.isEmpty() ? aspas(para) : "de " + aspas(de) + " para " + aspas(para);
    }

    private static String aspas(String texto) {
        return texto.isEmpty() ? "vazio" : "\"" + texto + "\"";
    }

    /** Texto do campo, cortado no limite do log; "Nao avaliado" conta como vazio. */
    static String valor(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        String texto;
        if (node.isArray()) {
            List<String> itens = new ArrayList<>();
            node.forEach(item -> itens.add(item.asText("")));
            texto = String.join(", ", itens);
        } else {
            texto = node.asText("");
        }
        texto = texto.replaceAll("\\s+", " ").trim();
        if ("NAO_AVALIADO".equals(texto)) return "";
        return texto.length() <= LIMITE_TEXTO ? texto : texto.substring(0, LIMITE_TEXTO) + "...";
    }
}
