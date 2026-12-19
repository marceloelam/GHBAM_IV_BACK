package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class TesteRapidoRegraTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 12, 19);

    @Test
    void aceitaRegistroCompletoERecusaOsIncompletos() {
        assertNull(TesteRapidoRegra.validar("DENGUE_NS1", "REAGENTE", "2026-12-19", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("HIV", "REAGENTE", "2026-12-19", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("DENGUE_NS1", "", "2026-12-19", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("DENGUE_NS1", "REAGENTE", "", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("DENGUE_NS1", "REAGENTE", "2026-12-20", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("DENGUE_NS1", "REAGENTE", "2026-10-01", "", HOJE));
        assertNotNull(TesteRapidoRegra.validar("DENGUE_NS1", "REAGENTE", "2026-12-19", "x".repeat(41), HOJE));
    }

    /** O nome gravado precisa ser reconhecido pela regra da doenca, senao o positivo nao chega a vigilancia. */
    @Test
    void reagenteDeCadaTesteSugereConfirmarADoenca() {
        String[][] casos = { { "DENGUE_NS1", "Dengue", "dengue" }, { "DENGUE_IGM", "Dengue", "dengue" },
                { "COVID_ANTIGENO", "COVID-19", "covid, sars-cov-2, coronavirus" },
                { "INFLUENZA_ANTIGENO", "Síndrome gripal / influenza", "sindrome gripal, influenza, gripe" } };
        assertEquals(TesteRapidoRegra.TESTES.size(), casos.length);
        for (String[] c : casos) {
            var evidencia = EvidenciaCasoEpidemiologico.doExame(TesteRapidoRegra.TESTES.get(c[0]) + " (teste rápido)", "Reagente", c[1], c[2]);
            assertEquals("CONFIRMADO", EvidenciaCasoEpidemiologico.sugerir(List.of(evidencia)).classificacao(), c[0]);
            // Sem nenhum sintoma escrito, o reagente precisa entrar na lista; o mesmo texto digitado sem registro, nao.
            String texto = " " + DefinicaoCasoEpidemiologico.normalizar(
                    DefinicaoCasoEpidemiologico.TESTE_RAPIDO_REGISTRADO + TesteRapidoRegra.TESTES.get(c[0]) + " reagente").get(0) + " ";
            assertTrue(DefinicaoCasoEpidemiologico.atende(texto, c[1], c[2]), c[0]);
            assertFalse(DefinicaoCasoEpidemiologico.atende(texto, "Sarampo", "sarampo, febre"), c[0]);
        }
    }
}
