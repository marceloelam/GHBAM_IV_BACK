package br.com.iv.almoxarifado;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Leitura do XML da NF-e (modelo 55), sem banco. */
final class AlmoxNfe {

    static final int TAMANHO_MAXIMO = 3 * 1024 * 1024;
    private static final BigDecimal TOLERANCIA = new BigDecimal("0.05");

    record Lote(String lote, LocalDate validade, BigDecimal quantidade) { }

    /** valor = o que o item custou de fato: produto, menos desconto, mais frete e impostos cobrados por fora. */
    record Item(int numero, String codigo, String ean, String descricao, String unidade, BigDecimal quantidade,
            String unidadeTributavel, BigDecimal quantidadeTributavel, BigDecimal valor, List<Lote> lotes) { }

    record Nota(String chave, String numero, String serie, LocalDate emissao, String cnpj, String emitente, String telefone,
            String email, String cnpjDestino, String destino, BigDecimal valor, List<Item> itens, List<String> avisos) { }

    private AlmoxNfe() {
    }

    static Nota ler(byte[] arquivo) {
        if (arquivo == null || arquivo.length == 0) throw new IllegalArgumentException("Escolha o arquivo XML da nota.");
        if (arquivo.length > TAMANHO_MAXIMO) throw new IllegalArgumentException("Arquivo grande demais para ser o XML de uma nota.");
        Element inf = primeiro(documento(arquivo).getDocumentElement(), "infNFe");
        if (inf == null) throw new IllegalArgumentException("Esse arquivo nao e o XML de uma nota fiscal eletronica.");
        Element ide = exigido(inf, "ide");
        if (!"55".equals(texto(ide, "mod"))) throw new IllegalArgumentException("So a NF-e (modelo 55) pode ser importada.");
        String chave = inf.getAttribute("Id").replaceFirst("^NFe", "");
        if (!chaveValida(chave)) throw new IllegalArgumentException("A chave de acesso da nota e invalida: o arquivo pode ter sido alterado.");

        List<String> avisos = new ArrayList<>();
        Element protocolo = primeiro(inf.getOwnerDocument().getDocumentElement(), "infProt");
        String situacao = protocolo == null ? null : texto(protocolo, "cStat");
        if (!"100".equals(situacao) && !"150".equals(situacao)) avisos.add("O arquivo nao traz a autorizacao da SEFAZ. Peca ao fornecedor o XML autorizado.");
        else if (!chave.equals(texto(protocolo, "chNFe"))) throw new IllegalArgumentException("A autorizacao no arquivo e de outra nota.");
        if ("2".equals(texto(ide, "tpAmb"))) avisos.add("Nota emitida em ambiente de teste, sem valor fiscal.");
        if ("4".equals(texto(ide, "finNFe"))) avisos.add("E uma nota de devolucao, nao de venda.");

        List<Element> dets = filhos(inf, "det");
        List<BigDecimal> desonerado = new ArrayList<>();
        List<Item> itens = new ArrayList<>();
        for (Element det : dets) {
            Element prod = exigido(det, "prod");
            Element imposto = filho(det, "imposto");
            BigDecimal valor = BigDecimal.ZERO;
            // indTot 0: o item esta na nota mas nao entra no total (brinde).
            if (!"0".equals(texto(prod, "indTot"))) {
                valor = numero(prod, "vProd").subtract(numero(prod, "vDesc")).add(numero(prod, "vFrete")).add(numero(prod, "vSeg")).add(numero(prod, "vOutro"));
                if (imposto != null) {
                    for (String t : List.of("vIPI", "vICMSST", "vFCPST", "vII")) valor = valor.add(numero(primeiro(imposto, t)));
                }
            }
            desonerado.add(imposto == null ? BigDecimal.ZERO : numero(primeiro(imposto, "vICMSDeson")));
            BigDecimal quantidade = numero(prod, "qCom");
            if (quantidade.signum() <= 0) throw new IllegalArgumentException("Item sem quantidade na nota: " + texto(prod, "xProd") + ".");
            itens.add(new Item(itens.size() + 1, corte(texto(prod, "cProd"), 60), gtin(texto(prod, "cEAN")), texto(prod, "xProd"), texto(prod, "uCom"),
                    quantidade, texto(prod, "uTrib"), numero(prod, "qTrib"), valor, lotes(prod, quantidade, numero(prod, "qTrib"), avisos)));
        }
        if (itens.isEmpty()) throw new IllegalArgumentException("A nota nao tem itens.");

        Element totais = filho(inf, "total");
        BigDecimal total = totais == null ? BigDecimal.ZERO : numero(primeiro(totais, primeiro(totais, "vNFTot") == null ? "vNF" : "vNFTot"));
        // Venda a orgao publico costuma vir com ICMS desonerado, abatido do total.
        BigDecimal soma = soma(itens);
        BigDecimal abatimento = desonerado.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (abatimento.signum() > 0 && !perto(soma, total) && perto(soma.subtract(abatimento), total)) {
            for (int i = 0; i < itens.size(); i++) {
                Item x = itens.get(i);
                itens.set(i, new Item(x.numero, x.codigo, x.ean, x.descricao, x.unidade, x.quantidade, x.unidadeTributavel, x.quantidadeTributavel,
                        x.valor.subtract(desonerado.get(i)), x.lotes));
            }
            soma = soma(itens);
        }
        if (!perto(soma, total)) avisos.add("A soma dos itens (R$ " + soma + ") e diferente do total da nota (R$ " + total + "). Confira os precos.");

        Element emit = exigido(inf, "emit");
        Element dest = filho(inf, "dest");
        String cnpj = texto(emit, "CNPJ") == null ? texto(emit, "CPF") : texto(emit, "CNPJ");
        String emissao = texto(ide, "dhEmi") == null ? texto(ide, "dEmi") : texto(ide, "dhEmi");
        return new Nota(chave, texto(ide, "nNF"), texto(ide, "serie"), data(emissao), AlmoxRules.cnpjLimpo(cnpj), corte(texto(emit, "xNome"), 160),
                texto(filho(emit, "enderEmit"), "fone"), texto(emit, "email"),
                dest == null ? "" : AlmoxRules.cnpjLimpo(texto(dest, "CNPJ")), dest == null ? null : texto(dest, "xNome"), total, itens, avisos);
    }

