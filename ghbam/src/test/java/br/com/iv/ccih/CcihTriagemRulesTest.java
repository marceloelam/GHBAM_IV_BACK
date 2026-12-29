package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CcihTriagemRulesTest {

    @Test
    void nivel() {
        assertEquals("ALTA", CcihTriagemRules.nivel(true, true, true, false));
        assertEquals("ALTA", CcihTriagemRules.nivel(true, false, true, true));
        assertEquals("MEDIA", CcihTriagemRules.nivel(true, true, false, false));
        assertEquals("MEDIA", CcihTriagemRules.nivel(false, false, true, true));
        assertNull(CcihTriagemRules.nivel(true, false, false, true));
        assertNull(CcihTriagemRules.nivel(false, false, true, false));
    }

    @Test
    void criterioTemporalD3() {
        LocalDate adm = LocalDate.of(2026, 12, 10);
        assertFalse(CcihTriagemRules.aPartirDoD3(adm, LocalDate.of(2026, 12, 11)));
        assertTrue(CcihTriagemRules.aPartirDoD3(adm, LocalDate.of(2026, 12, 12)));
    }

    @Test
    void cultura() {
        assertEquals("SANGUE", CcihTriagemRules.tipoCultura("Hemocultura 2 amostras"));
        assertEquals("URINA", CcihTriagemRules.tipoCultura("UROCULTURA COM ANTIBIOGRAMA"));
        assertEquals("URINA", CcihTriagemRules.tipoCultura("URINOCULTURA + TSA"));
        assertEquals("SANGUE", CcihTriagemRules.tipoCultura("2 SETs DE HEMOCULTURA"));
        assertEquals("RESPIRATORIO", CcihTriagemRules.tipoCultura("Cultura de aspirado traqueal"));
        assertEquals("OUTRA", CcihTriagemRules.tipoCultura("Cultura de secreção de ferida"));
        assertNull(CcihTriagemRules.tipoCultura("Hemograma completo"));
    }

    @Test
    void sitio() {
        assertEquals("IPCSL", CcihTriagemRules.sitio(Set.of("CVC", "SVD"), Set.of("SANGUE")));
        assertEquals("ITU_AC", CcihTriagemRules.sitio(Set.of("SVD"), Set.of("URINA")));
        assertEquals("PAV", CcihTriagemRules.sitio(Set.of("TQT"), Set.of()));
        assertEquals("ITU", CcihTriagemRules.sitio(Set.of(), Set.of("URINA")));
        assertNull(CcihTriagemRules.sitio(Set.of(), Set.of("SANGUE")));
    }
}
