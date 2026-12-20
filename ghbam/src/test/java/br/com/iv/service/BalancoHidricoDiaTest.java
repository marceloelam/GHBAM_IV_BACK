package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class BalancoHidricoDiaTest {

    private static final LocalDate D20 = LocalDate.of(2026, 12, 20);
    private static final LocalDate D21 = LocalDate.of(2026, 12, 21);

    @Test
    void madrugadaDaFolhaGravaNoDiaSeguinteDoCalendario() {
        assertEquals("2026/12/20", BalancoHidricoDia.dataRegistro(D20, "08:00", D21));
        assertEquals("2026/12/20", BalancoHidricoDia.dataRegistro(D20, "23:00", D21));
        assertEquals("2026/12/21", BalancoHidricoDia.dataRegistro(D20, "00:00", D21));
        assertEquals("2026/12/21", BalancoHidricoDia.dataRegistro(D20, "07:59", D21));
    }

    @Test
    void competenciaDesfazAGravacao() {
        for (String hora : new String[] { "08:00", "13:30", "23:59", "00:00", "02:15", "07:59" }) {
            assertEquals(D20, BalancoHidricoDia.competencia(BalancoHidricoDia.dataRegistro(D20, hora, D21), hora), hora);
        }
    }

    @Test
    void telaAntigaAbertaDeMadrugadaNaoGravaNoFuturo() {
        assertEquals("2026/12/21", BalancoHidricoDia.dataRegistro(D21, "02:00", D21));
        assertEquals(D20, BalancoHidricoDia.competencia("2026/12/21", "02:00"));
    }

    @Test
    void dadosLegadosIncompletos() {
        assertEquals(D20, BalancoHidricoDia.competencia("2026-12-20", null));
        assertNull(BalancoHidricoDia.competencia("", "10:00"));
        assertNull(BalancoHidricoDia.parse("20/12/2026x"));
    }
}
