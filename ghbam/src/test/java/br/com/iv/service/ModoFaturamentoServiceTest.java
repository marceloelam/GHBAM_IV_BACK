package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class ModoFaturamentoServiceTest {

    @Test
    void unidadeSusIgnoraOCampoDaRecepcao() {
        assertEquals("SUS", ModoFaturamentoService.pagador("SUS", "TISS:123456"));
        assertEquals("SUS", ModoFaturamentoService.pagador("SUS", "PARTICULAR"));
        assertEquals("SUS", ModoFaturamentoService.pagador(null, "Unimed"));
        assertEquals("SUS", ModoFaturamentoService.pagador("", null));
    }

    @Test
    void unidadeMistaSegueARecepcao() {
        assertEquals("CONVENIO", ModoFaturamentoService.pagador("AMBOS", "TISS:123456"));
        assertEquals("PARTICULAR", ModoFaturamentoService.pagador("ambos", " particular "));
        assertEquals("SUS", ModoFaturamentoService.pagador("AMBOS", ""));
        // texto livre antigo nao e reinterpretado: continua SUS
        assertEquals("SUS", ModoFaturamentoService.pagador("AMBOS", "Unimed"));
    }

    @Test
    void unidadeSoConvenioNuncaVaiAoSus() {
        assertEquals("CONVENIO", ModoFaturamentoService.pagador("CONVENIO", ""));
        assertEquals("CONVENIO", ModoFaturamentoService.pagador("CONVENIO", "Unimed"));
        assertEquals("PARTICULAR", ModoFaturamentoService.pagador("CONVENIO", "PARTICULAR"));
    }

    @Test
    void modoDesconhecidoViraSus() {
        assertEquals("SUS", ModoFaturamentoService.pagador("XPTO", "TISS:123456"));
    }

    @Test
    void extraiRegistroAns() {
        assertEquals("123456", ModoFaturamentoService.registroAnsDoConvenio("TISS:123456"));
        assertNull(ModoFaturamentoService.registroAnsDoConvenio("PARTICULAR"));
        assertNull(ModoFaturamentoService.registroAnsDoConvenio("TISS:"));
    }

    @Test
    void cadastroDaUnidadeNormalizaOModo() {
        assertEquals("AMBOS", ConfiguracaoUnidadeService.normalizarModoFaturamento(" ambos ", "SUS"));
        assertEquals("CONVENIO", ConfiguracaoUnidadeService.normalizarModoFaturamento(null, "CONVENIO"));
        assertEquals("SUS", ConfiguracaoUnidadeService.normalizarModoFaturamento("lixo", null));
    }
}
