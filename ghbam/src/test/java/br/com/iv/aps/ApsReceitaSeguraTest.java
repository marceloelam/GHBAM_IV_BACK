package br.com.iv.aps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** Traducao da receita do SOAP para o motor de alertas do hospital. */
class ApsReceitaSeguraTest {

    @Test
    void comprimidosViramMassa() {
        assertEquals("1500 mg", ApsReceitaSegura.doseEmMassa("Paracetamol 750 mg (Comprimido · Comprimido)", "2 comprimidos"));
        assertEquals("250 mg", ApsReceitaSegura.doseEmMassa("Metformina 500 mg", "meio comprimido"));
        assertEquals("500 mg", ApsReceitaSegura.doseEmMassa("Amoxicilina 500 mg (Cápsula · Cápsula)", "1 cápsula"));
        assertEquals("50 mcg", ApsReceitaSegura.doseEmMassa("Levotiroxina 50 mcg", "1"));
    }

    @Test
    void naoChutaQuandoNaoDaParaCalcular() {
        assertEquals("5 ml", ApsReceitaSegura.doseEmMassa("Amoxicilina 50 mg/ml (Pó · Frasco 150 ml)", "5 ml"));
        assertEquals("1 comprimido", ApsReceitaSegura.doseEmMassa("Amoxicilina + clavulanato 500 mg + 125 mg", "1 comprimido"));
        assertEquals("40 gotas", ApsReceitaSegura.doseEmMassa("Dipirona 500 mg", "40 gotas"));
        assertEquals("250 mg", ApsReceitaSegura.doseEmMassa("Amoxicilina 500 mg", "250 mg"));
        assertNull(ApsReceitaSegura.doseEmMassa("Amoxicilina 500 mg", null));
    }

    @Test
    void posologia() {
        assertEquals("8/8h", ApsReceitaSegura.frequencia(Map.of("doseFrequenciaTipo", 3, "doseFrequencia", "8")));
        assertEquals("3x ao dia", ApsReceitaSegura.frequencia(Map.of("doseFrequenciaTipo", 2, "doseFrequencia", "3",
                "doseFrequenciaQuantidade", 1, "doseFrequenciaUnidadeMedida", 1)));
        // 1 vez por semana (metotrexato, alendronato) nao pode virar dose diaria.
        assertEquals("", ApsReceitaSegura.frequencia(Map.of("doseFrequenciaTipo", 2, "doseFrequencia", "1",
                "doseFrequenciaQuantidade", 1, "doseFrequenciaUnidadeMedida", 2)));
        assertEquals("1x ao dia", ApsReceitaSegura.frequencia(Map.of("doseUnica", true)));
    }

    @Test
    void consultaEsquecidaNaoDuraDias() {
        var inicio = java.time.LocalDateTime.of(2026, 12, 30, 9, 0);
        var agora = java.time.LocalDateTime.of(2027, 1, 2, 8, 0);
        assertEquals(inicio.plusMinutes(35), ApsAtendimentoService.fimDaConsulta(inicio, inicio.plusMinutes(35), agora));
        assertEquals(inicio.plusMinutes(20), ApsAtendimentoService.fimDaConsulta(inicio, agora.minusHours(1), agora));
        assertEquals(inicio.plusMinutes(50), ApsAtendimentoService.fimDaConsulta(inicio, null, inicio.plusMinutes(50)));
    }

    @Test
    void gestacao() {
        assertEquals("CRITICAL", ApsReceitaSegura.riscoNaGestacao("Losartana potássica 50 mg (Comprimido)").severidade());
        assertEquals("CRITICAL", ApsReceitaSegura.riscoNaGestacao("Ácido Valpróico 250 mg").severidade());
        assertEquals("MAJOR", ApsReceitaSegura.riscoNaGestacao("Ibuprofeno 600 mg").severidade());
        assertNotNull(ApsReceitaSegura.riscoNaGestacao("Enalapril 10 mg"));
        assertNull(ApsReceitaSegura.riscoNaGestacao("Metildopa 250 mg"));
        assertNull(ApsReceitaSegura.riscoNaGestacao("Ácido fólico 5 mg"));
    }
}
