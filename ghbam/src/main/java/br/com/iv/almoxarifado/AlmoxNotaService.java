package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Nota fiscal eletronica: le o XML, sugere a que item do estoque corresponde cada produto e recebe
 * tudo de uma vez pelo mesmo caminho do recebimento de compra (conferencia, empenho, termo e estorno valem igual).
 */
@ApplicationScoped
public class AlmoxNotaService {

    /** Prefixo que a tela reconhece para pedir o motivo e seguir. */
    static final String DIFERENTE = "PEDIDO: ";

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxGestaoService gestao;

    @Inject
    AlmoxRecebimentoService recebimentos;

    @Inject
    AlmoxEmpenhoService empenhos;

    @Inject
    AlmoxCodigoService codigos;

    @Inject
    AlmoxUnidades unidades;

    @Inject
    AlmoxAuditoria auditoria;

    /** Le a nota e devolve as sugestoes; nao grava nada. */
    public Map<String, Object> ler(String unidade, Map<String, Object> p) {
        AlmoxNfe.Nota n = AlmoxNfe.ler(arquivo(p));
        recusarRepetida(unidade, n.chave());
        List<String> avisos = new ArrayList<>(n.avisos());
        String nosso = unidades.cnpj(unidade);
        if (nosso != null && !n.cnpjDestino().isEmpty() && !nosso.equals(n.cnpjDestino())) {
            avisos.add("A nota foi emitida para " + n.destino() + " (CNPJ " + n.cnpjDestino() + "), diferente do CNPJ desta unidade.");
        }
        AlmoxFornecedor f = fornecedor(unidade, n);
        List<AlmoxItem> ativos = AlmoxItem.<AlmoxItem>find("unidade = ?1 and ativo = true", unidade).list();
        Map<Long, AlmoxItem> porId = new HashMap<>();
        ativos.forEach(i -> porId.put(i.iditem, i));
        List<Map<String, Object>> itens = new ArrayList<>();
        for (AlmoxNfe.Item i : n.itens()) {
            AlmoxItem item = null;
            BigDecimal fator = null;
            AlmoxFornecedorItem antes = aprendido(unidade, n.cnpj(), i.codigo());
            AlmoxItemCodigo barras = i.ean() == null ? null : codigos.buscar(unidade, i.ean());
            if (antes != null && porId.containsKey(antes.iditem)) {
                item = porId.get(antes.iditem);
                fator = antes.fator;
            } else if (barras != null && porId.containsKey(barras.iditem)) {
                item = porId.get(barras.iditem);
                fator = barras.fator;
            } else {
                String nome = nomeLimpo(i.descricao());
                item = ativos.stream().filter(x -> x.descricao.equals(nome)).findFirst().orElse(null);
            }
            boolean certo = fator != null;
            if (fator == null) fator = fatorSugerido(i, item);
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("numero", i.numero());
            l.put("codigo", i.codigo());
            l.put("ean", i.ean());
            l.put("descricao", i.descricao());
            l.put("unidade", i.unidade());
            l.put("quantidade", i.quantidade());
            l.put("valor", i.valor());
            l.put("iditem", item == null ? null : item.iditem);
            l.put("fator", fator);
            // A tela pede para conferir a conversao quando ela ainda nao foi confirmada em outra nota.
            l.put("conhecido", certo);
            l.put("partes", i.lotes());
            itens.add(l);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("chave", n.chave());
        r.put("numero", n.numero());
        r.put("serie", n.serie());
        r.put("emissao", n.emissao());
        r.put("cnpj", n.cnpj());
        r.put("emitente", n.emitente());
        r.put("destino", n.destino());
        r.put("valor", n.valor());
        r.put("idfornecedor", f == null ? null : f.idfornecedor);
        r.put("avisos", avisos);
        r.put("itens", itens);
        return r;
    }

    /** Grava a nota: casa com o pedido de compra escolhido ou cria um, e recebe (direto ou para conferir). */
    @Transactional
    public Map<String, Object> importar(String unidade, Map<String, Object> p, String usuario) {
        byte[] arquivo = arquivo(p);
        AlmoxNfe.Nota n = AlmoxNfe.ler(arquivo);
        boolean comPedido = AlmoxService.textoOuNulo(p, "idcompra") != null;
        // Mesma ordem de travas do recebimento: compra, empenho, itens.
        AlmoxCompra compra = comPedido ? gestao.compraTravada(unidade, AlmoxService.longo(p, "idcompra")) : null;
        if (compra != null && !AlmoxRules.compraRecebivel(compra.status)) {
            throw new IllegalStateException("Pedido " + compra.status.toLowerCase() + " nao pode ser recebido.");
        }
        boolean comEmpenho = !comPedido && AlmoxService.textoOuNulo(p, "idempenho") != null;
        AlmoxEmpenho empenho = compra != null && compra.idempenho != null ? empenhos.travado(unidade, compra.idempenho)
                : comEmpenho ? empenhos.travado(unidade, AlmoxService.longo(p, "idempenho")) : null;
        recusarRepetida(unidade, n.chave());
        AlmoxNota nota = gravar(unidade, n, arquivo, usuario);
        AlmoxFornecedor f = fornecedor(unidade, n);
        if (f == null) f = cadastrarFornecedor(unidade, n, usuario);

        List<Linha> linhas = linhas(unidade, n, p, usuario);
        if (compra == null) {
            compra = criarCompra(unidade, n, f, linhas, usuario);
            if (comEmpenho) empenhos.vincular(unidade, compra.idcompra, p, usuario);
        } else {
            BigDecimal antes = empenho == null ? null : empenhos.saldo(empenho).disponivel();
            ajustarPedido(compra, f, linhas, p, usuario);
            if (empenho != null) empenhos.conferirSaldo(empenho, antes, p, usuario);
        }
        Map<String, Object> entrega = new HashMap<>();
        entrega.put("provisorio", AlmoxService.texto(p, "provisorio"));
        entrega.put("motivoEmpenho", AlmoxService.texto(p, "motivoEmpenho"));
        entrega.put("notaFiscal", n.numero() + (n.serie() == null ? "" : "/" + n.serie()));
        entrega.put("itens", distribuir(compra, linhas));
        Map<String, Object> r = recebimentos.receber(unidade, compra.idcompra, entrega, usuario);
        nota.idrecebimento = AlmoxRecebimento.<AlmoxRecebimento>find("idcompra = ?1 order by idrecebimento desc", compra.idcompra).firstResult().idrecebimento;
        aprender(unidade, n, linhas, usuario);
        auditoria.registrar(unidade, usuario, "importou a nota fiscal " + n.numero() + " de " + f.nome + " (chave " + n.chave() + ", R$ " + n.valor()
                + ") no pedido de compra n " + compra.idcompra + (n.avisos().isEmpty() ? "" : ". Avisos: " + String.join(" ", n.avisos())));
        // O recebimento ja esta ligado a nota: devolve com ela.
        return r == null ? null : gestao.detalharCompra(compra);
    }

    public Map<String, Object> baixar(String unidade, Long idrecebimento) {
        AlmoxNota n = AlmoxNota.<AlmoxNota>find("idrecebimento = ?1 and unidade = ?2", idrecebimento, unidade).firstResult();
        if (n == null) throw new NotFoundException("Esse recebimento nao tem XML guardado.");
        return Map.of("nome", "NFe" + n.chave + ".xml", "arquivo", Base64.getEncoder().encodeToString(n.arquivo));
    }

    /** Parte de um produto da nota ja na unidade do nosso estoque. */
    private record Parte(String lote, String validade, BigDecimal quantidade) { }

    private record Linha(AlmoxNfe.Item daNota, AlmoxItem item, BigDecimal fator, BigDecimal quantidade, BigDecimal custo, List<Parte> partes) { }

    private List<Linha> linhas(String unidade, AlmoxNfe.Nota n, Map<String, Object> p, String usuario) {
        Map<Long, Map<String, Object>> escolhas = AlmoxRecebimentoService.linhas(p, "numero");
        List<Long> existentes = new ArrayList<>();
        for (AlmoxNfe.Item i : n.itens()) {
            Map<String, Object> e = escolhas.get((long) i.numero());
            String escolhido = AlmoxService.textoOuNulo(e, "iditem");
            if (escolhido == null) throw new IllegalArgumentException("Diga qual item do estoque e " + i.descricao() + ".");
            if (!"NOVO".equals(escolhido) && !"IGNORAR".equals(escolhido)) existentes.add(AlmoxService.longo(e, "iditem"));
        }
        // Trava antes de qualquer outra leitura dos itens, para o saldo lido ja ser o definitivo.
        Map<Long, AlmoxItem> travados = almox.travarItens(unidade, existentes);
        Map<String, AlmoxItem> novos = new HashMap<>();
        List<Linha> r = new ArrayList<>();
        for (AlmoxNfe.Item i : n.itens()) {
            Map<String, Object> e = escolhas.get((long) i.numero());
            String escolhido = AlmoxService.textoOuNulo(e, "iditem");
            if ("IGNORAR".equals(escolhido)) continue;
            AlmoxItem item;
            if ("NOVO".equals(escolhido)) {
                Map<String, Object> cadastro = new HashMap<>();
                String nome = nomeLimpo(AlmoxService.textoOuNulo(e, "descricao") == null ? i.descricao() : AlmoxService.texto(e, "descricao"));
                cadastro.put("descricao", nome);
                cadastro.put("unidadeMedida", AlmoxService.texto(e, "unidadeMedida"));
                cadastro.put("grupo", AlmoxService.texto(e, "grupo"));
                // Dois produtos iguais na mesma nota viram um cadastro so.
                item = novos.computeIfAbsent(nome, k -> almox.salvarItem(unidade, null, cadastro, usuario));
            } else {
                item = travados.get(AlmoxService.longo(e, "iditem"));
                if (item == null) throw new NotFoundException("Item nao encontrado nesta unidade.");
                if (!Boolean.TRUE.equals(item.ativo)) throw new IllegalStateException(item.descricao + " esta excluido do estoque.");
            }
            BigDecimal fator = AlmoxService.positivo(AlmoxService.decimal(e, "fator"), "Conversao de " + i.descricao());
            BigDecimal total = i.quantidade().multiply(fator).setScale(3, RoundingMode.HALF_UP);
            if (total.signum() <= 0) throw new IllegalArgumentException("A quantidade de " + i.descricao() + " ficou zerada: confira a conversao.");
            List<?> informadas = e.get("partes") instanceof List<?> l ? l : List.of();
            List<Parte> partes = new ArrayList<>();
            BigDecimal falta = total;
            for (int k = 0; k < i.lotes().size(); k++) {
                AlmoxNfe.Lote lote = i.lotes().get(k);
                boolean ultima = k == i.lotes().size() - 1;
                BigDecimal q = ultima ? falta : lote.quantidade().multiply(fator).setScale(3, RoundingMode.HALF_UP);
                falta = falta.subtract(q);
                // Lote e validade da embalagem valem mais que os da nota; a quantidade e sempre a da nota.
                @SuppressWarnings("unchecked")
                Map<String, Object> digitada = k < informadas.size() && informadas.get(k) instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
                partes.add(new Parte(digitada == null ? lote.lote() : AlmoxService.texto(digitada, "lote"),
                        digitada == null ? Objects.toString(lote.validade(), null) : AlmoxService.texto(digitada, "validade"), q));
            }
            r.add(new Linha(i, item, fator, total, i.valor().divide(total, 4, RoundingMode.HALF_UP), partes));
        }
        if (r.isEmpty()) throw new IllegalArgumentException("Nenhum produto da nota entra no almoxarifado.");
        return r;
    }

    private AlmoxCompra criarCompra(String unidade, AlmoxNfe.Nota n, AlmoxFornecedor f, List<Linha> linhas, String usuario) {
        AlmoxCompra c = gestao.novaCompra(unidade, Map.of("idfornecedor", f.idfornecedor, "observacao", "Criado pela nota fiscal " + n.numero()), usuario);
        Map<AlmoxItem, BigDecimal> quantidade = new LinkedHashMap<>();
        Map<AlmoxItem, BigDecimal> valor = new HashMap<>();
        for (Linha l : linhas) {
            quantidade.merge(l.item, l.quantidade, BigDecimal::add);
            valor.merge(l.item, l.daNota.valor(), BigDecimal::add);
        }
        quantidade.forEach((item, q) -> gestao.incluirItem(c, item, q, valor.get(item).divide(q, 4, RoundingMode.HALF_UP)));
        return c;
    }

    /** O que a nota traz alem do pedido: avisa e, com motivo, aumenta o pedido para caber. */
    private void ajustarPedido(AlmoxCompra c, AlmoxFornecedor f, List<Linha> linhas, Map<String, Object> p, String usuario) {
        List<AlmoxCompraItem> itens = gestao.itensDaCompra(c.idcompra);
        Map<Long, BigDecimal> falta = recebimentos.faltas(c.idcompra, itens);
        Map<AlmoxItem, BigDecimal> veio = new LinkedHashMap<>();
        linhas.forEach(l -> veio.merge(l.item, l.quantidade, BigDecimal::add));
        List<String> diferencas = new ArrayList<>();
        Map<AlmoxItem, BigDecimal> sobra = new LinkedHashMap<>();
        if (c.idfornecedor != null && !c.idfornecedor.equals(f.idfornecedor)) {
            diferencas.add("a nota e de " + f.nome + " e o pedido e de outro fornecedor");
        }
        veio.forEach((item, q) -> {
            BigDecimal cabe = itens.stream().filter(i -> i.iditem.equals(item.iditem)).map(i -> falta.get(i.idcompraitem)).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (q.compareTo(cabe) <= 0) return;
            sobra.put(item, q.subtract(cabe));
            diferencas.add(item.descricao + ": vieram " + numero(q) + " e o pedido espera " + numero(cabe));
        });
        if (c.idfornecedor == null) c.idfornecedor = f.idfornecedor;
        if (diferencas.isEmpty()) return;
        String motivo = AlmoxService.textoOuNulo(p, "motivoPedido");
        if (motivo == null) throw new IllegalStateException(DIFERENTE + String.join("; ", diferencas) + ".");
        sobra.forEach((item, q) -> {
            AlmoxCompraItem ci = itens.stream().filter(i -> i.iditem.equals(item.iditem)).findFirst().orElse(null);
            if (ci == null) {
                BigDecimal custo = linhas.stream().filter(l -> l.item == item).findFirst().orElseThrow().custo;
                gestao.incluirItem(c, item, q, custo);
            } else {
                ci.quantidade = ci.quantidade.add(q);
            }
        });
        auditoria.registrar(c.unidade, usuario, "recebeu nota diferente do pedido de compra n " + c.idcompra + " (" + String.join("; ", diferencas) + "): " + motivo);
    }

    /** Linhas do recebimento: cada lote da nota na linha do pedido que ainda espera o item. */
    private List<Map<String, Object>> distribuir(AlmoxCompra c, List<Linha> linhas) {
        List<AlmoxCompraItem> itens = gestao.itensDaCompra(c.idcompra);
        Map<Long, BigDecimal> falta = recebimentos.faltas(c.idcompra, itens);
        List<Map<String, Object>> r = new ArrayList<>();
        for (Linha l : linhas) {
            for (Parte parte : l.partes) {
                BigDecimal resta = parte.quantidade;
                for (AlmoxCompraItem ci : itens) {
                    if (!ci.iditem.equals(l.item.iditem)) continue;
                    BigDecimal q = resta.min(falta.get(ci.idcompraitem));
                    if (q.signum() <= 0) continue;
                    falta.merge(ci.idcompraitem, q.negate(), BigDecimal::add);
                    resta = resta.subtract(q);
                    Map<String, Object> e = new HashMap<>();
                    e.put("idcompraitem", ci.idcompraitem);
                    e.put("quantidadeRecebida", q);
                    e.put("custoUnitario", l.custo);
                    e.put("lote", parte.lote);
                    e.put("validade", parte.validade);
                    r.add(e);
                }
            }
        }
        return r;
    }

    /** Guarda a escolha para a proxima nota do mesmo fornecedor e o codigo de barras da embalagem. */
    private void aprender(String unidade, AlmoxNfe.Nota n, List<Linha> linhas, String usuario) {
        for (Linha l : linhas) {
            if (l.daNota.codigo() != null && !n.cnpj().isEmpty()) {
                AlmoxFornecedorItem a = aprendido(unidade, n.cnpj(), l.daNota.codigo());
                boolean novo = a == null;
                if (novo) a = new AlmoxFornecedorItem();
                a.unidade = unidade;
                a.cnpj = n.cnpj();
                a.codigo = l.daNota.codigo();
                a.iditem = l.item.iditem;
                a.fator = l.fator;
                if (novo) a.persist();
            }
            if (l.daNota.ean() != null && codigos.buscar(unidade, l.daNota.ean()) == null) codigos.gravar(l.item, l.daNota.ean(), l.fator, usuario);
        }
    }

    private static AlmoxFornecedorItem aprendido(String unidade, String cnpj, String codigo) {
        return codigo == null ? null
                : AlmoxFornecedorItem.<AlmoxFornecedorItem>find("unidade = ?1 and cnpj = ?2 and codigo = ?3", unidade, cnpj, codigo).firstResult();
    }

    /** Caixa com 100 unidades tributadas em UN, e o nosso item em UN: cada caixa vale 100. */
    private static BigDecimal fatorSugerido(AlmoxNfe.Item i, AlmoxItem item) {
        String nossa = item == null ? null : AlmoxRules.normalizar(item.unidadeMedida);
        if (item == null || nossa.equals(AlmoxRules.normalizar(i.unidade())) || !nossa.equals(AlmoxRules.normalizar(i.unidadeTributavel()))
                || i.quantidadeTributavel().signum() <= 0) return BigDecimal.ONE;
        return i.quantidadeTributavel().divide(i.quantidade(), 3, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static AlmoxFornecedor fornecedor(String unidade, AlmoxNfe.Nota n) {
        AlmoxFornecedor f = n.cnpj().isEmpty() ? null
                : AlmoxFornecedor.<AlmoxFornecedor>find("unidade = ?1 and cnpj = ?2 order by ativo desc, idfornecedor", unidade, n.cnpj()).firstResult();
        // Cadastro antigo sem CNPJ: reconhece pelo nome.
        return f != null ? f : AlmoxFornecedor.<AlmoxFornecedor>find("unidade = ?1 and nome = ?2 and cnpj is null", unidade, nomeLimpo(n.emitente())).firstResult();
    }

    private AlmoxFornecedor cadastrarFornecedor(String unidade, AlmoxNfe.Nota n, String usuario) {
        String nome = nomeLimpo(n.emitente());
        // Filial com a mesma razao social e outro CNPJ.
        if (AlmoxFornecedor.count("unidade = ?1 and nome = ?2", unidade, nome) > 0) {
            String sufixo = " (" + n.cnpj() + ")";
            nome = nome.substring(0, Math.min(nome.length(), 160 - sufixo.length())) + sufixo;
        }
        Map<String, Object> p = new HashMap<>();
        p.put("nome", nome);
        // Produtor rural emite nota com CPF, que nao cabe no campo CNPJ.
        p.put("cnpj", AlmoxRules.cnpjValido(n.cnpj()) ? n.cnpj() : null);
        p.put("telefone", n.telefone());
        p.put("email", n.email());
        return gestao.salvarFornecedor(unidade, null, p, usuario);
    }

    private static AlmoxNota gravar(String unidade, AlmoxNfe.Nota n, byte[] arquivo, String usuario) {
        AlmoxNota nota = new AlmoxNota();
        nota.unidade = unidade;
        nota.chave = n.chave();
        nota.numero = n.numero();
        nota.serie = n.serie();
        nota.cnpj = n.cnpj();
        nota.emitente = n.emitente();
        nota.dataEmissao = n.emissao();
        nota.valor = n.valor();
        nota.arquivo = arquivo;
        nota.usuarioRegistro = usuario;
        try {
            nota.persist();
            AlmoxNota.getEntityManager().flush();
        } catch (PersistenceException e) {
            // Dois cliques ao mesmo tempo: o segundo para no indice unico da chave.
            throw new IllegalStateException("Essa nota acabou de ser lancada.");
        }
        return nota;
    }

    private static void recusarRepetida(String unidade, String chave) {
        AlmoxNota n = AlmoxNota.<AlmoxNota>find("unidade = ?1 and chave = ?2 and status = ?3", unidade, chave, AlmoxRules.NOTA_ATIVA).firstResult();
        if (n == null) return;
        AlmoxRecebimento r = n.idrecebimento == null ? null : AlmoxRecebimento.findById(n.idrecebimento);
        throw new IllegalStateException("Essa nota ja foi lancada" + (r == null ? "." : " no pedido de compra n " + r.idcompra + "."));
    }

    private static byte[] arquivo(Map<String, Object> p) {
        String v = AlmoxService.textoOuNulo(p, "arquivo");
        if (v == null) throw new IllegalArgumentException("Escolha o arquivo XML da nota.");
        try {
            return Base64.getDecoder().decode(v);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Arquivo invalido.");
        }
    }

    private static String nomeLimpo(String v) {
        String n = v == null ? "" : v.trim().replaceAll("\\s+", " ").toUpperCase();
        return n.length() <= 160 ? n : n.substring(0, 160).trim();
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
