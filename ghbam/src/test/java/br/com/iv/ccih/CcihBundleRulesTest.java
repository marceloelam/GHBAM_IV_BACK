package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihBundleRulesTest {

    private static Map<String, String> todos(CcihBundleRules.Bundle b, String resposta) {
        Map<String, String> m = new HashMap<>();
        b.itens().forEach(i -> m.put(i.codigo(), resposta));
        return m;
    }

    @Test
    void tudoOuNada() {
        CcihBundleRules.Bundle b = CcihBundleRules.BUNDLES.get("CVC_MANUTENCAO");
        Map<String, String> r = todos(b, "SIM");
        assertTrue(CcihBundleRules.conforme(b, r));
        r.put("CURATIVO", "NAO");
        assertFalse(CcihBundleRules.conforme(b, r));
    }

    @Test
    void naoSeAplicaSoOndePermitido() {
        CcihBundleRules.Bundle pav = CcihBundleRules.BUNDLES.get("PAV");
        Map<String, String> r = todos(pav, "SIM");
        r.put("SEDACAO", "NA");
        r.put("CUFF", "NA");
        assertTrue(CcihBundleRules.conforme(pav, r));
        r.put("CABECEIRA", "NA");
        assertThrows(IllegalArgumentException.class, () -> CcihBundleRules.conforme(pav, r));
    }

    @Test
    void itemFaltandoOuDesconhecido() {
        CcihBundleRules.Bundle b = CcihBundleRules.BUNDLES.get("SVD_MANUTENCAO");
        Map<String, String> r = todos(b, "SIM");
        r.remove("BOLSA");
        assertThrows(IllegalArgumentException.class, () -> CcihBundleRules.conforme(b, r));
        Map<String, String> r2 = todos(b, "SIM");
        r2.put("XYZ", "SIM");
        assertThrows(IllegalArgumentException.class, () -> CcihBundleRules.conforme(b, r2));
        Map<String, String> r3 = todos(b, "TALVEZ");
        assertThrows(IllegalArgumentException.class, () -> CcihBundleRules.conforme(b, r3));
    }

    @Test
    void bundlesPorDispositivo() {
        assertEquals("CVC_MANUTENCAO", CcihBundleRules.doDispositivo("PICC").get(0).codigo());
        assertEquals(2, CcihBundleRules.doDispositivo("SVD").size());
        assertEquals("PAV", CcihBundleRules.doDispositivo("TQT").get(0).codigo());
        assertTrue(CcihBundleRules.doDispositivo("AVP").isEmpty());
        assertEquals(66.7, CcihBundleRules.percentual(2, 3));
    }
}
