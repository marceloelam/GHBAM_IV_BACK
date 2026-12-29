package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihSurtoRulesTest {

    @Test
    @SuppressWarnings("unchecked")
    void curvaPorDiaIncluiDiasSemCaso() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        Map<String, Object> c = CcihSurtoRules.curva(List.of(d, d.plusDays(3), d.plusDays(3)));
        assertEquals("DIA", c.get("granularidade"));
        List<Map<String, Object>> p = (List<Map<String, Object>>) c.get("pontos");
        assertEquals(4, p.size());
        assertEquals(1, p.get(0).get("quantidade"));
        assertEquals(0, p.get(1).get("quantidade"));
        assertEquals(2, p.get(3).get("quantidade"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void curvaLongaAgrupaPorSemanaComecandoNaSegunda() {
        LocalDate quarta = LocalDate.of(2026, 11, 4);
        Map<String, Object> c = CcihSurtoRules.curva(List.of(quarta, quarta.plusDays(40)));
        assertEquals("SEMANA", c.get("granularidade"));
        List<Map<String, Object>> p = (List<Map<String, Object>>) c.get("pontos");
        assertEquals(LocalDate.of(2026, 11, 2), p.get(0).get("inicio"));
        assertEquals(1, p.get(0).get("quantidade"));
        assertEquals(1, p.get(p.size() - 1).get("quantidade"));
        assertEquals(2, p.stream().mapToInt(x -> (Integer) x.get("quantidade")).sum());
    }

    @Test
    void curvaVaziaNaoQuebra() {
        Map<String, Object> c = CcihSurtoRules.curva(List.of());
        assertEquals(0, ((List<?>) c.get("pontos")).size());
    }

    @Test
    void casoUnicoSoParaAgenteRaro() {
        assertTrue(CcihSurtoRules.casoUnico("CAURIS", null));
        assertTrue(CcihSurtoRules.casoUnico(null, "Candida auris"));
        assertFalse(CcihSurtoRules.casoUnico("ERC", "Klebsiella pneumoniae KPC"));
    }

    @Test
    void situacaoSegueOFluxoDaVigilancia() {
        String inv = CcihSurtoRules.EM_INVESTIGACAO;
        // Confirmar exige 2 confirmados (1 em agente raro) e justificativa.
        assertNotNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.CONFIRMADO, "dois casos KPC na UTI", 1, false));
        assertNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.CONFIRMADO, "dois casos KPC na UTI", 2, false));
        assertNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.CONFIRMADO, "caso de Candida auris", 1, true));
        assertNotNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.CONFIRMADO, null, 2, false));
        assertNotNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.CONFIRMADO, "curto", 2, false));
        // Nao se pula etapa nem se reabre.
        assertNotNull(CcihSurtoRules.validarSituacao(inv, CcihSurtoRules.ENCERRADO, "sem casos novos em 28 dias", 2, false));
        assertNotNull(CcihSurtoRules.validarSituacao(CcihSurtoRules.DESCARTADO, inv, "reabrindo a investigação", 2, false));
        assertNull(CcihSurtoRules.validarSituacao(CcihSurtoRules.CONFIRMADO, CcihSurtoRules.ENCERRADO, "sem casos novos em 28 dias", 2, false));
        assertTrue(CcihSurtoRules.ativo(CcihSurtoRules.CONFIRMADO));
        assertFalse(CcihSurtoRules.ativo(CcihSurtoRules.ENCERRADO));
    }
}
