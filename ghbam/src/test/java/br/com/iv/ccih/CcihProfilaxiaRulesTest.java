package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

class CcihProfilaxiaRulesTest {

    private static final LocalDateTime INCISAO = LocalDateTime.of(2026, 12, 10, 10, 0);

    @Test
    void momentoDaDoseEmRelacaoAIncisao() {
        assertEquals("SEM_REGISTRO", CcihProfilaxiaRules.momento(null, null, null, INCISAO));
        assertEquals("NAO_INDICADA", CcihProfilaxiaRules.momento(false, null, null, INCISAO));
        assertEquals("SEM_DOSE", CcihProfilaxiaRules.momento(true, "Cefazolina", null, INCISAO));
        assertEquals("SEM_INCISAO", CcihProfilaxiaRules.momento(true, "Cefazolina", INCISAO, null));
        assertEquals("NO_TEMPO", CcihProfilaxiaRules.momento(true, "Cefazolina", INCISAO.minusMinutes(60), INCISAO));
        assertEquals("NO_TEMPO", CcihProfilaxiaRules.momento(true, "Cefazolina", INCISAO, INCISAO));
        assertEquals("ANTECIPADA", CcihProfilaxiaRules.momento(true, "Cefazolina", INCISAO.minusMinutes(61), INCISAO));
        assertEquals("APOS_INCISAO", CcihProfilaxiaRules.momento(true, "Cefazolina", INCISAO.plusMinutes(5), INCISAO));
    }

    @Test
    void vancomicinaEFluoroquinolonaTemJanelaDe120Minutos() {
        assertEquals(120, CcihProfilaxiaRules.janelaMinutos("Vancomicina 1 g"));
        assertEquals(120, CcihProfilaxiaRules.janelaMinutos("CIPROFLOXACINO"));
        assertEquals(60, CcihProfilaxiaRules.janelaMinutos("Cefazolina 2 g"));
        assertEquals("NO_TEMPO", CcihProfilaxiaRules.momento(true, "Vancomicina", INCISAO.minusMinutes(110), INCISAO));
    }

    @Test
    void cirurgiaCardiacaPode48Horas() {
        assertEquals(48, CcihProfilaxiaRules.limiteHoras("REVASCULARIZAÇÃO MIOCÁRDICA C/ USO DE EXTRACORPÓREA"));
        assertEquals(48, CcihProfilaxiaRules.limiteHoras("Troca valvar"));
        assertEquals(24, CcihProfilaxiaRules.limiteHoras("PARTO CESARIANO"));
        assertEquals(24, CcihProfilaxiaRules.limiteHoras(null));
    }

    @Test
    void duracaoPelasDispensacoesDepoisDoFim() {
        LocalDateTime fim = INCISAO.plusHours(2);
        assertEquals("ADEQUADA", CcihProfilaxiaRules.duracao(fim, 24, false, List.of(fim.plusHours(8), fim.plusHours(24))));
        assertEquals("PROLONGADA", CcihProfilaxiaRules.duracao(fim, 24, false, List.of(fim.plusHours(30))));
        // Muito depois do limite e outro episodio, nao continuacao da profilaxia.
        assertEquals("ADEQUADA", CcihProfilaxiaRules.duracao(fim, 24, false, List.of(fim.plusHours(24 + 73))));
        assertEquals("ADEQUADA", CcihProfilaxiaRules.duracao(fim, 48, false, List.of(fim.plusHours(40))));
        assertEquals("EM_TRATAMENTO", CcihProfilaxiaRules.duracao(fim, 24, true, List.of(fim.plusHours(30))));
        assertNull(CcihProfilaxiaRules.duracao(null, 24, false, List.of()));
    }

    @Test
    void percentualComUmaCasa() {
        assertEquals(66.7, CcihProfilaxiaRules.percentual(2, 3));
        assertNull(CcihProfilaxiaRules.percentual(0, 0));
    }
}
