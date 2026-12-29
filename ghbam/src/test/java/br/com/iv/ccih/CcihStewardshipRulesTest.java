package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.ccih.CcihStewardshipRules.Curso;

class CcihStewardshipRulesTest {

    private static String cod(String texto) {
        var a = CcihStewardshipRules.identificar(texto);
        return a == null ? null : a.codigo();
    }

    @Test
    void identificaPeloNome() {
        assertEquals("PIPERACILINA_TAZOBACTAM", cod("Piperacilina + Tazobactam 4,5g EV 6/6h"));
        assertEquals("AMPICILINA_SULBACTAM", cod("AMPICILINA + SULBACTAM 3 G"));
        assertEquals("AMPICILINA", cod("Ampicilina 1 g"));
        assertEquals("CEFTAZIDIMA_AVIBACTAM", cod("Ceftazidima-avibactam 2,5 g"));
        assertEquals("CEFTAZIDIMA", cod("ceftazidima 1g"));
        assertEquals("AMOXICILINA_CLAVULANATO", cod("Amoxicilina + clavulanato de potássio"));
        assertEquals("PENICILINA", cod("Benzilpenicilina benzatina 1.200.000 UI"));
        assertEquals("POLIMIXINA_E", cod("Polimixina E"));
        assertEquals("POLIMIXINA_B", cod("Sulfato de polimixina B 500.000 UI"));
        assertEquals("SULFAMETOXAZOL_TRIMETOPRIMA", cod("Sulfametoxazol + trimetoprima 800/160"));
        assertNull(cod("Dipirona 1 g EV"));
        assertNull(cod(""));
    }

    @Test
    void via() {
        assertTrue(CcihStewardshipRules.parenteral("EV"));
        assertTrue(CcihStewardshipRules.parenteral(""));
        assertFalse(CcihStewardshipRules.parenteral("VO"));
        assertFalse(CcihStewardshipRules.parenteral("Via oral"));
        assertFalse(CcihStewardshipRules.parenteral("SNE"));
    }

    @Test
    void alertasDoCurso() {
        LocalDateTime agora = LocalDateTime.of(2026, 12, 20, 10, 0);
        // 72 h de ceftriaxona EV sem parecer: time-out
        List<String> a = CcihStewardshipRules.alertas(new Curso("CEFTRIAXONA", agora.minusHours(72), true, null), agora, true);
        assertEquals(List.of("TIME_OUT"), a);
        // parecer depois das 24 h silencia o time-out
        a = CcihStewardshipRules.alertas(new Curso("CEFTRIAXONA", agora.minusHours(72), true, agora.minusHours(40)), agora, true);
        assertTrue(a.isEmpty());
        // ciprofloxacino EV no D4: candidato a via oral
        a = CcihStewardshipRules.alertas(new Curso("CIPROFLOXACINO", agora.minusHours(80), true, agora.minusHours(40)), agora, true);
        assertEquals(List.of("IV_VO"), a);
        // meropenem sem cultura
        a = CcihStewardshipRules.alertas(new Curso("MEROPENEM", agora.minusHours(30), true, null), agora, false);
        assertEquals(List.of("RESERVA_SEM_CULTURA"), a);
        // D9 sem parecer depois do D7
        a = CcihStewardshipRules.alertas(new Curso("CEFTRIAXONA", agora.minusDays(8), true, agora.minusDays(6)), agora, true);
        assertEquals(List.of("DURACAO"), a);
        // primeiras horas: nada
        assertTrue(CcihStewardshipRules.alertas(new Curso("VANCOMICINA", agora.minusHours(10), true, null), agora, false).isEmpty());
    }

    @Test
    void redundancias() {
        List<String> r = CcihStewardshipRules.redundancias(List.of("METRONIDAZOL", "PIPERACILINA_TAZOBACTAM"));
        assertEquals(1, r.size());
        assertTrue(r.get(0).startsWith("Dupla cobertura anaeróbia"));
        r = CcihStewardshipRules.redundancias(List.of("VANCOMICINA", "LINEZOLIDA", "CEFEPIMA"));
        assertEquals(List.of("Dupla cobertura para MRSA: Vancomicina + Linezolida"), r);
        assertTrue(CcihStewardshipRules.redundancias(List.of("CEFTRIAXONA", "AZITROMICINA")).isEmpty());
    }

    @Test
    void indicadores() {
        assertEquals(450.0, CcihStewardshipRules.dotPorMil(45, 100));
        assertNull(CcihStewardshipRules.dotPorMil(5, 0));
        assertEquals(75.0, CcihStewardshipRules.aceitacao(3, 1));
        assertNull(CcihStewardshipRules.aceitacao(0, 0));
        assertEquals(1, CcihStewardshipRules.diaTerapia(LocalDateTime.of(2026, 12, 1, 23, 0), LocalDateTime.of(2026, 12, 1, 23, 30)));
        assertEquals(3, CcihStewardshipRules.diaTerapia(LocalDateTime.of(2026, 12, 1, 23, 0), LocalDateTime.of(2026, 12, 3, 1, 0)));
    }
}
