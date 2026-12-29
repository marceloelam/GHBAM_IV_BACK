package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class CcihHigieneRulesTest {

    @Test
    void adesaoContaFriccaoELavagem() {
        assertTrue(CcihHigieneRules.adesao("FRICCAO"));
        assertTrue(CcihHigieneRules.adesao("LAVAGEM"));
        assertFalse(CcihHigieneRules.adesao("NAO_REALIZADA"));
        assertEquals(66.7, CcihHigieneRules.percentual(2, 3));
        assertNull(CcihHigieneRules.percentual(0, 0));
    }

    @Test
    void mlPorPacienteDia() {
        assertEquals(20.0, CcihHigieneRules.mlPorPacienteDia(new BigDecimal("6000"), 300));
        assertEquals(12.3, CcihHigieneRules.mlPorPacienteDia(new BigDecimal("3700"), 300));
        assertNull(CcihHigieneRules.mlPorPacienteDia(new BigDecimal("500"), 0));
        assertNull(CcihHigieneRules.mlPorPacienteDia(null, 30));
    }

    @Test
    void reconhecePreparacaoAlcoolicaDoAlmoxarifado() {
        assertTrue(CcihHigieneRules.preparacaoAlcoolica("ÁLCOOL GEL 70% 500ML"));
        assertTrue(CcihHigieneRules.preparacaoAlcoolica("Preparação alcoólica para as mãos 1 L"));
        assertTrue(CcihHigieneRules.preparacaoAlcoolica("ALCOOL ESPUMA ANTISSEPTICO 800 ML"));
        assertFalse(CcihHigieneRules.preparacaoAlcoolica("ALCOOL ETILICO 70% LIQUIDO 1L"));
        assertFalse(CcihHigieneRules.preparacaoAlcoolica("SABONETE LIQUIDO 5L"));
    }

    @Test
    void volumeDaEmbalagem() {
        assertEquals(0, new BigDecimal("500").compareTo(CcihHigieneRules.mlDaDescricao("ALCOOL GEL 70% 500ML")));
        assertEquals(0, new BigDecimal("1000").compareTo(CcihHigieneRules.mlDaDescricao("Preparação alcoólica 1 L")));
        assertEquals(0, new BigDecimal("800").compareTo(CcihHigieneRules.mlDaDescricao("ESPUMA 800 ml")));
        assertEquals(0, new BigDecimal("1500").compareTo(CcihHigieneRules.mlDaDescricao("REFIL 1,5 LITROS")));
        assertNull(CcihHigieneRules.mlDaDescricao("ALCOOL GEL 70% FRASCO"));
    }
}
