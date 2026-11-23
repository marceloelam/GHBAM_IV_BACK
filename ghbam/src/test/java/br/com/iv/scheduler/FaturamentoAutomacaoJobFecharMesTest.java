package br.com.iv.scheduler;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

// Bloco 4 (23/11/2026): quando o robo fecha o mes sozinho.
class FaturamentoAutomacaoJobFecharMesTest {

    @Test
    void desligadoComDiaZero() {
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar("202607", LocalDate.of(2026, 8, 20), 0));
    }

    @Test
    void fechaMesPassadoAPartirDoDiaMarcado() {
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar("202607", LocalDate.of(2026, 8, 4), 5));
        assertTrue(FaturamentoAutomacaoJob.chegouODiaDeFechar("202607", LocalDate.of(2026, 8, 5), 5));
        assertTrue(FaturamentoAutomacaoJob.chegouODiaDeFechar("202607", LocalDate.of(2026, 8, 30), 5));
    }

    @Test
    void nuncaFechaOMesCorrenteNemOFuturo() {
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar("202608", LocalDate.of(2026, 8, 28), 5));
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar("202609", LocalDate.of(2026, 8, 28), 5));
    }

    @Test
    void mesAtrasadoFechaMesmoAntesDoDia() {
        assertTrue(FaturamentoAutomacaoJob.chegouODiaDeFechar("202606", LocalDate.of(2026, 8, 1), 5));
        assertTrue(FaturamentoAutomacaoJob.chegouODiaDeFechar("202612", LocalDate.of(2027, 2, 1), 5));
    }

    @Test
    void competenciaInvalidaNaoFecha() {
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar("07/2026", LocalDate.of(2026, 8, 20), 5));
        assertFalse(FaturamentoAutomacaoJob.chegouODiaDeFechar(null, LocalDate.of(2026, 8, 20), 5));
    }
}
