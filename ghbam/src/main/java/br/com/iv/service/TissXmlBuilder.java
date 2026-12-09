package br.com.iv.service;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissContaItem;
import br.com.iv.entity.TissOperadora;

/**
 * Monta a mensagem TISS de envio de lote de guias SP/SADT ou de consulta (padrao ANS 4.0x; a
 * versao vem da operadora). Um lote leva um tipo so de guia.
 *
 * Sem banco e sem estado: recebe operadora, contas e itens e devolve o XML e o hash. O hash
 * do epilogo e o MD5 da concatenacao do conteudo de todas as tags anteriores, em ISO-8859-1
 * (regra do padrao). O arquivo deve ser conferido no validador da operadora antes do
 * primeiro envio: o XSD oficial nao esta no repositorio.
 */
public final class TissXmlBuilder {

    public static final Charset CHARSET = Charset.forName("ISO-8859-1");
    private static final String NS = "http://www.ans.gov.br/padroes/tiss/schemas";
    private static final DateTimeFormatter DATA = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");

    // Tabela 26 (conselho profissional) e tabela 59 (UF, codigo IBGE).
    static final Map<String, String> CONSELHO = Map.ofEntries(Map.entry("CRAS", "01"), Map.entry("COREN", "02"),
            Map.entry("CRF", "03"), Map.entry("CRFA", "04"), Map.entry("CREFITO", "05"), Map.entry("CRM", "06"),
            Map.entry("CRN", "07"), Map.entry("CRO", "08"), Map.entry("CRP", "09"));
    static final Map<String, String> UF = Map.ofEntries(Map.entry("RO", "11"), Map.entry("AC", "12"),
            Map.entry("AM", "13"), Map.entry("RR", "14"), Map.entry("PA", "15"), Map.entry("AP", "16"),
            Map.entry("TO", "17"), Map.entry("MA", "21"), Map.entry("PI", "22"), Map.entry("CE", "23"),
            Map.entry("RN", "24"), Map.entry("PB", "25"), Map.entry("PE", "26"), Map.entry("AL", "27"),
            Map.entry("SE", "28"), Map.entry("BA", "29"), Map.entry("MG", "31"), Map.entry("ES", "32"),
            Map.entry("RJ", "33"), Map.entry("SP", "35"), Map.entry("PR", "41"), Map.entry("SC", "42"),
            Map.entry("RS", "43"), Map.entry("MS", "50"), Map.entry("MT", "51"), Map.entry("GO", "52"),
            Map.entry("DF", "53"));

    public record Guia(TissConta conta, List<TissContaItem> itens) {}

    public record Resultado(String xml, String hash, BigDecimal valorTotal) {}

    private final StringBuilder conteudo = new StringBuilder();
    private XMLStreamWriter w;

    private TissXmlBuilder() {}

    /** Pendencias que impedem a guia de entrar no lote; vazio = pode entrar. */
    public static List<String> pendencias(TissConta conta, List<TissContaItem> itens, TissOperadora op) {
        if (conta.isGuiaConsulta()) return pendenciasConsulta(conta, itens, op);
        List<String> p = new ArrayList<>();
        if (!"VALIDADA".equalsIgnoreCase(conta.getStatus())) p.add("conta nao validada");
        if (vazio(conta.getNumerocarteira())) p.add("carteira do beneficiario");
        if (vazio(conta.getCnesprestador())) p.add("CNES do prestador");
        if (itens == null || itens.isEmpty()) p.add("sem itens");
        if (!prestadorIdentificado(op)) p.add(porCnpj(op) ? "CNPJ do prestador (14 digitos)" : "codigo do prestador na operadora");
        if (itens != null && itens.stream().noneMatch(i -> despesa(i) == null)) p.add("nenhum procedimento (so despesas)");
        TissContaItem prof = profissional(itens);
        if (prof == null) p.add("profissional com conselho, numero, UF e CBO em algum procedimento");
        if (itens != null) {
            for (TissContaItem i : itens) {
                if (vazio(i.getCodigo())) p.add("item sem codigo: " + texto(i.getDescricao()));
                if (data(i.getDataExecucao()) == null) p.add("item sem data de execucao: " + texto(i.getCodigo()));
            }
        }
        return p;
    }

