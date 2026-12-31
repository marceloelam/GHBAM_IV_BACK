package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.security.AuthenticatedUser;

class ChatPacienteServiceTest {
    private static AuthenticatedUser com(String permissao) {
        return new AuthenticatedUser("1", "100", "Teste", "X", "HMSFX", "", "", "", "", "", "", "", false, Map.of(permissao, true));
    }

    @Test
    void soQuemVeOBamNoSistemaVeOPacienteNoChat() {
        assertTrue(ChatPacienteService.podeVerPaciente(com("kenfermagem")));
        assertFalse(ChatPacienteService.podeVerPaciente(com("pchatprofissionais")));
        assertFalse(ChatPacienteService.podeVerPaciente(null));
    }

    @Test
    void buscaCurtaNaoVaiAoBancoECuringaEDigitadoComoTexto() {
        assertEquals(List.of(), new ChatPacienteService().buscar("jo", "HMSFX"));
        assertEquals("A!%B!_C!!", ChatPacienteService.escapar("A%B_C!"));
    }
}
