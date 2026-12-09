package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.URL;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissContaItem;
import br.com.iv.entity.TissOperadora;

/**
 * Valida o XML do lote contra o XSD OFICIAL da ANS (Componente de Comunicacao 04.03.00, copiado de
 * src/test/resources/tiss/xsd-4.03.00). Evita o erro de ordem/posicao de tag que so a operadora
 * acusava no envio.
 */
class TissXmlBuilderXsdTest {

    private static Schema schema;

    @BeforeAll
    static void carregaSchema() throws Exception {
        URL raiz = TissXmlBuilderXsdTest.class.getResource("/tiss/xsd-4.03.00/tissV4_03_00.xsd");
        SchemaFactory sf = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        schema = sf.newSchema(raiz);
    }

    private static List<String> erros(String xml) throws Exception {
        List<String> out = new ArrayList<>();
        Validator v = schema.newValidator();
        v.setErrorHandler(new ErrorHandler() {
            public void warning(SAXParseException e) { }
            public void error(SAXParseException e) { out.add(e.getMessage()); }
            public void fatalError(SAXParseException e) { out.add(e.getMessage()); }
        });
        try {
            v.validate(new StreamSource(new ByteArrayInputStream(xml.getBytes(TissXmlBuilder.CHARSET))));
        } catch (SAXException e) {
            out.add(e.getMessage());
        }
        return out;
    }

    private static void valido(String xml) throws Exception {
        List<String> e = erros(xml);
        if (!e.isEmpty()) fail("XML fora do XSD 4.03.00:\n" + String.join("\n", e));
    }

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

    private static final LocalDateTime AGORA = LocalDateTime.of(2026, 12, 9, 8, 15, 12);

    @Test
    void loteSpSadtValidaNoXsdOficial() throws Exception {
        valido(TissXmlBuilder.montar(operadora(), "7",
                List.of(new TissXmlBuilder.Guia(conta(), List.of(procedimento(), material()))), AGORA).xml());
    }

    @Test
    void loteConsultaValidaNoXsdOficial() throws Exception {
        valido(TissXmlBuilder.montar(operadora(), "3",
                List.of(new TissXmlBuilder.Guia(guiaConsulta(), List.of(consulta()))), AGORA).xml());
    }

    @Test
    void loteConsultaCompletoValidaNoXsdOficial() throws Exception {
        TissConta c = guiaConsulta();
        c.setCoberturaEspecial("01");
        c.setSaudeOcupacional("01");
        c.setNumeroautorizacao("OP-77");
        c.setNumeroGuiaPrestador("5001");
        c.setObservacao("Consulta de retorno");
        c.setAtendimentoRn(Boolean.TRUE);
        valido(TissXmlBuilder.montar(operadora(), "4",
                List.of(new TissXmlBuilder.Guia(c, List.of(consulta()))), AGORA).xml());
    }

    @Test
    void identificacaoPorCnpjValidaNoXsdOficial() throws Exception {
        TissOperadora op = operadora();
        op.setIdentificacaoPrestador("CNPJ");
        op.setCnpjPrestador("12.345.678/0001-90");
        valido(TissXmlBuilder.montar(op, "5",
                List.of(new TissXmlBuilder.Guia(guiaConsulta(), List.of(consulta()))), AGORA).xml());
        valido(TissXmlBuilder.montar(op, "6",
                List.of(new TissXmlBuilder.Guia(conta(), List.of(procedimento()))), AGORA).xml());
    }

    @Test
    void validadorRejeitaXmlComTagForaDeOrdem() throws Exception {
        // Garante que o teste nao e "sempre verde": o XML antigo (regime fora de dadosAtendimento) tem de falhar.
        String xml = TissXmlBuilder.montar(operadora(), "3",
                List.of(new TissXmlBuilder.Guia(guiaConsulta(), List.of(consulta()))), AGORA).xml();
        String quebrado = xml.replace("<ans:dadosAtendimento><ans:regimeAtendimento>01</ans:regimeAtendimento>",
                "<ans:regimeAtendimento>01</ans:regimeAtendimento><ans:dadosAtendimento>");
        assertTrue(!quebrado.equals(xml), "o XML de referencia deveria conter o trecho trocado");
        assertTrue(!erros(quebrado).isEmpty());
    }
}
