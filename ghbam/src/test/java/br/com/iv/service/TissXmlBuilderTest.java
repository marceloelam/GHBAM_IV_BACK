package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissContaItem;
import br.com.iv.entity.TissOperadora;

class TissXmlBuilderTest {

    private static TissOperadora operadora() {
        TissOperadora op = new TissOperadora();
        op.setRegistroans("123456");
        op.setNome("Operadora Teste");
        op.setCodigoPrestador("98765");
        op.setNomePrestador("Hospital Teste");
        return op;
    }

    private static TissConta conta() {
        TissConta c = new TissConta();
        c.setIdtissconta(42);
        c.setStatus("VALIDADA");
        c.setNumerocarteira("0001234567890");
        c.setCnesprestador("1234567");
        c.setRegistroans("123456");
        c.setTipo("URGENCIA");
        return c;
    }

    private static TissContaItem procedimento() {
        TissContaItem i = new TissContaItem();
        i.setTipoItem("PROCEDIMENTO");
        i.setCodigo("10101039");
        i.setDescricao("Consulta em pronto socorro");
        i.setQuantidade(BigDecimal.ONE);
        i.setValorUnitario(new BigDecimal("120.50"));
        i.setValorTotal(new BigDecimal("120.50"));
        i.setDataExecucao("05/07/2026");
        i.setExecutante("Medico Teste");
        i.setConselho("CRM 4321");
        i.setUfConselho("pa");
        i.setCbo("225125");
        return i;
    }

    private static TissContaItem material() {
        TissContaItem i = new TissContaItem();
        i.setTipoItem("MATERIAL");
        i.setCodigo("70000001");
        i.setDescricao("Seringa & agulha <descartavel>");
        i.setQuantidade(new BigDecimal("2"));
        i.setValorUnitario(new BigDecimal("1.25"));
        i.setDataExecucao("2026-07-05");
        return i;
    }

    @Test
    void contaCompletaNaoTemPendencia() {
        assertTrue(TissXmlBuilder.pendencias(conta(), List.of(procedimento(), material()), operadora()).isEmpty());
    }

    @Test
    void pendenciasApontamOQueFalta() {
        TissConta c = conta();
        c.setStatus("ABERTA");
        c.setNumerocarteira(" ");
        TissContaItem semProfissional = procedimento();
        semProfissional.setConselho(null);
        List<String> p = TissXmlBuilder.pendencias(c, List.of(semProfissional), operadora());
        assertTrue(p.contains("conta nao validada"));
        assertTrue(p.contains("carteira do beneficiario"));
        assertTrue(p.stream().anyMatch(s -> s.startsWith("profissional")));
    }

    @Test
    void montaLoteComHashEValores() {
        TissXmlBuilder.Resultado r = TissXmlBuilder.montar(operadora(), "7",
                List.of(new TissXmlBuilder.Guia(conta(), List.of(procedimento(), material()))),
                LocalDateTime.of(2026, 7, 31, 10, 0, 0));
        String xml = r.xml();
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>"));
        assertTrue(xml.contains("<ans:tipoTransacao>ENVIO_LOTE_GUIAS</ans:tipoTransacao>"));
        assertTrue(xml.contains("<ans:numeroLote>7</ans:numeroLote>"));
        assertTrue(xml.contains("<ans:numeroGuiaPrestador>42</ans:numeroGuiaPrestador>"));
        assertTrue(xml.contains("<ans:conselhoProfissional>06</ans:conselhoProfissional>"));
        assertTrue(xml.contains("<ans:UF>15</ans:UF>"));
        assertTrue(xml.contains("<ans:dataExecucao>2026-07-05</ans:dataExecucao>"));
        assertTrue(xml.contains("<ans:codigoDespesa>03</ans:codigoDespesa>"));
        assertTrue(xml.contains("<ans:valorMateriais>2.50</ans:valorMateriais>"));
        assertTrue(xml.contains("<ans:valorTotalGeral>123.00</ans:valorTotalGeral>"));
        // Texto do usuario sai escapado, sem quebrar o XML.
        assertTrue(xml.contains("Seringa &amp; agulha &lt;descartavel"));
        assertFalse(xml.contains("<descartavel"));
        assertEquals(new BigDecimal("123.00"), r.valorTotal().setScale(2));
        assertEquals(32, r.hash().length());
        assertTrue(xml.contains("<ans:hash>" + r.hash() + "</ans:hash>"));
    }

