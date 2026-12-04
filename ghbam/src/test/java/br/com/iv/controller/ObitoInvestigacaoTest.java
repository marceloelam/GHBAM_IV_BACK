package br.com.iv.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class ObitoInvestigacaoTest {
    private static final LocalDate OBITO = LocalDate.of(2026, 12, 4);

    @Test
    void obitoNaGravidezOuPuerperioEMaterno() {
        assertEquals("MATERNO", ObitoInvestigacao.classificar("F", "28", "1998-03-10", OBITO, "No parto"));
        assertEquals("MATERNO", ObitoInvestigacao.classificar("Feminino", "", null, OBITO, "Até 42 dias após o parto"));
        assertEquals("MATERNO", ObitoInvestigacao.classificar("F", "52", null, OBITO, "De 43 dias a 1 ano após o parto"));
    }

    @Test
    void mulherDe10a49AnosForaDoCicloEIdadeFertil() {
        assertEquals("MULHER_IDADE_FERTIL", ObitoInvestigacao.classificar("F", "35", null, OBITO, "Não ocorreu nesse período"));
        assertEquals("MULHER_IDADE_FERTIL", ObitoInvestigacao.classificar("F", "", "2016/12/04", OBITO, "")); // 10 anos exatos
        assertNull(ObitoInvestigacao.classificar("F", "50", null, OBITO, "Ignorado / Não se aplica"));
        assertNull(ObitoInvestigacao.classificar("M", "35", null, OBITO, "No parto"));
    }

    @Test
    void menorDeUmAnoEInfantil() {
        assertEquals("INFANTIL", ObitoInvestigacao.classificar("M", "", "2026-02-01", OBITO, ""));
        assertEquals("INFANTIL", ObitoInvestigacao.classificar("F", "3 meses", null, OBITO, ""));
        assertEquals("INFANTIL", ObitoInvestigacao.classificar("M", "12 dias", null, OBITO, ""));
        assertNull(ObitoInvestigacao.classificar("M", "1 ano", null, OBITO, ""));
    }

    @Test
    void dataDeNascimentoPrevaleceSobreIdadeDigitada() {
        // Cadastro grava aaaa/MM/dd; idade digitada desatualizada nao pode vencer a data.
        assertEquals("INFANTIL", ObitoInvestigacao.classificar("M", "1", "04/06/2026", OBITO, ""));
    }

    @Test
    void semIdadeNemNascimentoNaoClassifica() {
        assertNull(ObitoInvestigacao.classificar("F", "", "", OBITO, ""));
    }

    @Test
    void consultaDaVigilanciaAceitaEscopoMunicipalEMantemSumarioDaMesmaUnidade() {
        String sql = VigilanciaEpidemiologicaController.SQL_OBITOS_INVESTIGACAO;
        org.junit.jupiter.api.Assertions.assertTrue(sql.contains("(:unidade = '' OR b.unidade = :unidade)"));
        org.junit.jupiter.api.Assertions.assertTrue(sql.contains("s.unidade = b.unidade"));
        org.junit.jupiter.api.Assertions.assertFalse(sql.replace("OR b.unidade = :unidade", "").contains("b.unidade = :unidade"));
        org.junit.jupiter.api.Assertions.assertTrue(sql.contains("b.unidade\nFROM obitos o"));
    }

    @Test
    void numeroDaDoComparaSoDigitos() {
        assertEquals("12345678", SumarioObitoController.digitosDo(" 1234567-8 "));
        assertNull(SumarioObitoController.digitosDo("—"));
        assertNull(SumarioObitoController.digitosDo(null));
    }
}
