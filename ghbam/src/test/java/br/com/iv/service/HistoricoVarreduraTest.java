package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;

class HistoricoVarreduraTest {

    private final LocalDate hoje = LocalDate.of(2026, 12, 8);
    private final List<String> consultas = new ArrayList<>();

    /** Um atendimento por dia pedido, do mais recente para o mais antigo. */
    private final BiFunction<LocalDate, LocalDate, List<Object[]>> banco = (de, ate) -> {
        consultas.add(de + ".." + ate);
        List<Object[]> linhas = new ArrayList<>();
        for (LocalDate d = ate; !d.isBefore(de); d = d.minusDays(1)) {
            linhas.add(new Object[] { "GHBAM", "p", "a", "n", d.toString(), "original" });
        }
        return linhas;
    };

    private List<Object[]> obter(String chave, LocalDate inicio) {
        return HistoricoVarredura.obter(chave, inicio, hoje, hoje, banco);
    }

    @Test
    void segundaConsultaSoVaiAoBancoNosDiasRecentes() {
        LocalDate inicio = hoje.minusDays(69);
        List<Object[]> primeira = obter("a", inicio);
        primeira.get(69)[5] = "alterada";
        consultas.clear();

        List<Object[]> segunda = obter("a", inicio);

        assertEquals(List.of("2026-12-02..2026-12-08"), consultas);
        assertEquals(70, segunda.size());
        assertEquals(hoje.toString(), segunda.get(0)[4]);
        assertEquals(inicio.toString(), segunda.get(69)[4]);
        assertEquals("original", segunda.get(69)[5], "quem chama altera so a copia");
    }

    @Test
    void periodoMaiorBuscaApenasOQueFaltaEmBlocos() {
        obter("b", hoje.minusDays(9));
        consultas.clear();

        assertEquals(70, obter("b", hoje.minusDays(69)).size());
        assertEquals(List.of("2026-12-02..2026-12-08", "2026-09-30..2026-10-30", "2026-10-31..2026-11-28"), consultas);
    }
}