    @Test
    void hashMudaQuandoOConteudoMuda() {
        LocalDateTime t = LocalDateTime.of(2026, 7, 31, 10, 0, 0);
        String a = TissXmlBuilder.montar(operadora(), "1",
                List.of(new TissXmlBuilder.Guia(conta(), List.of(procedimento()))), t).hash();
        TissContaItem caro = procedimento();
        caro.setValorTotal(new BigDecimal("999.00"));
        String b = TissXmlBuilder.montar(operadora(), "1",
                List.of(new TissXmlBuilder.Guia(conta(), List.of(caro))), t).hash();
        assertFalse(a.equals(b));
    }

    private static TissConta guiaConsulta() {
        TissConta c = conta();
        c.setTipoGuia(TissConta.GUIA_CONSULTA);
        c.setIndicacaoAcidente("9");
        c.setTipoConsulta("1");
        c.setRegimeAtendimento("01");
        return c;
    }

    private static TissContaItem consulta() {
        TissContaItem i = procedimento();
        i.setCodigo("10101012");
        i.setTabela("22");
        return i;
    }

    @Test
    void guiaConsultaCompletaNaoTemPendencia() {
        assertTrue(TissXmlBuilder.pendencias(guiaConsulta(), List.of(consulta()), operadora()).isEmpty());
    }

    @Test
    void guiaConsultaApontaCamposObrigatoriosDo403() {
        TissConta c = guiaConsulta();
        c.setTipoConsulta(null);
        c.setRegimeAtendimento("99");
        TissContaItem semValor = consulta();
        semValor.setValorTotal(BigDecimal.ZERO);
        List<String> p = TissXmlBuilder.pendencias(c, List.of(semValor), operadora());
        assertTrue(p.contains("19 - tipo da consulta"));
        assertTrue(p.contains("28 - regime de atendimento"));
        assertTrue(p.contains("22 - valor do procedimento"));
        assertTrue(TissXmlBuilder.pendencias(guiaConsulta(), List.of(consulta(), consulta()), operadora())
                .contains("a guia de consulta tem exatamente um procedimento"));
    }

    @Test
    void montaLoteDeGuiaConsulta() {
        TissConta c = guiaConsulta();
        c.setCoberturaEspecial("01");
        c.setNumeroautorizacao("OP-77");
        TissXmlBuilder.Resultado r = TissXmlBuilder.montar(operadora(), "3",
                List.of(new TissXmlBuilder.Guia(c, List.of(consulta()))), LocalDateTime.of(2026, 12, 5, 9, 0, 0));
        String xml = r.xml();
        assertTrue(xml.contains("<ans:guiaConsulta><ans:cabecalhoConsulta><ans:registroANS>123456</ans:registroANS>"
                + "<ans:numeroGuiaPrestador>42</ans:numeroGuiaPrestador></ans:cabecalhoConsulta>"
                + "<ans:numeroGuiaOperadora>OP-77</ans:numeroGuiaOperadora>"));
        assertFalse(xml.contains("guiaSP-SADT"));
        // 4.03: sem nomeContratado; cobertura e regime ficam dentro de dadosAtendimento.
        assertFalse(xml.contains("nomeContratado"));
        assertTrue(xml.contains("<ans:codigoPrestadorNaOperadora>98765</ans:codigoPrestadorNaOperadora><ans:CNES>1234567</ans:CNES>"));
        assertTrue(xml.contains("<ans:indicacaoAcidente>9</ans:indicacaoAcidente><ans:dadosAtendimento>"
                + "<ans:coberturaEspecial>01</ans:coberturaEspecial><ans:regimeAtendimento>01</ans:regimeAtendimento>"));
        assertTrue(xml.contains("<ans:dataAtendimento>2026-07-05</ans:dataAtendimento><ans:tipoConsulta>1</ans:tipoConsulta>"));
        assertTrue(xml.contains("<ans:codigoProcedimento>10101012</ans:codigoProcedimento><ans:valorProcedimento>120.50</ans:valorProcedimento>"));
        assertEquals(new BigDecimal("120.50"), r.valorTotal());
        assertTrue(xml.contains("<ans:hash>" + r.hash() + "</ans:hash>"));
    }

