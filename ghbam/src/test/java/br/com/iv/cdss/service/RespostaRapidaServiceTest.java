package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class RespostaRapidaServiceTest {
    private final LocalDateTime agora = LocalDateTime.of(2026, 11, 23, 14, 0);

    private Map<String, Object> news2(Integer total, String risco, Long horas) {
        Map<String, Object> n = new HashMap<>();
        n.put("idAfericao", 77);
        n.put("total", total);
        n.put("risco", risco);
        n.put("horasDesdeAfericao", horas);
        return n;
    }

    @Test
    void riscoMedioOuAltoRecenteAciona() {
        assertTrue(RespostaRapidaService.emAlerta(news2(5, "MEDIO", 1L)));
        assertTrue(RespostaRapidaService.emAlerta(news2(9, "ALTO", 0L)));
    }

    @Test
    void riscoBaixoInsuficienteOuAntigoNaoAciona() {
        assertFalse(RespostaRapidaService.emAlerta(news2(3, "BAIXO_MEDIO", 1L)));
        assertFalse(RespostaRapidaService.emAlerta(news2(null, "INSUFICIENTE", 1L)));
        assertFalse(RespostaRapidaService.emAlerta(news2(8, "ALTO", 24L)));
        assertFalse(RespostaRapidaService.emAlerta(news2(8, "ALTO", null)));
        assertFalse(RespostaRapidaService.emAlerta(null));
    }

    @Test
    void semCienciaFicaPendente() {
        assertEquals("PENDENTE", RespostaRapidaService.classificar(news2(7, "ALTO", 0L), null, agora));
    }

    @Test
    void cienciaDentroDoPrazoSomeEDepoisPedeReavaliacao() {
        Map<String, Object> alto = news2(7, "ALTO", 1L);
        assertNull(RespostaRapidaService.classificar(alto, agora.minusMinutes(29), agora));
        assertEquals("REAVALIAR", RespostaRapidaService.classificar(alto, agora.minusMinutes(30), agora));

        Map<String, Object> medio = news2(5, "MEDIO", 1L);
        assertNull(RespostaRapidaService.classificar(medio, agora.minusMinutes(59), agora));
        assertEquals("REAVALIAR", RespostaRapidaService.classificar(medio, agora.minusMinutes(60), agora));
    }

    @Test
    void foraDeAlertaNuncaClassifica() {
        assertNull(RespostaRapidaService.classificar(news2(2, "BAIXO_MEDIO", 0L), null, agora));
    }
}
