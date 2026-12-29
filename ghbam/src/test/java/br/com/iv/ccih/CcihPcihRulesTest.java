package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihPcihRulesTest {

    private static CcihPcihRules.Membro m(String categoria, String funcao, String papel) {
        return new CcihPcihRules.Membro(categoria, funcao, papel);
    }

    @Test
    void composicaoCompletaNaoTemPendencia() {
        List<CcihPcihRules.Membro> ativos = List.of(
                m("MEDICO", "CONSULTOR", "PRESIDENTE"), m("ENFERMAGEM", "CONSULTOR", "MEMBRO"),
                m("FARMACIA", "CONSULTOR", "MEMBRO"), m("MICROBIOLOGIA", "CONSULTOR", "MEMBRO"),
                m("ADMINISTRACAO", "CONSULTOR", "MEMBRO"), m("ENFERMAGEM", "EXECUTOR", "MEMBRO"),
                m("MEDICO", "EXECUTOR", "MEMBRO"));
        assertTrue(CcihPcihRules.pendenciasComposicao(ativos).isEmpty());
    }

    @Test
    void composicaoIncompletaApontaCadaFalta() {
        List<String> p = CcihPcihRules.pendenciasComposicao(List.of(m("MEDICO", "EXECUTOR", "MEMBRO")));
        assertEquals(5 + 1 + 1 + 1, p.size());
        assertTrue(p.stream().anyMatch(s -> s.contains("1 de no mínimo 2")));
        assertTrue(p.stream().anyMatch(s -> s.contains("enfermeiro")));
        assertEquals(1, CcihPcihRules.pendenciasComposicao(List.of()).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void resumoContaAtrasadasESemCanceladasNoPercentual() {
        LocalDate hoje = LocalDate.of(2026, 6, 15);
        Map<String, Object> r = CcihPcihRules.resumo(List.of(
                new CcihPcihRules.Acao("CONCLUIDA", hoje.minusDays(30)),
                new CcihPcihRules.Acao("PLANEJADA", hoje.minusDays(1)),
                new CcihPcihRules.Acao("EM_ANDAMENTO", hoje.plusDays(10)),
                new CcihPcihRules.Acao("CANCELADA", hoje.minusDays(5))), hoje);
        assertEquals(4, r.get("total"));
        assertEquals(1, r.get("atrasadas"));
        assertEquals(33.3, r.get("percentualConcluido"));
        assertEquals(1, ((Map<String, Integer>) r.get("porSituacao")).get("CANCELADA"));
        assertNull(CcihPcihRules.resumo(List.of(), hoje).get("percentualConcluido"));
    }

    @Test
    void mesesSemReuniaoIgnoraMesCorrenteEFuturo() {
        LocalDate hoje = LocalDate.of(2026, 4, 10);
        List<LocalDate> reunioes = List.of(LocalDate.of(2026, 1, 20), LocalDate.of(2026, 3, 18));
        assertEquals(List.of(2), CcihPcihRules.mesesSemReuniao(reunioes, 2026, hoje));
        assertEquals(12, CcihPcihRules.mesesSemReuniao(List.of(), 2025, hoje).size());
        assertTrue(CcihPcihRules.mesesSemReuniao(List.of(), 2027, hoje).isEmpty());
    }

    @Test
    void fluxoDaSituacaoDaAcao() {
        assertDoesNotThrow(() -> CcihPcihRules.validarSituacao("PLANEJADA", "EM_ANDAMENTO", null));
        assertThrows(IllegalArgumentException.class, () -> CcihPcihRules.validarSituacao("EM_ANDAMENTO", "CONCLUIDA", "ok"));
        assertDoesNotThrow(() -> CcihPcihRules.validarSituacao("EM_ANDAMENTO", "CONCLUIDA", "Treinamento feito com 42 profissionais"));
        assertThrows(IllegalArgumentException.class, () -> CcihPcihRules.validarSituacao("PLANEJADA", "CANCELADA", ""));
        assertThrows(IllegalStateException.class, () -> CcihPcihRules.validarSituacao("CONCLUIDA", "CANCELADA", "mudança de prioridade"));
        assertThrows(IllegalArgumentException.class, () -> CcihPcihRules.validarSituacao("EM_ANDAMENTO", "PLANEJADA", null));
        assertThrows(IllegalArgumentException.class, () -> CcihPcihRules.validarSituacao("PLANEJADA", "XYZ", null));
    }
}