    @Test
    void identificaPorCnpjENumeracaoPropria() {
        TissOperadora op = operadora();
        op.setIdentificacaoPrestador("CNPJ");
        op.setCnpjPrestador("12.345.678/0001-90");
        TissConta c = guiaConsulta();
        c.setNumeroGuiaPrestador("5001");
        String xml = TissXmlBuilder.montar(op, "1", List.of(new TissXmlBuilder.Guia(c, List.of(consulta()))),
                LocalDateTime.of(2026, 12, 5, 9, 0, 0)).xml();
        assertTrue(xml.contains("<ans:identificacaoPrestador><ans:CNPJ>12345678000190</ans:CNPJ>"));
        assertTrue(xml.contains("<ans:contratadoExecutante><ans:cnpjContratado>12345678000190</ans:cnpjContratado>"));
        assertTrue(xml.contains("<ans:numeroGuiaPrestador>5001</ans:numeroGuiaPrestador>"));
        assertFalse(xml.contains("codigoPrestadorNaOperadora"));

        op.setCnpjPrestador("123");
        assertTrue(TissXmlBuilder.pendencias(c, List.of(consulta()), op).contains("9 - CNPJ do contratado (14 digitos)"));
    }

    @Test
    void avisaCarteiraVencidaECarencia() {
        TissOperadora op = operadora();
        op.setCarenciaDias(30);
        br.com.iv.entity.PacienteConvenio cart = new br.com.iv.entity.PacienteConvenio();
        cart.setValidade("01/12/2026");
        cart.setDataAdesao("2026-11-20");
        List<String> a = TissConvenioService.avisosCarteira(cart, op, LocalDate.of(2026, 12, 5));
        assertEquals(2, a.size());
        assertTrue(a.get(0).startsWith("Carteira vencida"));
        assertTrue(a.get(1).contains("carência de 30 dias (termina em 20-12-2026)"));
        assertTrue(TissConvenioService.avisosCarteira(cart, op, LocalDate.of(2026, 11, 30)).size() == 1);
    }

    @Test
    void regrasAuxiliares() {
        assertEquals("CRM", TissXmlBuilder.sigla("CRM-12345"));
        assertEquals("12345", TissXmlBuilder.numeroConselho("CRM-12345"));
        assertEquals(LocalDate.of(2026, 7, 5), TissXmlBuilder.data("05/07/2026"));
        assertEquals(LocalDate.of(2026, 7, 5), TissXmlBuilder.data("2026/07/05"));
        assertNull(TissXmlBuilder.data("ontem"));
        assertEquals("02", TissXmlBuilder.despesa(tipo("MEDICAMENTO")));
        assertNull(TissXmlBuilder.despesa(tipo("PROCEDIMENTO")));
    }

    @Test
    void leDemonstrativoComGlosa() {
        String xml = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <ans:mensagemTISS xmlns:ans="http://www.ans.gov.br/padroes/tiss/schemas">
                 <ans:operadoraParaPrestador><ans:demonstrativosRetorno><ans:demonstrativoAnaliseConta>
                  <ans:dadosConta><ans:dadosProtocolo>
                   <ans:relacaoGuias>
                    <ans:numeroGuiaPrestador>42</ans:numeroGuiaPrestador>
                    <ans:numeroGuiaOperadora>OP-9</ans:numeroGuiaOperadora>
                    <ans:detalhesGuia>
                     <ans:procedimento><ans:codigoTabela>22</ans:codigoTabela><ans:codigoProcedimento>10101039</ans:codigoProcedimento></ans:procedimento>
                     <ans:valorInformado>120.50</ans:valorInformado>
                     <ans:valorLiberado>100.00</ans:valorLiberado>
                     <ans:relacaoGlosa><ans:valorGlosa>20.50</ans:valorGlosa><ans:tipoGlosa>1705</ans:tipoGlosa></ans:relacaoGlosa>
                    </ans:detalhesGuia>
                   </ans:relacaoGuias>
                  </ans:dadosProtocolo></ans:dadosConta>
                 </ans:demonstrativoAnaliseConta></ans:demonstrativosRetorno></ans:operadoraParaPrestador>
                </ans:mensagemTISS>
                """.trim();
        List<TissLoteService.LinhaRetorno> l = TissLoteService.lerDemonstrativo(xml);
        assertEquals(1, l.size());
        assertEquals("42", l.get(0).numeroGuiaPrestador());
        assertEquals("OP-9", l.get(0).numeroGuiaOperadora());
        assertEquals(new BigDecimal("20.50"), l.get(0).glosado());
        assertEquals("1705", l.get(0).codigoGlosa());
    }

    @Test
    void retornoComDtdERecusado() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x>&e;</x>";
        try {
            TissLoteService.lerDemonstrativo(xxe);
            throw new AssertionError("deveria recusar DTD");
        } catch (IllegalArgumentException esperado) {
            assertTrue(esperado.getMessage().startsWith("Arquivo de retorno invalido"));
        }
    }

    private static TissContaItem tipo(String t) {
        TissContaItem i = new TissContaItem();
        i.setTipoItem(t);
        return i;
    }
}
