package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ExposicaoEpidemiologicaTriagemTest {

    @Test
    void normalizaRespostasELimpaDetalhe() {
        var e = ExposicaoEpidemiologicaTriagem.ler(Map.of("viagem", "sim", "viagemLocal", "Arábia Saudita <b>", "exposicaoAnimal", "talvez"));
        assertEquals("SIM", e.viagem());
        assertEquals("Arábia Saudita", e.viagemLocal());
        assertEquals(ExposicaoEpidemiologicaTriagem.NAO_PERGUNTADO, e.exposicaoAnimal());
    }

    @Test
    void doencaDoContatoNaoEntraNoTextoDasRegras() {
        var e = ExposicaoEpidemiologicaTriagem.ler(Map.of("contatoCaso", "SIM", "contatoCasoDoenca", "dengue"));
        assertFalse(ExposicaoEpidemiologicaTriagem.textoBusca(e).contains("dengue"));
        assertTrue(ExposicaoEpidemiologicaTriagem.textoLeitura("NAO", "", "SIM", "dengue", "", "").contains("dengue"));
    }

    @Test
    void recusaRespostaVaziaOuIncompleta() {
        assertNotNull(ExposicaoEpidemiologicaTriagem.validar(ExposicaoEpidemiologicaTriagem.ler(Map.of())));
        assertNotNull(ExposicaoEpidemiologicaTriagem.validar(ExposicaoEpidemiologicaTriagem.ler(Map.of("viagem", "SIM"))));
    }

    @Test
    void viagemEstruturadaAlimentaADefinicaoDeMers() {
        var e = ExposicaoEpidemiologicaTriagem.ler(Map.of("viagem", "SIM", "viagemLocal", "Arábia Saudita"));
        String texto = " febre tosse " + String.join(" ", DefinicaoCasoEpidemiologico.normalizar(ExposicaoEpidemiologicaTriagem.textoBusca(e).replace(" ", ","))) + " ";
        assertTrue(DefinicaoCasoEpidemiologico.atende(texto, "MERS-CoV", "mers"));
    }
}
