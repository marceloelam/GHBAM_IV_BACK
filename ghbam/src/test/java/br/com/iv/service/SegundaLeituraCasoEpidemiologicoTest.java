package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SegundaLeituraCasoEpidemiologicoTest {

    private static String texto() {
        Map<String, String> secoes = new LinkedHashMap<>();
        secoes.put("Queixa principal", "<p>Febre e tosse h&aacute; 3 dias</p>");
        secoes.put("Triagem - anamnese", "JOAO DA SILVA refere viagem a Arábia Saudita, nega contato com camelos");
        secoes.put("Vazio", "");
        return SegundaLeituraCasoEpidemiologico.montarTexto(secoes, "JOAO DA SILVA");
    }

    @Test
    void textoSemNomeSemHtmlESemSecaoVazia() {
        String t = texto();
        assertFalse(t.contains("JOAO") || t.contains("SILVA"));
        assertTrue(t.contains("[paciente]"));
        assertTrue(t.contains("há 3 dias"));
        assertFalse(t.contains("<p>") || t.contains("Vazio"));
    }

    @Test
    void trechoInventadoEDescartado() {
        String r = "```json\n{\"leitura\":\"compatível\",\"motivo\":\"Febre, tosse e viagem.\",\"aFavor\":[\"viagem a Arábia Saudita\","
                + "\"paciente voltou de Dubai\"],\"contra\":[\"nega contato com camelos\"],\"falta\":[\"data da viagem\"]}\n```";
        Map<String, Object> m = SegundaLeituraCasoEpidemiologico.interpretar(r, texto());
        assertEquals("COMPATIVEL", m.get("leitura"));
        assertEquals(List.of("viagem a Arábia Saudita"), m.get("aFavor"));
        assertEquals(1, m.get("trechosDescartados"));
        assertEquals(List.of("nega contato com camelos"), m.get("contra"));
    }

    @Test
    void iaNuncaConfirmaNemDevolveForaDoFormato() {
        assertEquals("INSUFICIENTE", SegundaLeituraCasoEpidemiologico.interpretar("desculpe", texto()).get("leitura"));
        assertEquals("INSUFICIENTE", SegundaLeituraCasoEpidemiologico.interpretar("{\"leitura\":\"CONFIRMADO\"}", texto()).get("leitura"));
    }

    @Test
    void textoRespeitaOLimiteDoProvedor() {
        Map<String, String> secoes = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) secoes.put("S" + i, "abc ".repeat(3000));
        assertTrue(SegundaLeituraCasoEpidemiologico.montarTexto(secoes, "X").length() <= SegundaLeituraCasoEpidemiologico.LIMITE_TOTAL + 10);
    }
}