    /**
     * Guia de consulta: um unico procedimento (a consulta), executor identificado e os campos
     * obrigatorios do padrao 4.03 (indicacao de acidente, tipo de consulta, regime).
     */
    static List<String> pendenciasConsulta(TissConta conta, List<TissContaItem> itens, TissOperadora op) {
        List<String> p = new ArrayList<>();
        if (!"VALIDADA".equalsIgnoreCase(conta.getStatus())) p.add("guia nao validada");
        if (vazio(conta.getNumerocarteira())) p.add("4 - numero do cartao");
        if (vazio(conta.getCnesprestador())) p.add("11 - CNES");
        if (!prestadorIdentificado(op)) p.add(porCnpj(op) ? "9 - CNPJ do contratado (14 digitos)" : "9 - codigo do prestador na operadora");
        if (!INDICACAO_ACIDENTE.contains(texto(conta.getIndicacaoAcidente()))) p.add("17 - indicacao de acidente");
        if (!TIPO_CONSULTA.contains(texto(conta.getTipoConsulta()))) p.add("19 - tipo da consulta");
        if (!REGIME.contains(texto(conta.getRegimeAtendimento()))) p.add("28 - regime de atendimento");
        if (itens == null || itens.size() != 1) {
            p.add("a guia de consulta tem exatamente um procedimento");
            return p;
        }
        TissContaItem i = itens.get(0);
        if (vazio(i.getCodigo())) p.add("21 - codigo do procedimento");
        if (data(i.getDataExecucao()) == null) p.add("18 - data da consulta");
        if (total(i).signum() <= 0) p.add("22 - valor do procedimento");
        if (vazio(i.getExecutante())) p.add("12 - nome do executor");
        if (!CONSELHO.containsKey(sigla(i.getConselho())) || vazio(numeroConselho(i.getConselho()))) {
            p.add("13/14 - conselho e numero do executor");
        }
        if (!UF.containsKey(texto(i.getUfConselho()).toUpperCase())) p.add("15 - UF do conselho");
        if (vazio(i.getCbo())) p.add("16 - CBO-S");
        return p;
    }

    static final List<String> INDICACAO_ACIDENTE = List.of("0", "1", "2", "9");
    static final List<String> TIPO_CONSULTA = List.of("1", "2", "3", "4");
    static final List<String> REGIME = List.of("01", "02", "03", "04", "05");

    public static Resultado montar(TissOperadora op, String numeroLote, List<Guia> guias, LocalDateTime agora) {
        try {
            return new TissXmlBuilder().escrever(op, numeroLote, guias, agora);
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Falha ao montar XML TISS: " + e.getMessage(), e);
        }
    }

    private Resultado escrever(TissOperadora op, String numeroLote, List<Guia> guias, LocalDateTime agora)
            throws XMLStreamException {
        StringWriter saida = new StringWriter();
        // Declaracao com aspas duplas (o StAX usa simples; validadores de operadora estranham).
        saida.write("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>");
        w = XMLOutputFactory.newInstance().createXMLStreamWriter(saida);
        w.setPrefix("ans", NS);
        w.writeStartElement("ans", "mensagemTISS", NS);
        w.writeNamespace("ans", NS);

        abre("cabecalho");
        abre("identificacaoTransacao");
        el("tipoTransacao", "ENVIO_LOTE_GUIAS");
        el("sequencialTransacao", numeroLote);
        el("dataRegistroTransacao", agora.toLocalDate().format(DATA));
        el("horaRegistroTransacao", agora.toLocalTime().format(HORA));
        fecha();
        abre("origem");
        abre("identificacaoPrestador");
        if (porCnpj(op)) el("CNPJ", digitos(op.getCnpjPrestador()));
        else el("codigoPrestadorNaOperadora", op.getCodigoPrestador());
        fecha();
        fecha();
        abre("destino");
        el("registroANS", op.getRegistroans());
        fecha();
        el("Padrao", op.getVersaoTiss());
        fecha();

        BigDecimal totalLote = BigDecimal.ZERO;
        abre("prestadorParaOperadora");
        abre("loteGuias");
        el("numeroLote", numeroLote);
        abre("guiasTISS");
        for (Guia g : guias) {
            totalLote = totalLote.add(guia(op, g));
        }
        fecha();
        fecha();
        fecha();

        String hash = md5(conteudo.toString());
        abre("epilogo");
        w.writeStartElement("ans", "hash", NS);
        w.writeCharacters(hash);
        w.writeEndElement();
        fecha();

        w.writeEndElement();
        w.writeEndDocument();
        w.close();
        return new Resultado(saida.toString(), hash, totalLote);
    }

