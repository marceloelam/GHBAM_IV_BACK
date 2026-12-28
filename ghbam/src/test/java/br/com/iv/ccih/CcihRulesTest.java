package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihRulesTest {

    private static final LocalDate D = LocalDate.of(2026, 12, 1);

    @Test
    void reconheceAntimicrobianoRestritoPeloNome() {
        assertTrue(CcihRules.antimicrobianoRestrito("Meropenem 1 g"));
        assertTrue(CcihRules.antimicrobianoRestrito("ceftazidima/avibactam"));
        assertTrue(CcihRules.antimicrobianoRestrito("Polimixina B 500.000 UI"));
        assertTrue(CcihRules.antimicrobianoRestrito("Anfotericina B lipossomal"));
        assertFalse(CcihRules.antimicrobianoRestrito("Ceftriaxona"));
        assertFalse(CcihRules.antimicrobianoRestrito("Anfotericina B desoxicolato"));
        assertFalse(CcihRules.antimicrobianoRestrito(null));
    }

    @Test
    void densidadePorMilDispositivosDia() {
        assertEquals(4.3, CcihRules.densidade(3, 700));
        assertEquals(0.0, CcihRules.densidade(0, 120));
        assertNull(CcihRules.densidade(2, 0));
    }

    @Test
    void validaCatalogoEDias() {
        assertEquals("PAV", CcihRules.codigo(CcihRules.SITIOS, " pav ", "Sitio"));
        assertThrows(IllegalArgumentException.class, () -> CcihRules.codigo(CcihRules.SITIOS, "XYZ", "Sitio"));
        assertThrows(IllegalArgumentException.class, () -> CcihRules.diasValidos(0, 30));
        assertEquals(LocalDate.of(2026, 12, 7), CcihRules.liberadoAte(D, 7));
    }

    @Test
    void alertaDoisCasosDoMesmoMicrorganismoNoSetorEm14Dias() {
        List<Map<String, Object>> a = CcihRules.alertasSurto(List.of(
                new CcihRules.CasoSurto(1, "UTI", "IPCSL", "Klebsiella pneumoniae", D),
                new CcihRules.CasoSurto(2, "uti", "PAV", "KLEBSIELLA PNEUMONIAE", D.plusDays(10))));
        assertEquals(1, a.size());
        assertEquals("MICRORGANISMO", a.get(0).get("tipo"));
        assertEquals(2, a.get(0).get("casos"));
    }

    @Test
    void naoAlertaForaDaJanelaOuEmSetoresDiferentes() {
        assertTrue(CcihRules.alertasSurto(List.of(
                new CcihRules.CasoSurto(1, "UTI", "IPCSL", "Klebsiella", D),
                new CcihRules.CasoSurto(2, "UTI", "PAV", "Klebsiella", D.plusDays(14)))).isEmpty());
        assertTrue(CcihRules.alertasSurto(List.of(
                new CcihRules.CasoSurto(1, "UTI", "IPCSL", "Klebsiella", D),
                new CcihRules.CasoSurto(2, "CLINICA", "PAV", "Klebsiella", D))).isEmpty());
    }

    @Test
    void alertaTresCasosDoMesmoSitio() {
        List<Map<String, Object>> a = CcihRules.alertasSurto(List.of(
                new CcihRules.CasoSurto(1, "UTI", "PAV", null, D),
                new CcihRules.CasoSurto(2, "UTI", "PAV", "", D.plusDays(3)),
                new CcihRules.CasoSurto(3, "UTI", "PAV", null, D.plusDays(9))));
        assertEquals(1, a.size());
        assertEquals("SITIO", a.get(0).get("tipo"));
        assertEquals(List.of(1L, 2L, 3L), a.get(0).get("ids"));
    }
}
