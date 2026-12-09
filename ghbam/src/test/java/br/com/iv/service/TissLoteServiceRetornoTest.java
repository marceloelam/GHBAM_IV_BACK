package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Importacao do demonstrativo de analise de conta (formato oficial ANS 4.03.00). */
class TissLoteServiceRetornoTest {

    private static String exemplo() throws Exception {
        try (InputStream in = TissLoteServiceRetornoTest.class
                .getResourceAsStream("/tiss/demonstrativo-analise-conta-exemplo.xml")) {
            return new String(in.readAllBytes(), TissXmlBuilder.CHARSET);
        }
    }

    @Test
    void leGlosaDoDemonstrativoOficial() throws Exception {
        List<TissLoteService.LinhaRetorno> l = TissLoteService.lerDemonstrativo(exemplo());
        assertEquals(1, l.size());
        TissLoteService.LinhaRetorno r = l.get(0);
        assertEquals("1172", r.numeroGuiaPrestador());
        assertEquals("OP-998877", r.numeroGuiaOperadora());
        assertEquals("10101012", r.codigoProcedimento());
        assertEquals(0, new BigDecimal("150.00").compareTo(r.informado()));
        assertEquals(0, new BigDecimal("100.00").compareTo(r.liberado()));
        assertEquals(0, new BigDecimal("50.00").compareTo(r.glosado()));
        assertEquals("1801", r.codigoGlosa());
    }

    @Test
    void guiaSemDetalheUsaOsTotaisDaGuia() throws Exception {
        String xml = exemplo().replaceAll("(?s)<ans:detalhesGuia>.*?</ans:detalhesGuia>", "");
        List<TissLoteService.LinhaRetorno> l = TissLoteService.lerDemonstrativo(xml);
        assertEquals(1, l.size());
        assertEquals(0, new BigDecimal("50.00").compareTo(l.get(0).glosado()));
        assertEquals(0, new BigDecimal("100.00").compareTo(l.get(0).liberado()));
    }

    @Test
    void rejeitaDoctypeParaBarrarXxe() {
        String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<ans:mensagemTISS xmlns:ans=\"http://www.ans.gov.br/padroes/tiss/schemas\">&e;</ans:mensagemTISS>";
        assertThrows(IllegalArgumentException.class, () -> TissLoteService.lerDemonstrativo(xml));
    }

    @Test
    void arquivoQueNaoEXmlEInvalido() {
        assertThrows(IllegalArgumentException.class, () -> TissLoteService.lerDemonstrativo("isto nao e xml"));
    }
}
