package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import br.com.iv.dto.BalancoHibricoEntradaDto;
import br.com.iv.entity.BalancoHidricoEntrada;
import br.com.iv.repository.BalancoHidricoEntradaRepository;
import jakarta.ws.rs.WebApplicationException;

/** O volume da medicação checada entra uma única vez no balanço, na folha certa. */
class BalancoHidricoMedicacaoServiceTest {

    private static final LocalDateTime MADRUGADA = LocalDate.of(2026, 12, 10).atTime(3, 15);
    private BalancoHidricoMedicacaoService service;

    @BeforeEach
    void setUp() {
        service = new BalancoHidricoMedicacaoService();
        service.entradas = mock(BalancoHidricoEntradaService.class);
        service.repository = mock(BalancoHidricoEntradaRepository.class);
        service.regras = mock(BalancoHidricoRegraService.class);
        doCallRealMethod().when(service.regras).validar(any(), any(), any());
        when(service.repository.daHora(anyString(), anyString(), anyString())).thenReturn(List.of());
    }

    private BalancoHidricoMedicacaoService.Resultado lancar(Double volume, LocalDateTime quando) {
        return service.lancar("CICLO_DOSE:1:x", 539, volume, quando, "Dipirona 1 g EV", "TECNICO TESTE", null);
    }

    private static BalancoHidricoEntrada entrada(String tipo, double volume, String subtipo) {
        BalancoHidricoEntrada e = new BalancoHidricoEntrada();
        e.setUuid("u"); e.setTipo(tipo); e.setVolumeMl(volume); e.setSubtipo(subtipo); e.setHora("03:00");
        return e;
    }

    @Test
    void semVolumeNaoLanca() {
        assertNull(lancar(null, MADRUGADA));
        assertNull(lancar(0d, MADRUGADA));
        verify(service.entradas, never()).salvarBalancoHidricoEntrada(any(), any());
    }

    @Test
    void madrugadaEntraNaFolhaDoDiaAnterior() {
        assertEquals("LANCADO", lancar(100d, MADRUGADA).status());
        verify(service.entradas).salvarBalancoHidricoEntrada(argThat((BalancoHibricoEntradaDto d) ->
                "2026-12-09".equals(d.getData()) && "03:15".equals(d.getHora()) && d.getVolumeMl() == 100
                        && d.getUuid().length() == 36 && "NOITE".equals(d.getTurno())), any());
    }

    @Test
    void mesmaDoseNaoSomaDuasVezes() {
        when(service.repository.findByUuid(anyString())).thenReturn(entrada("MEDICAÇÃO", 100, "CHECAGEM"));
        assertEquals("JA_LANCADO", lancar(100d, MADRUGADA).status());
        verify(service.entradas, never()).salvarBalancoHidricoEntrada(any(), any());
    }

    @Test
    void folhaFechadaMantemChecagemERegistraNoLog() {
        when(service.regras.fechado(any(), any())).thenReturn(true);
        BalancoHidricoMedicacaoService.Resultado r = lancar(100d, MADRUGADA);
        assertEquals("FOLHA_FECHADA", r.status());
        verify(service.entradas, never()).salvarBalancoHidricoEntrada(any(), any());
        verify(service.regras).auditar(any(), eq("539"), eq(LocalDate.of(2026, 12, 9)), eq("VOLUME_MEDICACAO_NAO_LANCADO"), anyString());
        assertTrue(BalancoHidricoMedicacaoService.anotar("ok", r).contains("fora do balanço"));
    }

    @Test
    void avisaLancamentoManualMasNaoOutraChecagem() {
        when(service.repository.daHora("539", "2026/12/10", "03")).thenReturn(List.of(entrada("MEDICAÇÃO", 50, "CHECAGEM")));
        assertEquals("", lancar(100d, MADRUGADA).aviso());
        when(service.repository.daHora("539", "2026/12/10", "03")).thenReturn(List.of(entrada("EV", 100, null)));
        assertTrue(lancar(100d, MADRUGADA).aviso().contains("manual"));
    }

    @Test
    void recusaVolumeInvalidoEHorarioFuturo() {
        assertThrows(WebApplicationException.class, () -> lancar(-1d, MADRUGADA));
        assertThrows(WebApplicationException.class, () -> lancar(5001d, MADRUGADA));
        assertThrows(WebApplicationException.class, () -> lancar(100d, LocalDateTime.now().plusHours(2)));
    }

    @Test
    void desfazerRetiraOVolumeLancado() {
        when(service.repository.findByUuid(anyString())).thenReturn(entrada("MEDICAÇÃO", 100, "CHECAGEM"));
        service.estornar("APRAZAMENTO:1", null);
        verify(service.entradas).deletarBalancoHidricoEntrada(eq("u"), any());
    }
}
