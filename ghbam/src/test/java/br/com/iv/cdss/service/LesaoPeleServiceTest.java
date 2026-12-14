package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.entity.LesaoPeleAvaliacao;

class LesaoPeleServiceTest {

    private static LesaoPeleAvaliacao avaliacao(String lesao, String estagio, boolean resolvida) {
        LesaoPeleAvaliacao a = new LesaoPeleAvaliacao();
        a.setLesao(lesao);
        a.setEstagio(estagio);
        a.setResolvida(resolvida);
        return a;
    }

    @Test
    void valeAUltimaAvaliacaoEFeridaEncerradaSai() {
        List<LesaoPeleAvaliacao> abertas = LesaoPeleService.ultimasAbertas(List.of(
                avaliacao("a", "1", false), avaliacao("b", "2", false),
                avaliacao("a", "2", false), avaliacao("b", "2", true)));
        assertEquals(1, abertas.size());
        assertEquals("2", abertas.get(0).getEstagio());
    }

    @Test
    void estagioSoValeParaLesaoPorPressao() {
        assertEquals("NAO_CLASSIFICAVEL", LesaoPeleService.estagio("LPP", " nao_classificavel "));
        assertNull(LesaoPeleService.estagio("QUEIMADURA", "3"));
        assertThrows(IllegalArgumentException.class, () -> LesaoPeleService.estagio("LPP", ""));
    }

    @Test
    void medidaForaDaFaixaERecusada() {
        assertEquals(new BigDecimal("2.5"), LesaoPeleService.medida(new BigDecimal("2.45")));
        assertThrows(IllegalArgumentException.class, () -> LesaoPeleService.medida(new BigDecimal("-1")));
        assertThrows(IllegalArgumentException.class, () -> LesaoPeleService.medida(new BigDecimal("201")));
    }
}
