package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihDddRulesTest {

    private static BigDecimal q(String texto, String codigo) {
        return CcihDddRules.quantidadePorApresentacao(texto, codigo, "g");
    }

    @Test
    void gramasPorApresentacaoComoNaNotaTecnica() {
        // NT 01/2026, anexo 2: FR AMP 1G x 9 + FR AMP 2G x 14 = 37 g de cefepima
        BigDecimal total = q("FR AMP 1G", "CEFEPIMA_P").multiply(BigDecimal.valueOf(9))
                .add(q("FR AMP 2G", "CEFEPIMA_P").multiply(BigDecimal.valueOf(14)));
        assertEquals(0, total.compareTo(new BigDecimal("37")));
        // levofloxacino parenteral 250 mg x 8 = 2 g
        assertEquals(0, q("FR AMP 250 MG", "LEVOFLOXACINO_P").multiply(BigDecimal.valueOf(8)).compareTo(new BigDecimal("2")));
        assertEquals(0, q("4 g + 0,5 g", "PIPERACILINA_TAZOBACTAM_P").compareTo(new BigDecimal("4")));
        assertEquals(0, q("1,5 g", "MEROPENEM_P").compareTo(new BigDecimal("1.5")));
    }

    @Test
    void unidadesInternacionaisDasPolimixinas() {
        // polimixina B 500.000 UI = 50 mg = 0,05 g
        assertEquals(0, q("500.000 UI", "POLIMIXINA_B_P").compareTo(new BigDecimal("0.05")));
        // colistina em milhoes de unidades (DDD 9 MU)
        assertEquals(0, CcihDddRules.quantidadePorApresentacao("1.000.000 UI", "POLIMIXINA_E_P", "MU").compareTo(BigDecimal.ONE));
        assertNull(q("1.000.000 UI", "VANCOMICINA_P"));
    }

    @Test
    void concentracaoPorMlNaoAdivinha() {
        assertNull(q("250 mg/5 mL", "CIPROFLOXACINO_O"));
        assertNull(q("solucao injetavel", "MEROPENEM_P"));
    }

    @Test
    void reconheceAntimicrobianoEVia() {
        assertEquals("O", CcihDddRules.via("Comprimido revestido", null));
        assertEquals("P", CcihDddRules.via("Po liofilizado para solucao injetavel", "Intravenosa"));
        assertEquals("LEVOFLOXACINO_O", CcihDddRules.codigo("Levofloxacino hemi-hidratado", "O"));
        assertEquals("PIPERACILINA_TAZOBACTAM_P", CcihDddRules.codigo("Piperacilina + Tazobactam", "P"));
        assertEquals("POLIMIXINA_E_P", CcihDddRules.codigo("Colistimetato de sodio", "P"));
        assertEquals("POLIMIXINA_B_P", CcihDddRules.codigo("Sulfato de Polimixina B", "P"));
        assertNull(CcihDddRules.codigo("Ceftazidima + avibactam", "P"));
        assertNull(CcihDddRules.codigo("Dipirona", "P"));
    }

    @Test
    void dddPorMilPacientesDia() {
        // 37 g de cefepima (DDD 4 g) em 300 pacientes-dia = 9,25 DDD -> 30,83 por 1.000
        assertEquals(new BigDecimal("30.83"), CcihDddRules.dddPorMilPacientesDia(new BigDecimal("37"), new BigDecimal("4"), 300));
        assertNull(CcihDddRules.dddPorMilPacientesDia(new BigDecimal("37"), new BigDecimal("4"), 0));
    }

    @Test
    void sugereTipoDeUti() {
        assertEquals("UTI_NEONATAL", CcihDddRules.sugerirTipo("UTI Neonatal"));
        assertEquals("UTI_PEDIATRICA", CcihDddRules.sugerirTipo("UTI PEDIATRICA"));
        assertEquals("UTI_ADULTO_GERAL", CcihDddRules.sugerirTipo("CTI ADULTO"));
        assertNull(CcihDddRules.sugerirTipo("CLINICA MEDICA"));
    }

    @Test
    void consistenciaDaNotaTecnica() {
        // NT 02/2026: 9 E. faecalis para 7 IPCSL = erro; 8 ITU com 6 microrganismos = erro
        assertTrue(CcihDddRules.consistencia("IPCSL", 7, 100, Map.of("Enterococcus faecalis", 9L), true)
                .stream().anyMatch(e -> e.contains("Enterococcus faecalis")));
        assertTrue(CcihDddRules.consistencia("ITU-AC", 8, 100, Map.of("Enterobacter", 4L, "E. coli", 2L), true)
                .stream().anyMatch(e -> e.contains("microrganismo(s)")));
        assertTrue(CcihDddRules.consistencia("PAV", 3, 2, null, false).get(0).contains("dispositivo-dia"));
        assertTrue(CcihDddRules.consistencia("IPCSL", 2, 50, Map.of("E. coli", 1L, "S. aureus", 1L), true).isEmpty());
    }
}
