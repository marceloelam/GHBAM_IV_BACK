package br.com.iv.almoxarifado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class AlmoxNfeTest {

    private static final String BASE = "3301271144477700016155001000000101112345678";
    private static final String CHAVE = BASE + digito(BASE);

    private static int digito(String b) {
        int s = 0;
        for (int i = 42, p = 2; i >= 0; i--, p = p == 9 ? 2 : p + 1) s += (b.charAt(i) - '0') * p;
        return s % 11 < 2 ? 0 : 11 - s % 11;
    }

    private static String xml(String prod, String imposto, String total) {
        return "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe" + CHAVE
                + "\"><ide><mod>55</mod><serie>1</serie><nNF>101</nNF><dhEmi>2027-01-01T23:30:00-03:00</dhEmi></ide><emit><CNPJ>11444777000161</CNPJ>"
                + "<xNome>COMÉRCIO</xNome></emit><det nItem=\"1\"><prod><cProd>P1</cProd><cEAN>SEM GTIN</cEAN><xProd>ALGODÃO</xProd><uCom>CX</uCom><qCom>2.0000</qCom>"
                + "<uTrib>UN</uTrib><qTrib>200.0000</qTrib><indTot>1</indTot>" + prod + "</prod><imposto>" + imposto + "</imposto></det><total><ICMSTot><vNF>" + total
                + "</vNF></ICMSTot></total></infNFe></NFe><protNFe><infProt><chNFe>" + CHAVE + "</chNFe><cStat>100</cStat></infProt></protNFe></nfeProc>";
    }

    private static AlmoxNfe.Nota ler(String xml) {
        return AlmoxNfe.ler(xml.getBytes(Charset.forName("ISO-8859-1")));
    }

    @Test
    void custoComFreteDescontoEImposto() {
        AlmoxNfe.Nota n = ler(xml("<vProd>100.00</vProd><vDesc>10.00</vDesc><vFrete>5.00</vFrete>", "<IPI><IPITrib><vIPI>3.00</vIPI></IPITrib></IPI>", "98.00"));
        assertEquals(new BigDecimal("98.00"), n.itens().get(0).valor());
        assertEquals("ALGODÃO", n.itens().get(0).descricao());
        assertEquals("COMÉRCIO", n.emitente());
        assertEquals(LocalDate.of(2027, 1, 1), n.emissao());
        assertNull(n.itens().get(0).ean());
        assertTrue(n.avisos().isEmpty());
    }

    @Test
    void icmsDesoneradoSoAbateQuandoANotaAbateu() {
        String icms = "<ICMS><ICMS40><vICMSDeson>18.00</vICMSDeson></ICMS40></ICMS>";
        assertEquals(new BigDecimal("82.00"), ler(xml("<vProd>100.00</vProd>", icms, "82.00")).itens().get(0).valor());
        assertEquals(new BigDecimal("100.00"), ler(xml("<vProd>100.00</vProd>", icms, "100.00")).itens().get(0).valor());
    }

    @Test
    void avisaTotalDiferenteELotesQueNaoFecham() {
        String lotes = "<rastro><nLote>A</nLote><qLote>1</qLote><dVal>2030-01-01</dVal></rastro><rastro><nLote>B</nLote><qLote>5</qLote><dVal>2030-01-01</dVal></rastro>";
        AlmoxNfe.Nota n = ler(xml("<vProd>100.00</vProd>" + lotes, "", "120.00"));
        assertEquals(2, n.avisos().size());
        assertEquals(1, n.itens().get(0).lotes().size());
        assertNull(n.itens().get(0).lotes().get(0).lote());
    }

    @Test
    void recusaArquivoPerigosoOuAlterado() {
        String bom = xml("<vProd>1.00</vProd>", "", "1.00");
        String comEntidade = bom.replace("?><nfeProc", "?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><nfeProc").replace("COMÉRCIO", "&e;");
        assertThrows(IllegalArgumentException.class, () -> ler(comEntidade));
        assertThrows(IllegalArgumentException.class, () -> ler(bom.replace("NFe3301", "NFe3302")));
        assertThrows(IllegalArgumentException.class, () -> ler(bom.replace("<mod>55", "<mod>65")));
        assertThrows(IllegalArgumentException.class, () -> ler("<html/>"));
        assertThrows(IllegalArgumentException.class, () -> AlmoxNfe.ler("%PDF-1.4".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AlmoxNfe.chaveValida(null));
    }
}
