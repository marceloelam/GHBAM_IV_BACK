package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.controller.UnidadeModuloController;

class ModuloRequestFilterTest {

    @Test
    void gestaoDaCcihPertenceAoModuloCcih() {
        assertEquals("CCIH", ModuloRequestFilter.moduloDoCaminho("/ccih/painel"));
        assertEquals("CCIH", ModuloRequestFilter.moduloDoCaminho("ccih/casos/10/confirmar"));
    }

    @Test
    void avisosDeSegurancaDaCcihNuncaSaoTravados() {
        for (String rota : List.of("ccih/assistencia/bam/1", "ccih/assistencia/solicitar-antimicrobiano",
                "ccih/alerta/pacientes", "ccih/catalogos")) {
            assertTrue(UnidadeModuloController.FIXOS.contains(ModuloRequestFilter.moduloDoCaminho(rota)), rota);
        }
    }

    @Test
    void moduloSemLinhaNasceLigado() {
        assertTrue(UnidadeModuloController.completar(List.of()).values().stream().allMatch(Boolean::booleanValue));
    }

    @Test
    void ccihSemLinhaAcompanhaInternacaoDesligada() {
        Map<String, Boolean> estado = UnidadeModuloController.completar(
                List.<Object[]>of(new Object[] { "INTERNACAO", false }, new Object[] { "VIGILANCIA", false }));
        assertFalse(estado.get("CCIH"));
        assertTrue(estado.get("PA"));
        assertTrue(estado.get("VIGILANCIA"));
    }

    @Test
    void ccihPodeSerDesligadaSozinha() {
        Map<String, Boolean> estado = UnidadeModuloController.completar(
                List.<Object[]>of(new Object[] { "CCIH", false }));
        assertFalse(estado.get("CCIH"));
        assertTrue(estado.get("INTERNACAO"));
    }
}
