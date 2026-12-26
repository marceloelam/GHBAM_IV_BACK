package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.service.LaboratorioEscoresRisco.Linha;

class LaboratorioEscoresRiscoTest {

    private static Linha linha(int id, String nome, String loinc, String valor, String unidade) {
        return new Linha(id, 10, "2026/12/01", nome, loinc, valor, unidade);
    }

    @Test
    void ficaOMaisRecenteDeCadaExameNaUnidadeDaFormula() {
        Map<String, Map<String, Object>> r = LaboratorioEscoresRisco.escolher(List.of(
                linha(30, "COLESTEROL TOTAL", null, "212", "mg/dL"),
                linha(30, "HDL-Colesterol", null, "48", "mg/dL"),
                linha(30, "Creatinina", null, "1,1", "mg/dL"),
                linha(20, "Colesterol total", null, "180", "mg/dL"),
                linha(20, "Relação albumina/creatinina", null, "45", "mg/g")));
        assertEquals(212.0, r.get("colesterolTotal").get("valor"));
        assertEquals(48.0, r.get("hdl").get("valor"));
        assertEquals(1.1, r.get("creatinina").get("valor"));
        assertEquals(45.0, r.get("albuminuria").get("valor"));
        assertEquals(30, r.get("colesterolTotal").get("idpedidoresultado"));
    }

    @Test
    void outraUnidadeOuLoincDeOutroExameFicaDeFora() {
        Map<String, Map<String, Object>> r = LaboratorioEscoresRisco.escolher(List.of(
                linha(9, "Creatinina", null, "97", "µmol/L"),
                linha(8, "Creatinina", "2161-8", "120", "mg/dL"),
                linha(7, "Colesterol total", null, "5,2", "mmol/L"),
                linha(6, "HDL", null, "48", ""),
                linha(5, "Microalbuminúria", null, "30", "mg/L")));
        assertTrue(r.isEmpty(), r.toString());
    }

    @Test
    void gpecPeloNomeSigtapEMaisRecenteVenceOHospital() {
        Linha gpec = new Linha(0, 0, "2026-12-10", "DOSAGEM DE CREATININA", null, "1,3", "mg/dL",
                LaboratorioEscoresRisco.ORIGEM_GPEC);
        Linha hospitalAntigo = new Linha(50, 7, "15/11/2026", "Creatinina", "2160-0", "0,9", "mg/dL");
        Linha hospitalNovo = new Linha(51, 8, "2026/12/20", "Colesterol total", null, "190", "mg/dL");
        Linha gpecColesterolAntigo = new Linha(0, 0, "2026-01-05", "DOSAGEM DE COLESTEROL TOTAL", null, "250", "mg/dL",
                LaboratorioEscoresRisco.ORIGEM_GPEC);
        Map<String, Map<String, Object>> r = LaboratorioEscoresRisco.escolher(LaboratorioEscoresRisco.maisRecentePrimeiro(
                List.of(gpecColesterolAntigo, hospitalAntigo, gpec, hospitalNovo)));
        assertEquals(1.3, r.get("creatinina").get("valor"));
        assertEquals(LaboratorioEscoresRisco.ORIGEM_GPEC, r.get("creatinina").get("origem"));
        assertEquals(190.0, r.get("colesterolTotal").get("valor"));
        assertEquals(LaboratorioEscoresRisco.ORIGEM_HOSPITAL, r.get("colesterolTotal").get("origem"));
        assertEquals("20261115", LaboratorioEscoresRisco.chaveData("15/11/2026"));
    }

    @Test
    void valorImplausivelNaoEscondeOAnterior() {
        Map<String, Map<String, Object>> r = LaboratorioEscoresRisco.escolher(List.of(
                linha(9, "Creatinina", "2160-0", "110", "mg/dL"),
                linha(8, "Creatinina", "2160-0", "0,9", "mg/dL")));
        assertEquals(0.9, r.get("creatinina").get("valor"));
        assertFalse(r.containsKey("hdl"));
    }
}
