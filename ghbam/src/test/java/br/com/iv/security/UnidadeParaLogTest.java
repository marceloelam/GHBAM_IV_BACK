package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class UnidadeParaLogTest {

    @Test
    void sessaoVenceOCabecalho() {
        assertEquals("VILA_GENY", SecurityPermissionService.escolherUnidadeParaLog("VILA_GENY", "HMSFX"));
    }

    @Test
    void semTokenUsaAUnidadeDaTela() {
        assertEquals("VILA_GENY", SecurityPermissionService.escolherUnidadeParaLog("", "VILA_GENY:Vila Geny"));
        assertEquals("VILA_GENY", SecurityPermissionService.escolherUnidadeParaLog(null, "VILA_GENY, VILA_GENY"));
    }

    @Test
    void semUnidadeDefinidaNaoSubstituiADoModulo() {
        assertEquals("", SecurityPermissionService.escolherUnidadeParaLog("TODAS", null));
        assertEquals("", SecurityPermissionService.escolherUnidadeParaLog("", "GERAL"));
    }
}
