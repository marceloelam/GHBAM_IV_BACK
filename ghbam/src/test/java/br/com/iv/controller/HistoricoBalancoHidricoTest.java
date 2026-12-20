package br.com.iv.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

/** Histórico do paciente mostra um resumo do balanço por folha, sem misturar atendimentos. */
class HistoricoBalancoHidricoTest {

    private final HistoricoPacienteController controller = new HistoricoPacienteController();

    @BeforeEach
    void setUp() {
        controller.entityManager = mock(EntityManager.class);
    }

    @SuppressWarnings("unchecked")
    private void consulta(String entidade, List<Object[]> linhas) {
        TypedQuery<Object[]> query = mock(TypedQuery.class);
        when(controller.entityManager.createQuery(contains(entidade), eq(Object[].class))).thenReturn(query);
        when(query.setParameter(eq("bams"), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(linhas);
    }

    @Test
    void umEventoPorFolhaComAcumuladoPorBam() {
        consulta("BalancoHidricoEntrada", List.of(
                new Object[]{"10", "2026/12/18", "09:00", "EV", 1500d},
                new Object[]{"10", "2026/12/19", "03:00", "ORAL", 200d}, // madrugada: folha do dia 18
                new Object[]{"10", "2026/12/19", "10:00", "EV", 500d},
                new Object[]{"20", "2026/12/19", "10:00", "EV", 100.5d}));
        consulta("BalancoHidricoSaida", List.of(
                new Object[]{"10", "2026/12/18", "12:00", "URINA", 400d},
                new Object[]{"10", "2026/12/19", "12:00", "VÔMITO", 900d}));
        consulta("BalancoHidricoPlantao", List.<Object[]>of(new Object[]{"10", LocalDate.of(2026, 12, 18), "ENF TESTE"}));

        var eventos = controller.listarBalancoHidrico(List.of(10, 20));

        assertEquals(3, eventos.size());
        var dia18 = eventos.get(0);
        assertEquals("2026-12-18", dia18.get("data"));
        assertEquals(10, dia18.get("bam"));
        assertEquals("Folha fechada", dia18.get("status"));
        assertEquals("ENF TESTE", dia18.get("profissional"));
        String texto = (String) dia18.get("conteudo");
        assertTrue(texto.contains("Saldo do dia:</strong> +1.300 mL"), texto);
        assertTrue(texto.contains("Entradas: 1.700 mL") && texto.contains("Diurese: 400 mL"), texto);

        String dia19 = (String) eventos.get(1).get("conteudo");
        assertTrue(dia19.contains("Saldo do dia:</strong> -400 mL") && dia19.contains("Acumulado:</strong> +900 mL"), dia19);
        assertTrue(dia19.contains("Diurese: 0 mL"), dia19);
        assertEquals("Folha aberta, valores parciais", eventos.get(1).get("status"));
        assertNull(eventos.get(1).get("profissional"));

        assertEquals(20, eventos.get(2).get("bam"));
        assertTrue(((String) eventos.get(2).get("conteudo")).contains("Acumulado:</strong> +100,5 mL"));
    }

    @Test
    void falhaNoBalancoNaoDerrubaOHistorico() {
        when(controller.entityManager.createQuery(any(String.class), eq(Object[].class))).thenThrow(new IllegalStateException("x"));
        assertTrue(controller.listarBalancoHidrico(List.of(10)).isEmpty());
        assertTrue(controller.listarBalancoHidrico(List.of()).isEmpty());
    }
}
