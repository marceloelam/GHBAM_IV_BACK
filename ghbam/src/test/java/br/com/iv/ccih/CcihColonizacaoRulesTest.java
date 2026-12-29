package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class CcihColonizacaoRulesTest {

    @Test
    void siglasNaOrdemDoCatalogoSemRepetir() {
        assertEquals("ERC/KPC, MRSA", CcihColonizacaoRules.siglas(List.of("MRSA", "ERC", "MRSA")));
        assertEquals("", CcihColonizacaoRules.siglas(List.of()));
    }

    @Test
    void motivoDaPrecaucaoCitaOsPerfis() {
        String m = CcihColonizacaoRules.motivoPrecaucao(List.of("VRE"));
        assertTrue(m.contains("VRE"));
        assertTrue(m.length() <= 500);
    }

    @Test
    void perfilInvalidoRecusado() {
        assertEquals("ESBL", CcihRules.codigo(CcihColonizacaoRules.PERFIS, "esbl", "Perfil"));
        assertThrows(IllegalArgumentException.class, () -> CcihRules.codigo(CcihColonizacaoRules.PERFIS, "XYZ", "Perfil"));
    }

    @Test
    void todoPerfilTemSiglaERotulo() {
        CcihColonizacaoRules.PERFIS.forEach((k, v) -> {
            assertTrue(!v.isBlank());
            assertTrue(CcihColonizacaoRules.SIGLAS.containsKey(k));
        });
        assertTrue(CcihRules.ISOLAMENTOS.containsKey(CcihColonizacaoRules.PRECAUCAO));
    }
}
