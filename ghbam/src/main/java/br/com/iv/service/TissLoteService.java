package br.com.iv.service;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissContaItem;
import br.com.iv.entity.TissGlosa;
import br.com.iv.entity.TissLote;
import br.com.iv.entity.TissOperadora;
import br.com.iv.repository.TissContaItemRepository;
import br.com.iv.repository.TissContaRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * TISS de ponta a ponta para unidades com convenio: cadastro da operadora, lote XML de guias
 * SP/SADT e importacao do demonstrativo de analise de conta (glosas). Toda operacao recebe a
 * unidade ja conferida contra a sessao pelo controller.
 */
@ApplicationScoped
public class TissLoteService {

    @Inject
    TissContaRepository contaRepository;

    @Inject
    TissContaItemRepository itemRepository;

    // --- operadoras ---

    public List<TissOperadora> listarOperadoras(String unidade) {
        return TissOperadora.list("unidade = ?1 order by nome", unidade);
    }

    @Transactional
    public TissOperadora salvarOperadora(String unidade, TissOperadora dados, String usuario) {
        String ans = somenteDigitos(dados.getRegistroans());
        if (ans.length() != 6) throw new IllegalArgumentException("Registro ANS deve ter 6 digitos");
        if (vazio(dados.getNome())) throw new IllegalArgumentException("Informe o nome da operadora");
        if (vazio(dados.getCodigoPrestador())) {
            throw new IllegalArgumentException("Informe o codigo do prestador na operadora (vem do contrato)");
        }
        TissOperadora op = TissOperadora.find("unidade = ?1 and registroans = ?2", unidade, ans).firstResult();
        if (op == null) {
            op = new TissOperadora();
            op.setUnidade(unidade);
            op.setRegistroans(ans);
        }
        op.setNome(dados.getNome().trim());
        op.setCodigoPrestador(dados.getCodigoPrestador().trim());
        op.setCnpjPrestador(somenteDigitos(dados.getCnpjPrestador()));
        op.setNomePrestador(dados.getNomePrestador());
        if (!vazio(dados.getVersaoTiss())) op.setVersaoTiss(dados.getVersaoTiss().trim());
        if (!vazio(dados.getTabelaPadrao())) op.setTabelaPadrao(dados.getTabelaPadrao().trim());
        if (!vazio(dados.getCaraterPadrao())) op.setCaraterPadrao(dados.getCaraterPadrao().trim());
        if (!vazio(dados.getTipoAtendimentoPadrao())) op.setTipoAtendimentoPadrao(dados.getTipoAtendimentoPadrao().trim());
        if (!vazio(dados.getRegimeAtendimentoPadrao())) op.setRegimeAtendimentoPadrao(dados.getRegimeAtendimentoPadrao().trim());
        op.setAtivo(dados.isAtivo());
        op.setAtualizadoPor(usuario);
        op.persist();
        return op;
    }

    // --- lote ---

