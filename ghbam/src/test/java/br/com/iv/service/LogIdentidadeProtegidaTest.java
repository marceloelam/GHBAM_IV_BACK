package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** O LogService anexa o usuario da sessao a todo evento; na manifestacao da ouvidoria isso denunciaria o autor. */
class LogIdentidadeProtegidaTest {

    @Test
    void naoAnexaUsuarioQuandoAIdentidadeEProtegida() {
        assertTrue(LogService.jaIdentificaUsuario("OUVIDORIA: manifestação 2027-000001 recebida | usuario=identidade protegida", "JOSE"));
        assertFalse(LogService.jaIdentificaUsuario("OUVIDORIA: manifestação 2027-000001 recebida", "JOSE"));
    }
}
