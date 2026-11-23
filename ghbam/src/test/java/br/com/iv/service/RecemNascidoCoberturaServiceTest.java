package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import br.com.iv.entity.Afaturar;
import br.com.iv.entity.NovoInternado;

// Regra do robo que marca RN internado como coberto pela AIH (23/11/2026). Mais rigorosa
// que a tela: sem data de um dos lados, o robo nao decide.
class RecemNascidoCoberturaServiceTest {

    private Afaturar linha(String data) {
        Afaturar a = new Afaturar();
        a.setBam(123);
        a.setData(data);
        return a;
    }

    private NovoInternado censo(LocalDate entrada, boolean alta, LocalDate saida) {
        NovoInternado n = new NovoInternado();
        n.setDiainternacao(entrada);
        n.setAlta(alta);
        n.setDatadaacao(saida);
        return n;
    }

    @Test
    void linhaDentroDaInternacaoECoberta() {
        var c = censo(LocalDate.of(2026, 7, 3), true, LocalDate.of(2026, 7, 5));
        assertNotNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-03"), c));
        assertNotNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("05/07/2026"), c));
        assertTrue(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-04"), c).contains("Robo do faturamento"));
    }

    @Test
    void retornoDepoisDaAltaNaoECoberto() {
        var c = censo(LocalDate.of(2026, 7, 3), true, LocalDate.of(2026, 7, 5));
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-12"), c)); // teste do pezinho
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-01"), c)); // antes da internacao
    }

    @Test
    void semCensoOuSemDataORoboNaoDecide() {
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-04"), null));
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha(""), censo(LocalDate.of(2026, 7, 3), false, null)));
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-04"), censo(null, false, null)));
        // alta marcada sem data da alta: nao da para saber o fim do periodo
        assertNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-04"), censo(LocalDate.of(2026, 7, 3), true, null)));
    }

    @Test
    void internacaoAbertaCobreDaEntradaEmDiante() {
        var c = censo(LocalDate.of(2026, 7, 3), false, null);
        assertNotNull(RecemNascidoCoberturaService.motivoSeCoberta(linha("2026-07-20"), c));
    }

    @Test
    void reconheceNomeDeRecemNascidoComoATela() {
        assertTrue(RecemNascidoCoberturaService.ehRecemNascido("RN 1 DE MARIA DA SILVA"));
        assertTrue(RecemNascidoCoberturaService.ehRecemNascido("R.N. DE MARIA"));
        assertTrue(RecemNascidoCoberturaService.ehRecemNascido("Recem-nascido de Maria"));
        assertFalse(RecemNascidoCoberturaService.ehRecemNascido("RNATA SOUZA"));
        assertFalse(RecemNascidoCoberturaService.ehRecemNascido("MARIA RN"));
        assertEquals("HMSFX", RecemNascidoCoberturaService.normalizarUnidade("hmsfx: Hospital"));
    }
}