    /**
     * Junta as contas VALIDADAS da operadora no periodo que ainda nao sairam em lote. Conta com
     * pendencia fica fora e volta na lista, para nao derrubar o lote inteiro.
     */
    @Transactional
    public Map<String, Object> gerarLote(String unidade, String registroans, String d1, String d2, String usuario) {
        String ans = somenteDigitos(registroans);
        TissOperadora op = TissOperadora.find("unidade = ?1 and registroans = ?2 and ativo = true", unidade, ans)
                .firstResult();
        if (op == null) {
            throw new IllegalArgumentException("Cadastre a operadora " + ans + " desta unidade antes de gerar o lote");
        }
        List<TissXmlBuilder.Guia> guias = new ArrayList<>();
        List<Map<String, Object>> foraDoLote = new ArrayList<>();
        for (TissConta conta : contaRepository.listarPorPeriodoUnidade(d1, d2, unidade)) {
            if (!ans.equals(somenteDigitos(conta.getRegistroans())) || conta.getIdtisslote() != null) continue;
            List<TissContaItem> itens = itemRepository.listarPorConta(conta.getIdtissconta());
            List<String> pend = TissXmlBuilder.pendencias(conta, itens, op);
            if (pend.isEmpty()) {
                guias.add(new TissXmlBuilder.Guia(conta, itens));
            } else {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("idtissconta", conta.getIdtissconta());
                f.put("paciente", conta.getNomepaciente());
                f.put("pendencias", pend);
                foraDoLote.add(f);
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("foraDoLote", foraDoLote);
        if (guias.isEmpty()) {
            r.put("lote", null);
            r.put("mensagem", "Nenhuma conta pronta para esta operadora no periodo.");
            return r;
        }
        // O padrao limita o lote a 100 guias.
        if (guias.size() > 100) {
            guias = guias.subList(0, 100);
            r.put("aviso", "Lote limitado a 100 guias pelo padrao TISS; gere outro lote para as demais.");
        }

        op.setSequencialLote(op.getSequencialLote() + 1);
        String numero = String.valueOf(op.getSequencialLote());
        TissXmlBuilder.Resultado xml = TissXmlBuilder.montar(op, numero, guias, LocalDateTime.now());

        TissLote lote = new TissLote();
        lote.setUnidade(unidade);
        lote.setRegistroans(ans);
        lote.setNumeroLote(numero);
        lote.setQuantidadeGuias(guias.size());
        lote.setValorTotal(xml.valorTotal());
        lote.setHash(xml.hash());
        lote.setUsuario(usuario);
        lote.setXml(xml.xml());
        lote.persist();
        for (TissXmlBuilder.Guia g : guias) {
            g.conta().setIdtisslote(lote.getIdtisslote());
            g.conta().setStatus("ENVIADA_LOTE");
        }
        r.put("lote", lote);
        return r;
    }

    public List<TissLote> listarLotes(String unidade) {
        return TissLote.list("unidade = ?1 order by idtisslote desc", unidade);
    }

    public TissLote buscarLote(String unidade, int id) {
        TissLote lote = TissLote.findById(id);
        if (lote == null || !unidade.equals(lote.getUnidade())) {
            throw new IllegalArgumentException("Lote nao encontrado nesta unidade");
        }
        return lote;
    }

    @Transactional
    public TissLote registrarProtocolo(String unidade, int id, String protocolo) {
        if (vazio(protocolo)) throw new IllegalArgumentException("Informe o protocolo devolvido pela operadora");
        TissLote lote = buscarLote(unidade, id);
        lote.setProtocolo(protocolo.trim());
        lote.setStatus("ENVIADO");
        return lote;
    }

    // --- retorno (demonstrativo de analise de conta) ---

    /** Linha lida do demonstrativo, antes de casar com a conta. */
    record LinhaRetorno(String numeroGuiaPrestador, String numeroGuiaOperadora, String codigoProcedimento,
            BigDecimal informado, BigDecimal liberado, BigDecimal glosado, String codigoGlosa) {}

    @Transactional
    public Map<String, Object> importarRetorno(String unidade, String xml, String usuario) {
        List<LinhaRetorno> linhas = lerDemonstrativo(xml);
        int guias = 0, glosas = 0, ignoradas = 0;
        BigDecimal totalGlosado = BigDecimal.ZERO, totalLiberado = BigDecimal.ZERO;
        Map<Integer, BigDecimal[]> porConta = new LinkedHashMap<>();
        for (LinhaRetorno l : linhas) {
            Integer id = inteiro(l.numeroGuiaPrestador());
            TissConta conta = id == null ? null : contaRepository.findById((long) id);
            // So mexe em conta desta unidade: o arquivo vem de fora.
            if (conta == null || !unidade.equals(conta.getUnidade())) {
                ignoradas++;
                continue;
            }
            BigDecimal[] soma = porConta.computeIfAbsent(id, k -> new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
            soma[0] = soma[0].add(nz(l.glosado()));
            soma[1] = soma[1].add(nz(l.liberado()));
            if (!vazio(l.numeroGuiaOperadora())) conta.setNumeroguiaoperadora(l.numeroGuiaOperadora());
            if (nz(l.glosado()).signum() > 0) {
                TissGlosa g = new TissGlosa();
                g.setIdtisslote(conta.getIdtisslote());
                g.setIdtissconta(id);
                g.setCodigoProcedimento(l.codigoProcedimento());
                g.setCodigoGlosa(l.codigoGlosa());
                g.setValorInformado(l.informado());
                g.setValorGlosado(l.glosado());
                g.setValorLiberado(l.liberado());
                g.setUsuario(usuario);
                g.persist();
                glosas++;
            }
        }
        for (Map.Entry<Integer, BigDecimal[]> e : porConta.entrySet()) {
            TissConta conta = contaRepository.findById((long) e.getKey());
            conta.setValorglosado(e.getValue()[0]);
            conta.setValorliberado(e.getValue()[1]);
            conta.setStatus(e.getValue()[0].signum() > 0 ? "GLOSADA" : "PAGA");
            if (conta.getIdtisslote() != null) {
                TissLote lote = TissLote.findById(conta.getIdtisslote());
                if (lote != null) lote.setStatus("RETORNADO");
            }
            totalGlosado = totalGlosado.add(e.getValue()[0]);
            totalLiberado = totalLiberado.add(e.getValue()[1]);
            guias++;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("guias", guias);
        r.put("glosas", glosas);
        r.put("linhasIgnoradas", ignoradas);
        r.put("valorGlosado", totalGlosado);
        r.put("valorLiberado", totalLiberado);
        return r;
    }

    public List<TissGlosa> glosasDaConta(String unidade, int idtissconta) {
        TissConta conta = contaRepository.findById((long) idtissconta);
        if (conta == null || !unidade.equals(conta.getUnidade())) return List.of();
        return TissGlosa.list("idtissconta = ?1 order by idtissglosa", idtissconta);
    }

    /**
     * Le o demonstrativo pelo nome local das tags (o prefixo varia entre operadoras). Uma linha
     * por item de detalhesGuia; guia sem detalhe vira uma linha com os totais da guia.
     */
    static List<LinhaRetorno> lerDemonstrativo(String xml) {
        Document doc;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            // Arquivo externo: sem DTD nem entidade (XXE).
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setExpandEntityReferences(false);
            doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(TissXmlBuilder.CHARSET)));
        } catch (Exception e) {
            throw new IllegalArgumentException("Arquivo de retorno invalido: " + e.getMessage());
        }
        List<LinhaRetorno> out = new ArrayList<>();
        for (Element guia : porNome(doc.getDocumentElement(), "relacaoGuias")) {
            String prestador = texto(guia, "numeroGuiaPrestador");
            String operadora = texto(guia, "numeroGuiaOperadora");
            List<Element> detalhes = porNome(guia, "detalhesGuia");
            if (detalhes.isEmpty()) {
                out.add(new LinhaRetorno(prestador, operadora, null, numero(texto(guia, "valorInformadoGuia")),
                        numero(texto(guia, "valorLiberadoGuia")), numero(texto(guia, "valorGlosaGuia")), null));
                continue;
            }
            for (Element d : detalhes) {
                BigDecimal glosa = BigDecimal.ZERO;
                String tipo = null;
                for (Element g : porNome(d, "relacaoGlosa")) {
                    glosa = glosa.add(nz(numero(texto(g, "valorGlosa"))));
                    if (tipo == null) tipo = texto(g, "tipoGlosa");
                }
                out.add(new LinhaRetorno(prestador, operadora, texto(d, "codigoProcedimento"),
                        numero(texto(d, "valorInformado")), numero(texto(d, "valorLiberado")), glosa, tipo));
            }
        }
        return out;
    }

    private static List<Element> porNome(Element raiz, String nome) {
        List<Element> out = new ArrayList<>();
        NodeList nl = raiz.getElementsByTagNameNS("*", nome);
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n instanceof Element e) out.add(e);
        }
        return out;
    }

    private static String texto(Element raiz, String nome) {
        List<Element> l = porNome(raiz, nome);
        return l.isEmpty() ? null : l.get(0).getTextContent().trim();
    }

    private static BigDecimal numero(String s) {
        if (vazio(s)) return null;
        try {
            return new BigDecimal(s.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Integer inteiro(String s) {
        try {
            return vazio(s) ? null : Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String somenteDigitos(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    private static boolean vazio(String s) {
        return s == null || s.isBlank();
    }
}
