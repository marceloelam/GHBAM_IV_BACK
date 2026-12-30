package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class RoutePermissionCatalogConferenciaMedicamentoTest {

    private final RoutePermissionCatalog catalog = new RoutePermissionCatalog();

    @Test
    void tecnicoDeEnfermagemConfereEmbalagemMasNaoAcessaRestoDoCdss() {
        List<String> conferencia = catalog.requiredPermissionsFor("cdss/conferencia-medicamento").orElseThrow();
        assertTrue(conferencia.contains("ktcenfermagem"));
        assertTrue(conferencia.contains("kenfermagem"));

        List<String> override = catalog.requiredPermissionsFor("cdss/alertas/override").orElseThrow();
        assertFalse(override.contains("ktcenfermagem"));
    }

    @Test
    void tecnicoDeEnfermagemLeAlergiaEExameCriticoSemRegistrarCiencia() {
        assertTrue(catalog.requiredPermissionsFor("prontuario-clinico/alergias-ativas/1").orElseThrow().contains("ktcenfermagem"));
        List<String> leitura = catalog.requiredPermissionsFor("cdss/resultado-critico/bam/1").orElseThrow();
        List<String> ciencia = catalog.requiredPermissionsFor("cdss/resultado-critico/ciencia").orElseThrow();
        assertTrue(leitura.contains("ktcenfermagem"));
        assertTrue(leitura.containsAll(ciencia));
        assertFalse(ciencia.contains("ktcenfermagem"));
        assertFalse(catalog.requiredPermissionsFor("prontuario-clinico/paciente/1").orElseThrow().contains("ktcenfermagem"));
    }
}