    /** Lotes do item na unidade da nota. Sem lote na nota, ou com quantidade que nao fecha, volta uma parte so. */
    private static List<Lote> lotes(Element prod, BigDecimal quantidade, BigDecimal tributavel, List<String> avisos) {
        List<Lote> lidos = new ArrayList<>();
        for (Element r : filhos(prod, "rastro")) {
            lidos.add(new Lote(corte(AlmoxRules.normalizar(texto(r, "nLote")), 60), data(texto(r, "dVal")), numero(r, "qLote")));
        }
        if (lidos.isEmpty()) return List.of(new Lote(null, null, quantidade));
        if (lidos.size() == 1) return List.of(new Lote(lidos.get(0).lote, lidos.get(0).validade, quantidade));
        BigDecimal soma = lidos.stream().map(Lote::quantidade).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (soma.compareTo(quantidade) == 0) return lidos;
        if (soma.signum() > 0 && soma.compareTo(tributavel) == 0) {
            // Lote informado em unidades e item vendido em caixas.
            return lidos.stream().map(l -> new Lote(l.lote, l.validade, l.quantidade.multiply(quantidade).divide(tributavel, 6, java.math.RoundingMode.HALF_UP))).toList();
        }
        avisos.add("Os lotes de " + texto(prod, "xProd") + " somam " + soma.stripTrailingZeros().toPlainString() + " e a nota vende "
                + quantidade.stripTrailingZeros().toPlainString() + ". Informe o lote e a validade pela embalagem.");
        return List.of(new Lote(null, null, quantidade));
    }

    private static Document documento(byte[] arquivo) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            // Sem DOCTYPE nem entidade externa: o arquivo vem de fora e nao pode ler nada do servidor.
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setNamespaceAware(true);
            var b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b.parse(new ByteArrayInputStream(arquivo));
        } catch (Exception e) {
            throw new IllegalArgumentException("Nao foi possivel ler o arquivo. Use o XML da nota, nao o PDF (DANFE).");
        }
    }

    /** Digito verificador da chave (modulo 11). CNPJ alfanumerico: letra vale o codigo ASCII menos 48. */
    static boolean chaveValida(String chave) {
        if (chave == null || !chave.matches("[0-9A-Z]{43}[0-9]")) return false;
        int soma = 0;
        for (int i = 42, peso = 2; i >= 0; i--, peso = peso == 9 ? 2 : peso + 1) soma += (chave.charAt(i) - '0') * peso;
        int resto = soma % 11;
        return chave.charAt(43) - '0' == (resto < 2 ? 0 : 11 - resto);
    }

    private static String gtin(String v) {
        return AlmoxRules.gtinValido(v) ? AlmoxRules.codigoBarras(v) : null;
    }

    private static BigDecimal soma(List<Item> itens) {
        return itens.stream().map(Item::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static boolean perto(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(TOLERANCIA) <= 0;
    }

    private static LocalDate data(String v) {
        try {
            return v == null || v.length() < 10 ? null : LocalDate.parse(v.substring(0, 10));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private static String corte(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }

    private static BigDecimal numero(Element pai, String nome) {
        return numero(filho(pai, nome));
    }

    private static BigDecimal numero(Element e) {
        if (e == null || e.getTextContent().isBlank()) return BigDecimal.ZERO;
        try {
            return new BigDecimal(e.getTextContent().trim());
        } catch (NumberFormatException x) {
            throw new IllegalArgumentException("Valor invalido na nota em " + e.getLocalName() + ".");
        }
    }

    private static String texto(Element pai, String nome) {
        Element e = pai == null ? null : filho(pai, nome);
        return e == null || e.getTextContent().isBlank() ? null : e.getTextContent().trim();
    }

    private static Element exigido(Element pai, String nome) {
        Element e = filho(pai, nome);
        if (e == null) throw new IllegalArgumentException("XML da nota incompleto: falta " + nome + ".");
        return e;
    }

    private static Element filho(Element pai, String nome) {
        List<Element> f = filhos(pai, nome);
        return f.isEmpty() ? null : f.get(0);
    }

    private static List<Element> filhos(Element pai, String nome) {
        List<Element> r = new ArrayList<>();
        if (pai == null) return r;
        for (Node n = pai.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && nome.equals(e.getLocalName())) r.add(e);
        }
        return r;
    }

    private static Element primeiro(Element raiz, String nome) {
        return nome.equals(raiz.getLocalName()) ? raiz : (Element) raiz.getElementsByTagNameNS("*", nome).item(0);
    }
}
