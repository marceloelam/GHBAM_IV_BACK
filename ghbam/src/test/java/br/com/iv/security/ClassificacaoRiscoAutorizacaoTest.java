package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ClassificacaoRiscoAutorizacaoTest {

    private static AuthenticatedUser usuario(String cargo, String cbo, Map<String, Boolean> permissoes) {
        return new AuthenticatedUser("1", "999", "Teste", cargo, "UPA", "", "", "", cbo, "", "", "", false,
                permissoes);
    }

    @Test
    void enfermeiroEMedicoPodemClassificar() {
        assertTrue(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("ENFERMEIRO", "223505", Map.of())));
        assertTrue(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("MEDICO", "225125", Map.of())));
        assertTrue(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("MEDICO", "223115", Map.of())));
    }

    @Test
    void tecnicoEAuxiliarNaoPodem() {
        assertFalse(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("TECNICO", "322205", Map.of())));
        assertFalse(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("ENFERMEIRO", "322230", Map.of())));
        assertFalse(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("Técnico de Enfermagem", "", Map.of())));
        assertFalse(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("AUXILIAR DE ENFERMAGEM", null, Map.of())));
    }

    @Test
    void semCboECargoNaoTecnicoSegueLiberado() {
        assertTrue(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("ENFERMEIRO", "", Map.of())));
        assertTrue(ClassificacaoRiscoAutorizacao.podeClassificar(usuario("", "", Map.of())));
    }

    @Test
    void superusuarioSemprePode() {
        assertTrue(ClassificacaoRiscoAutorizacao
                .podeClassificar(usuario("TECNICO", "322205", Map.of("ksuperusuario", true))));
    }
}
