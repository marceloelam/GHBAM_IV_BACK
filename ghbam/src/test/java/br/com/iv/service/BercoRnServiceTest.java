package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BercoRnServiceTest {

    @Test
    void nomeNovoSegueOPadraoDaEquipe() {
        assertEquals("301K RN", BercoRnService.nomeNovoLeitoRn("301K", 1));
        assertEquals("301K RN2", BercoRnService.nomeNovoLeitoRn("301K", 2));
    }

    @Test
    void nomeNovoCabeNaColunaDe30Caracteres() {
        assertTrue(BercoRnService.nomeNovoLeitoRn("ALOJAMENTO CONJUNTO LEITO 12345", 99).length() <= 30);
    }

    @Test
    void reconheceLeitosDeRnCadastradosAMao() {
        assertEquals(1, BercoRnService.numeroDoLeitoRn("301K RN", "301K"));
        assertEquals(2, BercoRnService.numeroDoLeitoRn("301K RN2", "301K"));
        assertEquals(1, BercoRnService.numeroDoLeitoRn("201/1RN", "201/1"));
        assertEquals(1, BercoRnService.numeroDoLeitoRn("201/5 RN.", "201/5"));
        assertEquals(2, BercoRnService.numeroDoLeitoRn("301 B RN2", "301B"));
        assertEquals(1, BercoRnService.numeroDoLeitoRn("505 A RN", "505 A"));
    }

    @Test
    void naoConfundeLeitoDeOutraMae() {
        assertNull(BercoRnService.numeroDoLeitoRn("301K", "301K"));
        assertNull(BercoRnService.numeroDoLeitoRn("301C2 RN", "301C"));
        assertNull(BercoRnService.numeroDoLeitoRn("301A RN", "301"));
        assertNull(BercoRnService.numeroDoLeitoRn("201/10 RN", "201/1"));
    }

    @Test
    void identificaLeitoDeRn() {
        assertTrue(BercoRnService.ehLeitoDeRn("301K RN"));
        assertTrue(BercoRnService.ehLeitoDeRn("201/5 RN."));
        assertFalse(BercoRnService.ehLeitoDeRn("301K"));
    }
}
