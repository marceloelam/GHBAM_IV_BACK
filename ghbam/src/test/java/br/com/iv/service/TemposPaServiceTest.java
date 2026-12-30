package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.service.TemposPaService.Marcos;
import br.com.iv.service.TemposPaService.TempoPa;

class TemposPaServiceTest {

    private static LocalDateTime h(int dia, int hora, int minuto) {
        return LocalDateTime.of(2026, 12, dia, hora, minuto);
    }

    @Test
    void medicoEOPrimeiroAtoENaoAEvolucaoEscritaDiasDepois() {
        TempoPa t = TemposPaService.calcular(1, new Marcos(h(10, 8, 0), h(10, 8, 5), null,
                List.of(h(12, 9, 0)), List.of(h(10, 8, 30)), null, null, null, ""));

        assertEquals(30, t.portaMedico());
        assertEquals(25, t.triagemMedico());
        // So o pedido mostra o medico: "medico -> pedido" seria sempre 0 e nao entra na amostra.
        assertNull(t.medicoPedido());
    }

    @Test
    void semTriagemFeitaNaoMedeAsEtapasDaTriagem() {
        TempoPa t = TemposPaService.calcular(1, new Marcos(h(10, 8, 0), null, h(10, 8, 40),
                null, List.of(h(10, 8, 50)), null, null, h(10, 10, 0), "altamedica"));

        assertNull(t.portaTriagem());
        assertNull(t.triagemMedico());
        assertEquals(40, t.portaMedico());
        assertEquals(10, t.medicoPedido());
        assertEquals(120, t.entradaFinalizacao());
    }

    @Test
    void resultadoSoComparaComPedidoDeLaboratorio() {
        TempoPa t = TemposPaService.calcular(1, new Marcos(h(10, 8, 0), null, null, null,
                List.of(h(10, 8, 10), h(10, 9, 0)), List.of(h(10, 9, 0)),
                List.of(h(9, 7, 0), h(10, 11, 0)), null, ""));

        assertEquals(120, t.pedidoResultado());
    }

    @Test
    void aberturaAntesDaEntradaNaoVale() {
        TempoPa t = TemposPaService.calcular(1, new Marcos(h(10, 8, 0), null, h(10, 5, 0),
                null, null, null, null, null, ""));
        assertNull(t.portaMedico());
    }

    @Test
    void baixaDeQuemFoiEmboraNaoEAtoMedico() {
        for (String destino : List.of("desistencia", "Triagem cancelou")) {
            assertNull(TemposPaService.calcular(1, new Marcos(h(10, 8, 37), h(10, 8, 50), null,
                    List.of(h(11, 2, 9)), null, null, null, null, destino)).portaMedico());
            // Foi atendido e desistiu depois: o pedido prova o atendimento.
            assertEquals(23, TemposPaService.calcular(1, new Marcos(h(10, 8, 37), null, null,
                    List.of(h(11, 2, 9)), List.of(h(10, 9, 0)), null, null, null, destino)).portaMedico());
        }
    }

    @Test
    void medianaNaoEPuxadaPorUmBamEsquecidoAberto() {
        TemposPaService.Resumo r = TemposPaService.resumir(List.of(20L, 5000L, 10L, 30L));
        assertEquals(25, r.mediana());
        assertEquals(5000, r.p90());
        assertEquals(1265, r.media());
        assertNull(TemposPaService.resumir(List.of()).mediana());
    }

    @Test
    void dataHoraAceitaOsFormatosDaBaseEExigeHora() {
        assertEquals(h(10, 9, 5), TemposPaService.dataHora("10/12/2026", "09:05"));
        assertEquals(h(10, 9, 5), TemposPaService.dataHora("2026/12/10", "9:05:00"));
        assertEquals(h(10, 9, 5), TemposPaService.dataHora("2026-12-10 00:00:00", "09:05"));
        assertNull(TemposPaService.dataHora("2026-12-10", ""));
    }
}