    /**
     * guiaConsulta (ctm_consultaGuia). A ordem das tags segue o schema; o nome do beneficiario
     * nao vai no XML (so na guia impressa), como ja acontece na SP/SADT.
     */
    private BigDecimal guiaConsulta(TissOperadora op, Guia g) throws XMLStreamException {
        TissConta c = g.conta();
        TissContaItem i = g.itens().get(0);
        abre("guiaConsulta");
        abre("cabecalhoConsulta");
        el("registroANS", op.getRegistroans());
        el("numeroGuiaPrestador", numeroGuia(c));
        fecha();
        if (!vazio(c.getNumeroautorizacao())) el("numeroGuiaOperadora", c.getNumeroautorizacao());
        abre("dadosBeneficiario");
        el("numeroCarteira", c.getNumerocarteira());
        el("atendimentoRN", Boolean.TRUE.equals(c.getAtendimentoRn()) ? "S" : "N");
        fecha();
        abre("contratadoExecutante");
        contratado(op);
        // 4.0x: o nomeContratado foi retirado do ct_contratadoDados; so o CNES segue o contratado.
        el("CNES", c.getCnesprestador());
        fecha();
        abre("profissionalExecutante");
        el("nomeProfissional", i.getExecutante());
        el("conselhoProfissional", CONSELHO.get(sigla(i.getConselho())));
        el("numeroConselhoProfissional", numeroConselho(i.getConselho()));
        el("UF", UF.get(texto(i.getUfConselho()).toUpperCase()));
        el("CBOS", texto(i.getCbo()));
        fecha();
        el("indicacaoAcidente", c.getIndicacaoAcidente());
        // ctm_consultaAtendimento: cobertura, regime e saude ocupacional ficam DENTRO de dadosAtendimento.
        abre("dadosAtendimento");
        if (!vazio(c.getCoberturaEspecial())) el("coberturaEspecial", c.getCoberturaEspecial());
        el("regimeAtendimento", c.getRegimeAtendimento());
        if (!vazio(c.getSaudeOcupacional())) el("saudeOcupacional", c.getSaudeOcupacional());
        el("dataAtendimento", data(i.getDataExecucao()).format(DATA));
        el("tipoConsulta", c.getTipoConsulta());
        abre("procedimento");
        el("codigoTabela", vazio(i.getTabela()) ? op.getTabelaPadrao() : i.getTabela());
        el("codigoProcedimento", i.getCodigo());
        el("valorProcedimento", valor(total(i)));
        fecha();
        fecha();
        if (!vazio(c.getObservacao())) el("observacao", corta(c.getObservacao(), 500));
        fecha();
        return total(i);
    }

