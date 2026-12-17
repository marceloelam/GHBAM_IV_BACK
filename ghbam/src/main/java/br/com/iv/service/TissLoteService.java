package br.com.iv.service;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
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

import br.com.iv.dto.TissGuiaConsultaDto;
import br.com.iv.entity.PacienteConvenio;
import br.com.iv.entity.TissConta;
import br.com.iv.entity.TissPlano;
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

    @Inject
    TissConvenioService convenioService;

    // Retorno automatico: o demonstrativo tambem baixa a cobranca do consultorio que originou a guia.
    @Inject
    FinanceiroConsultorioService financeiroConsultorioService;

    // --- operadoras ---

    public List<TissOperadora> listarOperadoras(String unidade) {
        return TissOperadora.list("unidade = ?1 order by nome", unidade);
    }

    @Transactional
    public TissOperadora salvarOperadora(String unidade, TissOperadora dados, String usuario) {
        String ans = somenteDigitos(dados.getRegistroans());
        if (ans.length() != 6) throw new IllegalArgumentException("Registro ANS deve ter 6 digitos");
        if (vazio(dados.getNome())) throw new IllegalArgumentException("Informe o nome da operadora");
        boolean porCnpj = "CNPJ".equalsIgnoreCase(texto(dados.getIdentificacaoPrestador()));
        if (porCnpj && somenteDigitos(dados.getCnpjPrestador()).length() != 14) {
            throw new IllegalArgumentException("Identificacao por CNPJ: informe o CNPJ do prestador com 14 digitos");
        }
        // Com CNPJ, o codigo na operadora pode faltar; a coluna e obrigatoria, entao guarda o CNPJ.
        if (vazio(dados.getCodigoPrestador())) {
            if (!porCnpj) throw new IllegalArgumentException("Informe o codigo do prestador na operadora (vem do contrato)");
            dados.setCodigoPrestador(somenteDigitos(dados.getCnpjPrestador()));
        }
        if (dados.getCarenciaDias() < 0) throw new IllegalArgumentException("Carencia nao pode ser negativa");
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
        op.setIdentificacaoPrestador(porCnpj ? "CNPJ" : "CODIGO");
        op.setCarenciaDias(dados.getCarenciaDias());
        if (dados.getPrazoPagamentoDias() != null && dados.getPrazoPagamentoDias() < 0) throw new IllegalArgumentException("Prazo de pagamento nao pode ser negativo");
        if (dados.getPrazoRecursoGlosaDias() != null && dados.getPrazoRecursoGlosaDias() < 0) throw new IllegalArgumentException("Prazo de recurso nao pode ser negativo");
        op.setPrazoPagamentoDias(dados.getPrazoPagamentoDias());
        op.setPrazoRecursoGlosaDias(dados.getPrazoRecursoGlosaDias());
        op.setContato(vazio(dados.getContato()) ? null : dados.getContato().trim());
        if (dados.getProximaGuia() != null && dados.getProximaGuia() < 1) {
            throw new IllegalArgumentException("Proxima guia deve ser maior que zero");
        }
        op.setProximaGuia(dados.getProximaGuia());
        // Ultimo lote enviado: so sobe (quem migra de outro sistema continua a numeracao);
        // descer repetiria numero de lote ja enviado.
        if (dados.getSequencialLote() > op.getSequencialLote()) op.setSequencialLote(dados.getSequencialLote());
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
    public Map<String, Object> gerarLote(String unidade, String registroans, String d1, String d2, String usuario,
            String tipoGuia) {
        boolean consulta = TissConta.GUIA_CONSULTA.equalsIgnoreCase(texto(tipoGuia));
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
            // O padrao nao mistura guia de consulta e SP/SADT no mesmo lote.
            if (conta.isGuiaConsulta() != consulta) continue;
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

        // Numeracao propria da operadora: guia que ainda nao tem numero recebe agora.
        for (TissXmlBuilder.Guia g : guias) atribuirNumeroGuia(op, g.conta());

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
        lote.setTipoGuia(consulta ? TissConta.GUIA_CONSULTA : TissConta.GUIA_SPSADT);
        lote.setXml(xml.xml());
        lote.persist();
        for (TissXmlBuilder.Guia g : guias) {
            g.conta().setIdtisslote(lote.getIdtisslote());
            g.conta().setStatus("ENVIADA_LOTE");
        }
        r.put("lote", lote);
        return r;
    }

    // --- guia de consulta (V281) ---

    /**
     * Cria ou corrige a guia de consulta (conta + um procedimento). Fica VALIDADA quando nao ha
     * pendencia; senao ABERTA, com a lista do que falta. Guia que ja saiu em lote nao muda.
     */
    @Transactional
    public Map<String, Object> salvarGuiaConsulta(String unidade, TissGuiaConsultaDto d, String usuario,
            String cnesDaUnidade) {
        if (d == null) throw new IllegalArgumentException("Dados da guia ausentes");
        String ans = somenteDigitos(d.getRegistroans());
        TissOperadora op = TissOperadora.find("unidade = ?1 and registroans = ?2 and ativo = true", unidade, ans)
                .firstResult();
        if (op == null) throw new IllegalArgumentException("Escolha uma operadora ativa cadastrada nesta unidade");
        if (vazio(d.getNomepaciente())) throw new IllegalArgumentException("Informe o paciente (campo 7)");
        if (TissXmlBuilder.data(d.getDataConsulta()) == null) {
            throw new IllegalArgumentException("Informe a data da consulta (campo 18)");
        }

        TissConta conta;
        TissContaItem item = null;
        if (d.getIdtissconta() != null && d.getIdtissconta() > 0) {
            conta = contaRepository.findById((long) d.getIdtissconta());
            if (conta == null || !unidade.equals(conta.getUnidade()) || !conta.isGuiaConsulta()) {
                throw new IllegalArgumentException("Guia de consulta nao encontrada nesta unidade");
            }
            if (conta.getIdtisslote() != null) {
                throw new IllegalArgumentException("Guia ja enviada no lote " + conta.getIdtisslote() + "; nao pode mudar");
            }
            List<TissContaItem> itens = itemRepository.listarPorConta(conta.getIdtissconta());
            if (!itens.isEmpty()) item = itens.get(0);
        } else {
            conta = new TissConta();
            conta.setUnidade(unidade);
            conta.setTipoGuia(TissConta.GUIA_CONSULTA);
            conta.setTipo("CONSULTA");
            conta.setOrigem("GUIA_CONSULTA");
            conta.setCriadoPor(usuario);
        }
        String data = TissXmlBuilder.data(d.getDataConsulta()).toString();
        conta.setBam(d.getBam());
        conta.setIdpaciente(d.getIdpaciente());
        conta.setNomepaciente(corta(d.getNomepaciente(), 120));
        conta.setNomeSocial(corta(d.getNomeSocial(), 70));
        conta.setOperadora(op.getNome());
        conta.setRegistroans(ans);
        conta.setNumerocarteira(corta(d.getNumerocarteira(), 40));
        conta.setValidadeCarteira(corta(d.getValidadeCarteira(), 10));
        conta.setAtendimentoRn(Boolean.TRUE.equals(d.getAtendimentoRn()));
        conta.setNumeroautorizacao(corta(d.getNumeroGuiaOperadora(), 40));
        conta.setCnesprestador(corta(vazio(d.getCnes()) ? cnesDaUnidade : d.getCnes(), 15));
        conta.setIndicacaoAcidente(texto(d.getIndicacaoAcidente()));
        conta.setCoberturaEspecial(texto(d.getCoberturaEspecial()));
        conta.setRegimeAtendimento(texto(d.getRegimeAtendimento()));
        conta.setSaudeOcupacional(texto(d.getSaudeOcupacional()));
        conta.setTipoConsulta(texto(d.getTipoConsulta()));
        conta.setDataabertura(data);
        conta.setCompetencia(data.substring(0, 7));
        conta.setObservacao(corta(d.getObservacao(), 700));
        conta.setValorTotal(d.getValor());
        conta.setAtualizadoPor(usuario);
        conta.setIdtissplano(d.getIdtissplano());
        conta.setPlano(nomeDoPlano(op, d.getIdtissplano()));
        if (conta.getIdtissconta() == 0) conta.persist();
        atribuirNumeroGuia(op, conta);

        if (item == null) {
            item = new TissContaItem();
            item.setIdtissconta(conta.getIdtissconta());
            item.setOrigem("GUIA_CONSULTA");
        }
        item.setTipoItem("PROCEDIMENTO");
        item.setTabela(vazio(d.getTabela()) ? op.getTabelaPadrao() : d.getTabela().trim());
        item.setCodigo(corta(d.getCodigoProcedimento(), 30));
        item.setDescricao(corta(vazio(d.getDescricaoProcedimento()) ? "Consulta" : d.getDescricaoProcedimento(), 250));
        item.setQuantidade(BigDecimal.ONE);
        item.setValorUnitario(d.getValor());
        item.setValorTotal(d.getValor());
        item.setDataExecucao(data);
        item.setExecutante(corta(d.getExecutante(), 80));
        item.setConselho(corta((texto(d.getConselho()).toUpperCase() + " " + somenteDigitos(d.getNumeroConselho())).trim(), 20));
        item.setUfConselho(texto(d.getUfConselho()).toUpperCase());
        item.setCbo(corta(d.getCbo(), 20));
        item.setNumeroautorizacao(conta.getNumeroautorizacao());
        if (item.getIdtisscontaitem() == 0) item.persist();

        conta.setStatus("VALIDADA");
        List<String> pend = TissXmlBuilder.pendencias(conta, List.of(item), op);
        if (!pend.isEmpty()) conta.setStatus("ABERTA");

        // Carteirinha fica no paciente para a proxima guia vir preenchida.
        List<String> avisos = new ArrayList<>();
        if (d.getIdpaciente() > 0 && !vazio(d.getNumerocarteira())) {
            PacienteConvenio cart = convenioService.guardarCarteira(d.getIdpaciente(), op, conta.getPlano(),
                    d.getNumerocarteira(), d.getValidadeCarteira(), null, usuario);
            avisos.addAll(TissConvenioService.avisosCarteira(cart, op, LocalDate.parse(data)));
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("conta", conta);
        r.put("item", item);
        r.put("pendencias", pend);
        r.put("avisos", avisos);
        return r;
    }

    /** Numeracao propria da operadora (campo 2): so para guia que ainda nao tem numero. */
    void atribuirNumeroGuia(TissOperadora op, TissConta conta) {
        if (op.getProximaGuia() == null || !vazio(conta.getNumeroGuiaPrestador())) return;
        conta.setNumeroGuiaPrestador(String.valueOf(op.getProximaGuia()));
        op.setProximaGuia(op.getProximaGuia() + 1);
    }

    private static String nomeDoPlano(TissOperadora op, Integer idtissplano) {
        if (idtissplano == null) return null;
        TissPlano p = TissPlano.findById(idtissplano);
        if (p == null || !p.getIdtissoperadora().equals(op.getIdtissoperadora())) {
            throw new IllegalArgumentException("Plano nao pertence a esta operadora");
        }
        return p.getNome();
    }

    public Map<String, Object> buscarGuiaConsulta(String unidade, int id) {
        TissConta conta = contaRepository.findById((long) id);
        if (conta == null || !unidade.equals(conta.getUnidade()) || !conta.isGuiaConsulta()) {
            throw new IllegalArgumentException("Guia de consulta nao encontrada nesta unidade");
        }
        List<TissContaItem> itens = itemRepository.listarPorConta(id);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("conta", conta);
        r.put("item", itens.isEmpty() ? null : itens.get(0));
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
        int guias = 0, glosas = 0, ignoradas = 0, cobrancasBaixadas = 0;
        BigDecimal totalGlosado = BigDecimal.ZERO, totalLiberado = BigDecimal.ZERO;
        Map<Integer, BigDecimal[]> porConta = new LinkedHashMap<>();
        for (LinhaRetorno l : linhas) {
            // Numeracao propria (V282) primeiro; senao o numero e o id da conta.
            TissConta conta = vazio(l.numeroGuiaPrestador()) ? null
                    : TissConta.<TissConta>find("unidade = ?1 and numeroGuiaPrestador = ?2", unidade,
                            l.numeroGuiaPrestador().trim()).firstResult();
            if (conta == null) {
                Integer idConta = inteiro(l.numeroGuiaPrestador());
                conta = idConta == null ? null : contaRepository.findById((long) idConta);
            }
            Integer id = conta == null ? null : conta.getIdtissconta();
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
            // Cobranca do consultorio (se a guia veio de la): codigos das glosas viram o motivo.
            String motivo = TissGlosa.<TissGlosa>list("idtissconta = ?1 order by idtissglosa", e.getKey()).stream()
                    .map(TissGlosa::getCodigoGlosa).filter(c -> !vazio(c)).distinct()
                    .collect(java.util.stream.Collectors.joining(", "));
            if (financeiroConsultorioService.aplicarRetornoTiss(unidade, e.getKey(), e.getValue()[1], e.getValue()[0],
                    vazio(motivo) ? null : "Glosa TISS: " + motivo, usuario)) {
                cobrancasBaixadas++;
            }
            totalGlosado = totalGlosado.add(e.getValue()[0]);
            totalLiberado = totalLiberado.add(e.getValue()[1]);
            guias++;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("guias", guias);
        r.put("glosas", glosas);
        r.put("linhasIgnoradas", ignoradas);
        r.put("cobrancasConsultorioBaixadas", cobrancasBaixadas);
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

    private static String texto(String s) {
        return s == null ? "" : s.trim();
    }

    private static String corta(String s, int max) {
        String t = texto(s);
        return t.length() <= max ? t : t.substring(0, max);
    }
}
