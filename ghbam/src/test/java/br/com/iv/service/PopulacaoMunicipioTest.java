package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import br.com.iv.service.PopulacaoMunicipio.Municipio;

class PopulacaoMunicipioTest {

    private static final Municipio ITAGUAI = new Municipio(124040, "Itaguaí", "RJ");

    @Test
    void arquivoTemOMunicipioComCodigoDe6Ou7Digitos() {
        assertEquals("Itaguaí", PopulacaoMunicipio.de("330200").nome());
        assertEquals(PopulacaoMunicipio.de("330200"), PopulacaoMunicipio.de("3302007"));
        assertTrue(PopulacaoMunicipio.ano() >= 2026);
        assertNull(PopulacaoMunicipio.de("999999"));
        assertNull(PopulacaoMunicipio.de(null));
    }

    @Test
    void taxaComUmaCasa() {
        assertEquals(100.0, PopulacaoMunicipio.taxa100mil(50, new Municipio(50_000, "X", "RJ")));
        assertEquals(9.7, PopulacaoMunicipio.taxa100mil(12, ITAGUAI));
        assertEquals(0.0, PopulacaoMunicipio.taxa100mil(0, ITAGUAI));
    }

    @Test
    void moradorPeloMunicipioDoCadastro() {
        assertTrue(PopulacaoMunicipio.ehMorador("ITAGUAI", ITAGUAI));
        assertTrue(PopulacaoMunicipio.ehMorador("Itaguaí - RJ", ITAGUAI));
        assertTrue(PopulacaoMunicipio.ehMorador(null, ITAGUAI));
        assertFalse(PopulacaoMunicipio.ehMorador("SEROPEDICA", ITAGUAI));
        assertFalse(PopulacaoMunicipio.ehMorador("ITAGUAI DO SUL", ITAGUAI));
    }
}