    private BigDecimal guia(TissOperadora op, Guia g) throws XMLStreamException {
        TissConta c = g.conta();
        if (c.isGuiaConsulta()) return guiaConsulta(op, g);
        abre("guiaSP-SADT");
        abre("cabecalhoGuia");
        el("registroANS", op.getRegistroans());
        el("numeroGuiaPrestador", numeroGuia(c));
        fecha();
        if (!vazio(c.getNumeroautorizacao())) {
            abre("dadosAutorizacao");
            el("numeroGuiaOperadora", c.getNumeroautorizacao());
            el("dataAutorizacao", dataOuHoje(c.getDataabertura()));
            el("senha", c.getNumeroautorizacao());
            fecha();
        }
        abre("dadosBeneficiario");
        el("numeroCarteira", c.getNumerocarteira());
        el("atendimentoRN", "N");
        fecha();

        TissContaItem prof = profissional(g.itens());
        abre("dadosSolicitante");
        abre("contratadoSolicitante");
        contratado(op);
        fecha();
        el("nomeContratadoSolicitante", vazio(op.getNomePrestador()) ? op.getCodigoPrestador() : op.getNomePrestador());
        abre("profissionalSolicitante");
        el("nomeProfissional", prof.getExecutante());
        el("conselhoProfissional", CONSELHO.get(sigla(prof.getConselho())));
        el("numeroConselhoProfissional", numeroConselho(prof.getConselho()));
        el("UF", UF.get(texto(prof.getUfConselho()).toUpperCase()));
        el("CBOS", texto(prof.getCbo()));
        fecha();
        fecha();

        abre("dadosSolicitacao");
        el("caraterAtendimento", texto(c.getTipo()).toUpperCase().contains("ELETIV") ? "1" : op.getCaraterPadrao());
        fecha();

        abre("dadosExecutante");
        abre("contratadoExecutante");
        contratado(op);
        fecha();
        el("CNES", c.getCnesprestador());
        fecha();

        abre("dadosAtendimento");
        el("tipoAtendimento", tipoAtendimento(op.getTipoAtendimentoPadrao()));
        el("indicacaoAcidente", "9");
        el("regimeAtendimento", op.getRegimeAtendimentoPadrao());
        fecha();

        BigDecimal procedimentos = BigDecimal.ZERO;
        BigDecimal[] despesas = new BigDecimal[9];
        java.util.Arrays.fill(despesas, BigDecimal.ZERO);
        int seq = 1;
        abre("procedimentosExecutados");
        for (TissContaItem i : g.itens()) {
            if (despesa(i) != null) continue;
            abre("procedimentoExecutado");
            el("sequencialItem", String.valueOf(seq++));
            el("dataExecucao", data(i.getDataExecucao()).format(DATA));
            abre("procedimento");
            el("codigoTabela", vazio(i.getTabela()) ? op.getTabelaPadrao() : i.getTabela());
            el("codigoProcedimento", i.getCodigo());
            el("descricaoProcedimento", corta(i.getDescricao(), 150));
            fecha();
            el("quantidadeExecutada", qtdInteira(i.getQuantidade()));
            el("reducaoAcrescimo", "1.00");
            el("valorUnitario", valor(i.getValorUnitario()));
            el("valorTotal", valor(total(i)));
            fecha();
            procedimentos = procedimentos.add(total(i));
        }
        fecha();

        if (g.itens().stream().anyMatch(i -> despesa(i) != null)) {
            abre("outrasDespesas");
            int seqDespesa = 1;
            for (TissContaItem i : g.itens()) {
                String codigo = despesa(i);
                if (codigo == null) continue;
                abre("despesa");
                el("sequencialItem", String.valueOf(seqDespesa++));
                el("codigoDespesa", codigo);
                abre("servicosExecutados");
                el("dataExecucao", data(i.getDataExecucao()).format(DATA));
                el("codigoTabela", vazio(i.getTabela()) ? tabelaDespesa(codigo) : i.getTabela());
                el("codigoProcedimento", i.getCodigo());
                el("quantidadeExecutada", qtd(i.getQuantidade()));
                el("unidadeMedida", "036");
                el("reducaoAcrescimo", "1.00");
                el("valorUnitario", valor(i.getValorUnitario()));
                el("valorTotal", valor(total(i)));
                el("descricaoProcedimento", corta(i.getDescricao(), 150));
                fecha();
                fecha();
                int idx = Integer.parseInt(codigo);
                despesas[idx] = despesas[idx].add(total(i));
            }
            fecha();
        }

        BigDecimal geral = procedimentos;
        for (BigDecimal d : despesas) geral = geral.add(d);
        abre("valorTotal");
        el("valorProcedimentos", valor(procedimentos));
        el("valorDiarias", valor(despesas[5]));
        el("valorTaxasAlugueis", valor(despesas[7]));
        el("valorMateriais", valor(despesas[3]));
        el("valorMedicamentos", valor(despesas[2]));
        el("valorOPME", valor(despesas[8]));
        el("valorGasesMedicinais", valor(despesas[1]));
        el("valorTotalGeral", valor(geral));
        fecha();
        fecha();
        return geral;
    }

    // --- escrita: toda tag com texto entra no hash do epilogo ---

    private void abre(String nome) throws XMLStreamException {
        w.writeStartElement("ans", nome, NS);
    }

    private void fecha() throws XMLStreamException {
        w.writeEndElement();
    }

    private void el(String nome, String valor) throws XMLStreamException {
        String v = texto(valor);
        w.writeStartElement("ans", nome, NS);
        w.writeCharacters(v);
        w.writeEndElement();
        conteudo.append(v);
    }

    /** Identificacao do contratado (ct_contratadoDados): codigo na operadora ou CNPJ. */
    private void contratado(TissOperadora op) throws XMLStreamException {
        if (porCnpj(op)) el("cnpjContratado", digitos(op.getCnpjPrestador()));
        else el("codigoPrestadorNaOperadora", op.getCodigoPrestador());
    }

    // --- regras auxiliares (pacote, para teste) ---

    static boolean porCnpj(TissOperadora op) {
        return op != null && "CNPJ".equalsIgnoreCase(texto(op.getIdentificacaoPrestador()));
    }

