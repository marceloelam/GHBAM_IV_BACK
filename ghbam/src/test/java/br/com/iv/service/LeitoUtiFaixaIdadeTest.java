package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class LeitoUtiFaixaIdadeTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 12, 21);

    @Test
    void faixaPeloNascimento() {
        assertEquals("NEONATAL", LeitoReservaService.faixaDoPaciente("2026/11/23", HOJE));
        assertEquals("PEDIATRICA", LeitoReservaService.faixaDoPaciente("2026/11/22", HOJE));
        assertEquals("PEDIATRICA", LeitoReservaService.faixaDoPaciente("22/12/2008", HOJE));
        assertEquals("ADULTO", LeitoReservaService.faixaDoPaciente("21/12/2008", HOJE));
        assertEquals("ADULTO", LeitoReservaService.faixaDoPaciente(null, HOJE));
    }

    @Test
    void leitoInfantilNaoServeAdulto() {
        assertFalse(LeitoReservaService.leitoServe("UTI NEONATAL", "ADULTO"));
        assertFalse(LeitoReservaService.leitoServe("UTI PEDIÁTRICA", "ADULTO"));
        assertFalse(LeitoReservaService.leitoServe("UCIN", "PEDIATRICA"));
        assertTrue(LeitoReservaService.leitoServe("UTI NEONATAL", "NEONATAL"));
        assertTrue(LeitoReservaService.leitoServe("CTI ADULTO", "ADULTO"));
    }
}
