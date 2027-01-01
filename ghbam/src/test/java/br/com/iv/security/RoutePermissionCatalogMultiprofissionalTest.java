package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class RoutePermissionCatalogMultiprofissionalTest {

    private static final List<String> MULTI = List.of("kfisioterapia", "kassistencia", "knutricao",
            "kfonoaudiologia", "kpsicologia");

    private final RoutePermissionCatalog catalog = new RoutePermissionCatalog();

    private List<String> de(String rota) {
        return catalog.requiredPermissionsFor(rota).orElseThrow();
    }

    @Test
    void dentistaEMultiLeemAlergiaSinaisEPesoDoPaciente() {
        for (String rota : List.of("prontuario-clinico/alergias-ativas/1", "cdss/news2/bam/1", "cdss/peso/bam/1")) {
            assertTrue(de(rota).containsAll(MULTI), rota);
            assertTrue(de(rota).contains("kdentista"), rota);
        }
    }

    @Test
    void quemJaLiaContinuaLendo() {
        assertTrue(de("cdss/news2/bam/1").containsAll(de("cdss/alertas")));
        assertTrue(de("cdss/peso/bam/1").containsAll(de("cdss/alertas")));
        assertTrue(de("api/ia/perguntar").containsAll(de("api/ia")));
    }

    @Test
    void liberacaoNaoAlcancaORestoDoProntuarioNemDaIa() {
        assertTrue(de("api/ia/perguntar").containsAll(MULTI));
        assertFalse(de("api/ia").contains("knutricao"));
        assertFalse(de("prontuario-clinico/paciente/1").contains("kdentista"));
        assertFalse(de("cdss/alertas").contains("kdentista"));
    }
}
