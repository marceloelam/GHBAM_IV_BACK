package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.iv.controller.UnidadeModuloController;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoutePermissionCatalogHospitalTest {

    private final RoutePermissionCatalog catalog = new RoutePermissionCatalog();

    @Test
    void ouvidoriaSeparaFazerDeTratarEDeSerNotificado() {
        assertEquals(List.of("pouvidoria", "kadm"), de("ouvidoria/1"));
        assertEquals(List.of("pouvidorianotifica"), de("ouvidoria-alerta/1/ciencia"));
        org.junit.jupiter.api.Assertions.assertTrue(RbacRequestFilter.requiresOnlyAuthenticatedUser("ouvidoria-funcionario/minhas", "GET"));
        org.junit.jupiter.api.Assertions.assertFalse(RbacRequestFilter.requiresOnlyAuthenticatedUser("ouvidoria/1", "GET"));
    }

    @Test
    void relatoriosReunidosSoComAChavePropria() {
        assertEquals(List.of("prelatorioshospitalares"), de("relatorios-hospitalares"));
        assertEquals(List.of("prelatorioshospitalares"), de("relatorios-hospitalares/ouvidoria"));
    }

    private List<String> de(String rota) {
        return catalog.requiredPermissionsFor(rota).orElseThrow();
    }

    @Test
    void gestaoNaoEntraPorPerfilClinico() {
        for (String rota : List.of("custos/apuracao", "ouvidoria/1", "lavanderia", "residuos", "regulacao-externa", "quimioterapia/ciclos", "hemodialise")) {
            assertEquals(2, de(rota).size(), rota);
            assertFalse(de(rota).contains("kmedico"), rota);
            assertTrue(de(rota).contains("kadm"), rota);
        }
    }

    @Test
    void quemInternaVeLeitoEmLimpezaMasNaoOPainel() {
        assertTrue(de("higienizacao-leito/situacao").containsAll(List.of("krecepcao", "kmedico", "pnir")));
        assertFalse(de("higienizacao-leito/painel").contains("krecepcao"));
        assertEquals("NUCLEO", ModuloRequestFilter.moduloDoCaminho("higienizacao-leito/situacao"));
        assertEquals("HOTELARIA", ModuloRequestFilter.moduloDoCaminho("higienizacao-leito/painel"));
    }

    @Test
    void coletaRegistraAmostraSemVerABancada() {
        assertTrue(de("lab-interface/amostras").contains("pcoleta"));
        assertFalse(de("lab-interface/fila").contains("pcoleta"));
    }

    @Test
    void historicoAntigoDaHemoterapiaContinuaAberto() {
        assertEquals(List.of("phemoterapia", "kenfermagem", "kmedico", "kadm"), de("assistencial/hemoterapia"));
        assertTrue(UnidadeModuloController.FIXOS.contains("NUCLEO"));
    }
}
