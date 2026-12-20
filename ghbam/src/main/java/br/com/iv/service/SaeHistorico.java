package br.com.iv.service;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.cdss.entity.RegistroBeiraLeito;
import br.com.iv.entity.SaeEnfermagem;

/** Texto da SAE para a linha do tempo do historico e do prontuario completo. */
public final class SaeHistorico {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SaeHistorico() {
    }

    public static String titulo(SaeEnfermagem sae) {
        String tipo = "PEDIATRICA".equals(sae.getTipoSae()) ? " pediátrica" : "CTI".equals(sae.getTipoSae()) ? " CTI" : "";
        return "SAE de enfermagem" + tipo;
    }

    public static String status(SaeEnfermagem sae) {
        String status = "CONCLUIDA".equals(sae.getStatus()) ? "Concluída" : "Em andamento";
        return sae.getVersao() != null && sae.getVersao() > 1 ? status + ", retificação versão " + sae.getVersao() : status;
    }

    public static String conteudo(SaeEnfermagem sae, List<RegistroBeiraLeito> execucoes) {
        StringBuilder html = new StringBuilder();
        JsonNode historico = ler(sae.getHistoricoJson(), "{}");
        paragrafo(html, "Queixa principal", historico.path("queixa").asText("").trim());
        paragrafo(html, "Alergias", historico.path("alergias").asText("").trim());
        paragrafo(html, "Escalas", escalas(historico));

        List<String> itens = new ArrayList<>();
        for (JsonNode d : ler(sae.getDiagnosticosJson(), "[]")) {
            String resultado = SaeAlteracoes.valor(d.path("resultadoEsperado"));
            itens.add(SaeAlteracoes.valor(d.path("descricao")) + (resultado.isEmpty() ? "" : ". Resultado esperado: " + resultado));
        }
        lista(html, "Diagnósticos de enfermagem", itens);

        itens = new ArrayList<>();
        for (JsonNode p : ler(sae.getPrescricoesJson(), "[]")) {
            String uuid = p.path("uuid").asText("");
            long feitos = contar(execucoes, uuid, "FEITO");
            long naoFeitos = contar(execucoes, uuid, "NAO_REALIZADO");
            if (p.path("checado").asBoolean(false)) {
                if (p.path("naoRealizado").asBoolean(false)) naoFeitos++;
                else feitos++;
            }
            String frequencia = SaeAlteracoes.valor(p.path("frequencia"));
            itens.add(SaeAlteracoes.valor(p.path("descricao")) + (frequencia.isEmpty() ? "" : " (" + frequencia + ")") + ": "
                    + (feitos + naoFeitos == 0 ? "sem checagem"
                            : "realizado " + feitos + "x" + (naoFeitos == 0 ? "" : ", não realizado " + naoFeitos + "x")));
        }
        lista(html, "Prescrição de enfermagem", itens);

        itens = new ArrayList<>();
        for (JsonNode e : ler(sae.getEvolucoesJson(), "[]")) {
            String autor = SaeAlteracoes.valor(e.path("profissional").path("nome"));
            itens.add((autor.isEmpty() ? "" : autor + ": ") + e.path("relato").asText("").trim());
        }
        lista(html, "Evolução", itens);
        return html.length() == 0 ? "<p>Sem detalhe registrado.</p>" : html.toString();
    }

    private static String escalas(JsonNode historico) {
        List<String> partes = new ArrayList<>();
        for (String[] campo : new String[][] { { "morseEscore", "Morse" }, { "bradenEscore", "Braden" },
                { "humptyDumptyEscore", "Humpty Dumpty" }, { "glasgow", "Glasgow" }, { "rass", "RASS" } }) {
            String valor = SaeAlteracoes.valor(historico.path(campo[0]));
            if (!valor.isEmpty()) partes.add(campo[1] + " " + valor);
        }
        return String.join(", ", partes);
    }

    private static long contar(List<RegistroBeiraLeito> execucoes, String uuid, String etapa) {
        return execucoes.stream().filter(r -> uuid.equals(r.getGrupo()) && etapa.equals(r.getEtapa())).count();
    }

    private static void paragrafo(StringBuilder html, String rotulo, String valor) {
        if (!valor.isEmpty()) html.append("<p><strong>").append(rotulo).append(":</strong> ").append(escapar(valor)).append("</p>");
    }

    private static void lista(StringBuilder html, String rotulo, List<String> itens) {
        if (itens.isEmpty()) return;
        html.append("<p><strong>").append(rotulo).append(":</strong></p>");
        itens.forEach(item -> html.append("<p>&bull; ").append(escapar(item)).append("</p>"));
    }

    private static String escapar(String texto) {
        return texto.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\n", "<br>");
    }

    private static JsonNode ler(String json, String padrao) {
        try {
            return MAPPER.readTree(json == null || json.isBlank() ? padrao : json);
        } catch (JsonProcessingException e) {
            return "[]".equals(padrao) ? MAPPER.createArrayNode() : MAPPER.createObjectNode();
        }
    }
}
