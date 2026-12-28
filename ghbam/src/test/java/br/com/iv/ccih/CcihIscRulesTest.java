package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class CcihIscRulesTest {

    @Test
    void classificaAsCirurgiasObrigatoriasDaAnvisa() {
        assertEquals("CESAREA", CcihIscRules.categoria("PARTO CESARIANO"));
        assertEquals("CESAREA", CcihIscRules.categoria("Parto cesariano c/ laqueadura tubária"));
        assertEquals("ARTROPLASTIA_QUADRIL", CcihIscRules.categoria("ARTROPLASTIA TOTAL PRIMARIA DO QUADRIL NAO CIMENTADA / HIBRIDA"));
        assertEquals("ARTROPLASTIA_JOELHO", CcihIscRules.categoria("ARTROPLASTIA TOTAL PRIMARIA DO JOELHO"));
        assertEquals("REVASCULARIZACAO_MIOCARDIO", CcihIscRules.categoria("REVASCULARIZAÇÃO MIOCÁRDICA C/ USO DE EXTRACORPÓREA"));
        assertEquals("PROTESE_MAMARIA", CcihIscRules.categoria("Inclusão de prótese mamária"));
        assertEquals("DERIVACAO_NEUROLOGICA", CcihIscRules.categoria("DERIVACAO VENTRICULAR PERITONEAL / ATRIAL"));
    }

    @Test
    void foraDaListaFicaComoOutra() {
        assertEquals("OUTRA", CcihIscRules.categoria("ARTROPLASTIA DE REVISAO OU RECONSTRUCAO DO QUADRIL"));
        assertEquals("OUTRA", CcihIscRules.categoria("DERIVACAO VENTRICULAR EXTERNA"));
        assertEquals("OUTRA", CcihIscRules.categoria("Retirada de prótese mamária"));
        assertEquals("OUTRA", CcihIscRules.categoria("COLECISTECTOMIA"));
        assertEquals("OUTRA", CcihIscRules.categoria(null));
    }

    @Test
    void prazoDe30Ou90Dias() {
        assertEquals(30, CcihIscRules.prazoDias("CESAREA", true));
        assertEquals(90, CcihIscRules.prazoDias("ARTROPLASTIA_JOELHO", false));
        assertEquals(30, CcihIscRules.prazoDias("OUTRA", false));
        assertEquals(90, CcihIscRules.prazoDias("OUTRA", true));
        assertEquals(List.of(30), CcihIscRules.marcos(30));
        assertEquals(List.of(30, 90), CcihIscRules.marcos(90));
    }

    @Test
    void marcoPendenteConsideraContatoFeitoAte3DiasAntes() {
        LocalDate cir = LocalDate.of(2026, 11, 1);
        assertNull(CcihIscRules.marcoPendente(cir, 30, List.of(), cir.plusDays(29)));
        assertEquals(30, CcihIscRules.marcoPendente(cir, 30, List.of(), cir.plusDays(30)));
        // contato precoce (7o dia) nao vale pelo do 30o
        assertEquals(30, CcihIscRules.marcoPendente(cir, 30, List.of(cir.plusDays(7)), cir.plusDays(31)));
        assertNull(CcihIscRules.marcoPendente(cir, 30, List.of(cir.plusDays(28)), cir.plusDays(40)));
        assertEquals(90, CcihIscRules.marcoPendente(cir, 90, List.of(cir.plusDays(30)), cir.plusDays(91)));
    }

    @Test
    void janelaDoDiagnostico() {
        LocalDate cir = LocalDate.now().minusDays(80);
        assertNotNull(CcihIscRules.validarDiagnostico("ISC_SUPERFICIAL", cir, 90, cir.plusDays(40)));
        assertNull(CcihIscRules.validarDiagnostico("ISC_PROFUNDA", cir, 90, cir.plusDays(40)));
        assertNotNull(CcihIscRules.validarDiagnostico("ISC_ORGAO", cir, 30, cir.plusDays(40)));
        assertNotNull(CcihIscRules.validarDiagnostico("ISC_ORGAO", cir, 90, cir.minusDays(1)));
    }

    @Test
    void taxaEmPercentual() {
        assertEquals(2.5, CcihIscRules.taxa(1, 40));
        assertNull(CcihIscRules.taxa(0, 0));
    }
}