    static boolean prestadorIdentificado(TissOperadora op) {
        if (op == null) return false;
        return porCnpj(op) ? digitos(op.getCnpjPrestador()).length() == 14 : !vazio(op.getCodigoPrestador());
    }

    /** Numero da guia no prestador: o da numeracao propria da operadora, senao o id da conta. */
    static String numeroGuia(TissConta c) {
        return vazio(c.getNumeroGuiaPrestador()) ? String.valueOf(c.getIdtissconta()) : c.getNumeroGuiaPrestador().trim();
    }

    private static String digitos(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    /** Codigo da tabela 25 quando o item e despesa (material, medicamento...); null = procedimento. */
    static String despesa(TissContaItem i) {
        String t = texto(i.getTipoItem()).toUpperCase();
        if (t.contains("GAS")) return "01";
        if (t.contains("MEDIC")) return "02";
        if (t.contains("OPME") || t.contains("ORTESE") || t.contains("PROTESE")) return "08";
        if (t.contains("MATERIA")) return "03";
        if (t.contains("DIARIA")) return "05";
        if (t.contains("TAXA") || t.contains("ALUGUE")) return "07";
        return null;
    }

    private static String tabelaDespesa(String codigo) {
        return switch (codigo) {
            case "02" -> "20";
            case "03", "08" -> "19";
            default -> "18";
        };
    }

    static TissContaItem profissional(List<TissContaItem> itens) {
        if (itens == null) return null;
        return itens.stream()
                .filter(i -> despesa(i) == null)
                .filter(i -> CONSELHO.containsKey(sigla(i.getConselho())) && !vazio(numeroConselho(i.getConselho()))
                        && UF.containsKey(texto(i.getUfConselho()).toUpperCase()) && !vazio(i.getCbo())
                        && !vazio(i.getExecutante()))
                .findFirst().orElse(null);
    }

    /** "CRM 12345" / "CRM-12345" / "CRM" -> "CRM". */
    static String sigla(String conselho) {
        return texto(conselho).toUpperCase().replaceAll("[^A-Z].*$", "");
    }

    static String numeroConselho(String conselho) {
        return texto(conselho).replaceAll("\\D", "");
    }

    static LocalDate data(String valor) {
        String t = texto(valor);
        try {
            if (t.matches("^\\d{4}-\\d{2}-\\d{2}.*")) return LocalDate.parse(t.substring(0, 10));
            if (t.matches("^\\d{4}/\\d{2}/\\d{2}.*")) return LocalDate.parse(t.substring(0, 10).replace('/', '-'));
            if (t.matches("^\\d{2}/\\d{2}/\\d{4}.*")) {
                return LocalDate.of(Integer.parseInt(t.substring(6, 10)), Integer.parseInt(t.substring(3, 5)),
                        Integer.parseInt(t.substring(0, 2)));
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private static String dataOuHoje(String valor) {
        LocalDate d = data(valor);
        return (d == null ? LocalDate.now() : d).format(DATA);
    }

    private static BigDecimal total(TissContaItem i) {
        if (i.getValorTotal() != null) return i.getValorTotal();
        BigDecimal q = i.getQuantidade() == null ? BigDecimal.ONE : i.getQuantidade();
        return i.getValorUnitario() == null ? BigDecimal.ZERO : i.getValorUnitario().multiply(q);
    }

    static String valor(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String qtd(BigDecimal q) {
        return (q == null ? BigDecimal.ONE : q).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** procedimentoExecutado: st_numerico3 (inteiro de 1 a 999); as despesas aceitam decimal (qtd). */
    private static String qtdInteira(BigDecimal q) {
        int n = (q == null ? BigDecimal.ONE : q).setScale(0, RoundingMode.HALF_UP).intValue();
        return String.valueOf(Math.max(1, Math.min(999, n)));
    }

    /**
     * dm_tipoAtendimento 4.0x: o "11" (Pronto Socorro) foi inativado na 4.00.00; o padrao antigo
     * gravado nas operadoras vira "13" (pequenos atendimentos) em vez de gerar XML invalido.
     */
    private static String tipoAtendimento(String t) {
        return vazio(t) || "11".equals(t.trim()) ? "13" : t.trim();
    }

    private static String corta(String s, int max) {
        String t = texto(s);
        return t.length() <= max ? t : t.substring(0, max);
    }

    static String md5(String conteudo) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(conteudo.getBytes(CHARSET)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean vazio(String s) {
        return s == null || s.isBlank();
    }

    private static String texto(String s) {
        return s == null ? "" : s.trim();
    }
}
