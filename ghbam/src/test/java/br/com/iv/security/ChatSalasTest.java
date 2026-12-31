package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class ChatSalasTest {
    private static AuthenticatedUser usuario(String cargo, Map<String, Boolean> permissoes) {
        return new AuthenticatedUser("1", "100", "Teste", cargo, "HMSFX", "", "", "", "", "", "", "", false, permissoes);
    }

    @Test
    void cadaCargoSoEntraNaGeralENaPropriaSala() {
        assertEquals(Set.of("geral", "enfermagem"), ChatSalas.permitidas(usuario("TÉCNICO DE ENFERMAGEM", Map.of())));
        assertEquals(Set.of("geral", "medico"), ChatSalas.permitidas(usuario("Médico Clínico", Map.of())));
        assertFalse(ChatSalas.podeAcessar(usuario("FARMACÊUTICO", Map.of()), "medico"));
        assertEquals(Set.of("geral"), ChatSalas.permitidas(usuario(null, Map.of())));
    }

    @Test
    void administrativoEPermissaoDeAdmEntramEmTodas() {
        assertTrue(ChatSalas.podeAcessar(usuario("RECEPCIONISTA", Map.of()), "medico"));
        assertTrue(ChatSalas.podeAcessar(usuario("MOTORISTA", Map.of("kadm", true)), "nir"));
    }

    @Test
    void semUsuarioSoAGeral() {
        assertTrue(ChatSalas.podeAcessar(null, ""));
        assertFalse(ChatSalas.podeAcessar(null, "medico"));
    }

    @Test
    void textoDaConversaNaoVaiParaOLog() {
        String log = AuditAlteracoes.descrever("criou", "ChatMensagem", 5, "", new Object[] { "paciente X piorou", "medico" },
                null, new String[] { "mensagem", "sala" });
        assertEquals("criou ChatMensagem #5 [mensagem: informado, sala: medico]", log);
    }
}
