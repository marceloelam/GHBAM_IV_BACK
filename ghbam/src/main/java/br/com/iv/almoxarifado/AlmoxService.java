package br.com.iv.almoxarifado;

import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Almoxarifado geral por unidade: itens, entradas, pedidos dos setores, ajustes e relatorios. */
@ApplicationScoped
public class AlmoxService {

    @Inject
    AlmoxAuditoria auditoria;

    @Inject
    AlmoxLoteService lotes;

    @Inject
    Event<PedidoMovimentado> movimentado;

    // ---- Itens ----

    public List<AlmoxItem> listarItens(String unidade, boolean apenasAtivos) {
        List<AlmoxItem> itens = apenasAtivos
                ? AlmoxItem.<AlmoxItem>find("unidade = ?1 and ativo = true order by descricao", unidade).list()
                : AlmoxItem.<AlmoxItem>find("unidade = ?1 order by ativo desc, descricao", unidade).list();
        preencherLotes(itens);
        Map<Long, BigDecimal> emPedido = emPedidoPorItem(unidade);
        itens.forEach(i -> i.emPedido = emPedido.getOrDefault(i.iditem, BigDecimal.ZERO));
        return itens;
    }

    /** iditem -> quantidade comprada que ainda nao chegou (pedidos de compra que aceitam recebimento). */
    Map<Long, BigDecimal> emPedidoPorItem(String unidade) {
        Map<Long, BigDecimal> r = new HashMap<>();
        AlmoxCompra.getEntityManager().createQuery(
                "select ci.iditem, sum(ci.quantidade - coalesce(ci.quantidadeRecebida, 0)) from AlmoxCompraItem ci, AlmoxCompra c "
                        + "where c.idcompra = ci.idcompra and c.unidade = :unidade and c.status in :status group by ci.iditem", Object[].class)
                .setParameter("unidade", unidade).setParameter("status", AlmoxRules.COMPRAS_RECEBIVEIS)
                .getResultList().forEach(l -> r.put((Long) l[0], (BigDecimal) l[1]));
        return r;
    }

    /** Itens ativos com minimo definido, travados: duas geracoes de compra simultaneas ficam em fila. */
    List<AlmoxItem> itensComMinimoTravados(String unidade) {
        return AlmoxItem.<AlmoxItem>find("unidade = ?1 and ativo = true and estoqueMinimo > 0 order by iditem", unidade)
                .withLock(LockModeType.PESSIMISTIC_WRITE).list();
    }

    /** Validade mais proxima e quanto do saldo esta vencido, bloqueado ou pode ser entregue. */
    void preencherLotes(List<AlmoxItem> itens) {
        LocalDate hoje = LocalDate.now();
        itens.forEach(i -> i.disponivel = i.saldo == null ? BigDecimal.ZERO : i.saldo);
        Map<Long, AlmoxItem> porId = itens.stream().filter(i -> i.saldo != null && i.saldo.signum() > 0)
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
        for (AlmoxLote l : lotes.comSaldo(new ArrayList<>(porId.keySet()))) {
            AlmoxItem item = porId.get(l.iditem);
            if (l.bloqueio != null) item.saldoBloqueado = (item.saldoBloqueado == null ? BigDecimal.ZERO : item.saldoBloqueado).add(l.saldo);
            if (l.bloqueio != null || AlmoxRules.vencido(l.validade, hoje)) item.disponivel = item.disponivel.subtract(l.saldo).max(BigDecimal.ZERO);
            if (l.validade == null) continue;
            if (item.proximaValidade == null || l.validade.isBefore(item.proximaValidade)) item.proximaValidade = l.validade;
            if (AlmoxRules.vencido(l.validade, hoje)) {
                item.saldoVencido = (item.saldoVencido == null ? BigDecimal.ZERO : item.saldoVencido).add(l.saldo);
            }
        }
    }

    public List<AlmoxItem> abaixoDoMinimo(String unidade) {
        return listarItens(unidade, true).stream()
                .filter(i -> AlmoxRules.abaixoDoMinimo(i.disponivel, i.estoqueMinimo)).toList();
    }

    @Transactional
    public AlmoxItem salvarItem(String unidade, Long iditem, Map<String, Object> payload, String usuario) {
        String descricao = texto(payload, "descricao");
        if (vazio(descricao)) {
            throw new IllegalArgumentException("Informe a descricao do item.");
        }
        String desc = descricao.trim().toUpperCase();
        // Travado: alterar o cadastro durante uma entrega nao devolve o saldo antigo ao banco.
        AlmoxItem item = iditem == null ? new AlmoxItem() : itemTravado(unidade, iditem);
        long repetido = iditem == null
                ? AlmoxItem.count("unidade = ?1 and descricao = ?2", unidade, desc)
                : AlmoxItem.count("unidade = ?1 and descricao = ?2 and iditem <> ?3", unidade, desc, iditem);
        if (repetido > 0) {
            throw new IllegalStateException("Ja existe um item com essa descricao nesta unidade.");
        }
        // Retrato antes da alteracao, para o log mostrar "antes -> depois".
        String[] antes = {item.descricao, item.codigo, item.unidadeMedida, item.grupo,
                item.estoqueMinimo == null ? null : item.estoqueMinimo.stripTrailingZeros().toPlainString(),
                item.estoqueMaximo == null ? null : item.estoqueMaximo.stripTrailingZeros().toPlainString()};
        Boolean ativoAntes = item.ativo;
        item.unidade = unidade;
        item.descricao = desc;
        item.codigo = vazio(texto(payload, "codigo")) ? null : texto(payload, "codigo").trim().toUpperCase();
        item.unidadeMedida = vazio(texto(payload, "unidadeMedida")) ? "UN" : texto(payload, "unidadeMedida").trim().toUpperCase();
        item.grupo = AlmoxRules.grupo(texto(payload, "grupo"));
        item.estoqueMinimo = naoNegativo(decimal(payload, "estoqueMinimo"), "Estoque minimo");
        BigDecimal maximo = decimal(payload, "estoqueMaximo");
        item.estoqueMaximo = maximo == null ? null : naoNegativo(maximo, "Estoque maximo");
        if (item.estoqueMaximo != null && item.estoqueMaximo.signum() > 0 && item.estoqueMaximo.compareTo(item.estoqueMinimo) < 0) {
            throw new IllegalArgumentException("Estoque maximo nao pode ser menor que o minimo.");
        }
        if (payload != null && payload.containsKey("ativo")) {
            item.ativo = !"false".equalsIgnoreCase(texto(payload, "ativo"));
            if (iditem != null && Boolean.FALSE.equals(item.ativo) && !Boolean.FALSE.equals(ativoAntes)
                    && item.saldo != null && item.saldo.signum() > 0) {
                throw new IllegalStateException(item.descricao + " ainda tem " + item.saldo.stripTrailingZeros().toPlainString()
                        + " " + item.unidadeMedida + " em estoque. Zere o saldo em Movimentacoes antes de excluir.");
            }
        }
        if (iditem == null) {
            item.usuarioRegistro = usuario;
            item.persist();
            auditoria.registrar(unidade, usuario, "cadastrou o item " + item.descricao + " (" + item.unidadeMedida + ", grupo " + item.grupo
                    + ", minimo " + item.estoqueMinimo.stripTrailingZeros().toPlainString() + ")");
        } else {
            item.dataAtualizacao = LocalDateTime.now();
            item.usuarioAtualizacao = usuario;
            if (!java.util.Objects.equals(ativoAntes, item.ativo)) {
                auditoria.registrar(unidade, usuario, (Boolean.FALSE.equals(item.ativo) ? "excluiu" : "reativou") + " o item " + item.descricao);
            }
            AlmoxAuditoria.Diferencas d = new AlmoxAuditoria.Diferencas()
                    .campo("descricao", antes[0], item.descricao)
                    .campo("codigo", antes[1], item.codigo)
                    .campo("unidade de medida", antes[2], item.unidadeMedida)
                    .campo("grupo", antes[3], item.grupo)
                    .campo("estoque minimo", antes[4], item.estoqueMinimo)
                    .campo("estoque maximo", antes[5], item.estoqueMaximo);
            if (!d.vazio()) auditoria.registrar(unidade, usuario, "alterou o item " + item.descricao + ": " + d);
        }
        return item;
    }

    // ---- Entrada e ajuste ----

    @Transactional
    public AlmoxItem entrada(String unidade, Map<String, Object> payload, String usuario) {
        return entrada(unidade, payload, null, usuario);
    }

    /** Entrada vinda de um recebimento de compra guarda a linha dele, para o estorno desfazer os dois. */
    AlmoxItem entrada(String unidade, Map<String, Object> payload, Long idrecebimentoitem, String usuario) {
        AlmoxItem item = itemTravado(unidade, longo(payload, "iditem"));
        BigDecimal qtd = positivo(decimal(payload, "quantidade"), "Quantidade");
        BigDecimal custo = decimal(payload, "custoUnitario");
        if (custo != null && custo.signum() < 0) {
            throw new IllegalArgumentException("Custo unitario nao pode ser negativo.");
        }
        LocalDate validade = data(payload, "validade");
        if (validade != null && validade.isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("Material vencido nao entra no estoque (validade " + validade + ").");
        }
        AlmoxLote lote = lotes.creditar(item, texto(payload, "lote"), validade, qtd);
        item.custoMedio = AlmoxRules.custoMedio(item.saldo, item.custoMedio, qtd, custo);
        item.saldo = item.saldo.add(qtd);
        item.dataAtualizacao = LocalDateTime.now();
        item.usuarioAtualizacao = usuario;

        AlmoxMovimentacao m = mov(item, AlmoxRules.MOV_ENTRADA, qtd, custo == null ? item.custoMedio : custo, usuario);
        m.documento = textoOuNulo(payload, "documento");
        m.fornecedor = textoOuNulo(payload, "fornecedor");
        m.idrecebimentoitem = idrecebimentoitem;
        comLote(m, lote);
        m.persist();
        auditoria.registrar(unidade, usuario, "deu entrada de " + qtd.stripTrailingZeros().toPlainString() + " " + item.unidadeMedida + " de " + item.descricao
                + (m.documento == null ? "" : ", documento " + m.documento)
                + (m.fornecedor == null ? "" : ", fornecedor " + m.fornecedor)
                + (m.lote == null ? "" : ", lote " + m.lote)
                + (validade == null ? "" : ", validade " + validade)
                + "; saldo agora " + item.saldo.stripTrailingZeros().toPlainString());
        return item;
    }

    /**
     * Ajuste de inventario: informa o saldo contado; a diferenca vira movimentacao com justificativa.
     * Com idlote, a contagem e so daquele lote; sem idlote, e do item todo.
     */
    @Transactional
    public AlmoxItem ajustar(String unidade, Map<String, Object> payload, String usuario) {
        AlmoxItem item = itemTravado(unidade, longo(payload, "iditem"));
        BigDecimal contado = naoNegativo(decimal(payload, "saldoContado"), "Saldo contado");
        String justificativa = texto(payload, "justificativa");
        if (vazio(justificativa)) {
            throw new IllegalArgumentException("Informe a justificativa do ajuste (inventario, perda, avaria...).");
        }
        AlmoxLote alvo = null;
        if (!vazio(texto(payload, "idlote"))) {
            Long idlote = longo(payload, "idlote");
            alvo = lotes.conciliados(item).stream().filter(l -> l.idlote.equals(idlote)).findFirst()
                    .orElseThrow(() -> new NotFoundException("Lote nao encontrado neste item."));
        }
        BigDecimal diferenca = contado.subtract(alvo == null ? item.saldo : alvo.saldo);
        if (diferenca.signum() == 0) {
            throw new IllegalStateException("O saldo contado e igual ao saldo do sistema.");
        }
        List<AlmoxLoteService.Baixa> partes;
        if (diferenca.signum() > 0) {
            partes = List.of(new AlmoxLoteService.Baixa(
                    lotes.creditar(item, alvo == null ? null : alvo.lote, alvo == null ? null : alvo.validade, diferenca), diferenca));
        } else {
            partes = lotes.debitar(item, diferenca.negate(), alvo == null ? null : Map.of(alvo.idlote, diferenca.negate()));
        }
        if (alvo != null) alvo.conferir = Boolean.FALSE;
        item.dataAtualizacao = LocalDateTime.now();
        item.usuarioAtualizacao = usuario;
        for (AlmoxLoteService.Baixa parte : partes) {
            BigDecimal q = diferenca.signum() > 0 ? parte.quantidade() : parte.quantidade().negate();
            item.saldo = item.saldo.add(q);
            AlmoxMovimentacao m = mov(item, AlmoxRules.MOV_AJUSTE, q, item.custoMedio, usuario);
            m.justificativa = justificativa.trim();
            comLote(m, parte.lote());
            m.persist();
        }
        auditoria.registrar(unidade, usuario, "ajustou o saldo de " + item.descricao + (alvo == null ? "" : " (" + alvo.rotulo() + ")") + " para " + contado.stripTrailingZeros().toPlainString()
                + " (diferenca " + diferenca.stripTrailingZeros().toPlainString() + "): " + justificativa.trim());
        return item;
    }

    public List<Map<String, Object>> movimentacoes(String unidade, Long iditem, LocalDate de, LocalDate ate) {
        // Sem periodo: as 300 mais recentes. Com periodo: tudo do intervalo (teto de 5000 linhas).
        StringBuilder q = new StringBuilder("unidade = :unidade");
        Map<String, Object> p = new HashMap<>();
        p.put("unidade", unidade);
        if (iditem != null) { q.append(" and iditem = :iditem"); p.put("iditem", iditem); }
        if (de != null) { q.append(" and dataMovimentacao >= :de"); p.put("de", de.atStartOfDay()); }
        if (ate != null) { q.append(" and dataMovimentacao < :ate"); p.put("ate", ate.plusDays(1).atStartOfDay()); }
        q.append(" order by dataMovimentacao desc");
        List<AlmoxMovimentacao> lista = AlmoxMovimentacao.<AlmoxMovimentacao>find(q.toString(), p)
                .page(0, de == null && ate == null ? 300 : 5000).list();
        Map<Long, AlmoxItem> itens = itensPorId(lista.stream().map(m -> m.iditem).toList());
        Map<Long, BigDecimal> estornado = AlmoxEstornoService.estornado(lista.stream().filter(m -> AlmoxRules.MOV_ENTRADA.equals(m.tipo)).map(m -> m.idmovimentacao).toList());
        List<Map<String, Object>> resposta = new ArrayList<>();
        for (AlmoxMovimentacao m : lista) {
            Map<String, Object> linha = new LinkedHashMap<>();
            linha.put("mov", m);
            AlmoxItem i = itens.get(m.iditem);
            linha.put("descricao", i == null ? "" : i.descricao);
            linha.put("unidadeMedida", i == null ? "" : i.unidadeMedida);
            linha.put("estornado", estornado.getOrDefault(m.idmovimentacao, BigDecimal.ZERO));
            resposta.add(linha);
        }
        return resposta;
    }

    // ---- Pedidos dos setores ----

    /** Qualquer usuario logado pede material para o seu setor. */
    @Transactional
    public Map<String, Object> criarRequisicao(String unidade, Map<String, Object> payload, AuthenticatedUser u) {
        String setor = setorValido(unidade, texto(payload, "setor"));
        Object bruto = payload == null ? null : payload.get("itens");
        if (!(bruto instanceof List<?> itens) || itens.isEmpty()) {
            throw new IllegalArgumentException("Inclua ao menos um item no pedido.");
        }
        AlmoxRequisicao req = new AlmoxRequisicao();
        req.unidade = unidade;
        req.setor = setor;
        req.status = AlmoxRules.REQ_ABERTA;
        req.observacao = textoOuNulo(payload, "observacao");
        req.matriculaSolicitante = u.matricula();
        req.nomeSolicitante = u.nome();
        req.persist();
        java.util.Set<Long> incluidos = new java.util.HashSet<>();
        for (Object o : itens) {
            if (!(o instanceof Map<?, ?> linha)) {
                throw new IllegalArgumentException("Item do pedido invalido.");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> l = (Map<String, Object>) linha;
            AlmoxItem item = itemDaUnidade(unidade, longo(l, "iditem"));
            if (!incluidos.add(item.iditem)) {
                throw new IllegalArgumentException(item.descricao + " aparece mais de uma vez no pedido; some as quantidades.");
            }
            if (!Boolean.TRUE.equals(item.ativo)) {
                throw new IllegalStateException(item.descricao + " esta inativo.");
            }
            AlmoxRequisicaoItem ri = new AlmoxRequisicaoItem();
            ri.idrequisicao = req.idrequisicao;
            ri.iditem = item.iditem;
            ri.quantidadeSolicitada = positivo(decimal(l, "quantidade"), "Quantidade de " + item.descricao);
            ri.persist();
        }
        auditoria.registrar(unidade, u.matricula(), "abriu o pedido de material n " + req.idrequisicao + " do setor " + setor
                + " com " + itens.size() + " item(ns)");
        return detalhar(req);
    }

    public List<Map<String, Object>> listarRequisicoes(String unidade, String status) {
        String s = AlmoxRules.normalizar(status);
        List<AlmoxRequisicao> lista = s.isEmpty()
                ? AlmoxRequisicao.<AlmoxRequisicao>find("unidade = ?1 order by dataSolicitacao desc", unidade).page(0, 200).list()
                : AlmoxRequisicao.<AlmoxRequisicao>find("unidade = ?1 and status = ?2 order by dataSolicitacao desc", unidade, s).page(0, 200).list();
        return lista.stream().map(this::detalhar).toList();
    }

    /**
     * Setores que pedem material: lista propria do almoxarifado (almox_setor), mantida
     * na gestao. Nao usa o Cadastrar Setores, que e assistencial e nao tem NIR, recepcao etc.
     */
    public List<String> setoresDaUnidade(String unidade) {
        return listarSetores(unidade).stream().map(s -> s.nome).toList();
    }

    public List<AlmoxSetor> listarSetores(String unidade) {
        return AlmoxSetor.<AlmoxSetor>find("unidade = ?1 order by nome", unidade).list();
    }

    @Transactional
    public AlmoxSetor incluirSetor(String unidade, Map<String, Object> payload, String usuario) {
        String nome = texto(payload, "nome");
        if (vazio(nome)) throw new IllegalArgumentException("Informe o nome do setor.");
        String n = nome.trim().replaceAll("\\s+", " ").toUpperCase();
        if (n.length() > 80) throw new IllegalArgumentException("Nome do setor muito longo.");
        if (AlmoxSetor.count("unidade = ?1 and nome = ?2", unidade, n) > 0) {
            throw new IllegalStateException("Setor " + n + " ja esta na lista.");
        }
        AlmoxSetor s = new AlmoxSetor();
        s.unidade = unidade;
        s.nome = n;
        s.usuarioRegistro = usuario;
        s.persist();
        auditoria.registrar(unidade, usuario, "incluiu o setor " + n + " na lista de setores que pedem material");
        return s;
    }

    /** Inclui os setores comuns que ainda faltam na lista da unidade. */
    @Transactional
    public List<AlmoxSetor> incluirSetoresComuns(String unidade, String usuario) {
        List<String> existentes = setoresDaUnidade(unidade);
        List<String> novos = new ArrayList<>();
        for (String nome : AlmoxRules.SETORES_COMUNS) {
            if (existentes.contains(nome)) continue;
            AlmoxSetor s = new AlmoxSetor();
            s.unidade = unidade;
            s.nome = nome;
            s.usuarioRegistro = usuario;
            s.persist();
            novos.add(nome);
        }
        if (!novos.isEmpty()) auditoria.registrar(unidade, usuario, "incluiu os setores comuns: " + String.join(", ", novos));
        return listarSetores(unidade);
    }

    /** Tira o setor da lista; os pedidos antigos dele continuam na gestao. */
    @Transactional
    public Map<String, Object> removerSetor(String unidade, Long idsetor, String usuario) {
        AlmoxSetor s = idsetor == null ? null
                : AlmoxSetor.<AlmoxSetor>find("idsetor = ?1 and unidade = ?2", idsetor, unidade).firstResult();
        if (s == null) throw new NotFoundException("Setor nao encontrado nesta unidade.");
        s.delete();
        auditoria.registrar(unidade, usuario, "removeu o setor " + s.nome + " da lista de setores que pedem material");
        return Map.of("removido", s.nome);
    }

    /**
     * Setor do pedido: precisa estar na lista de setores do almoxarifado. Unidade sem a
     * lista montada ainda aceita o nome digitado, para nao travar quem nao a cadastrou.
     */
    public String setorValido(String unidade, String setor) {
        String s = setor == null ? "" : setor.trim().toUpperCase();
        if (s.isEmpty()) throw new IllegalArgumentException("Informe o setor que esta pedindo.");
        List<String> cadastrados = setoresDaUnidade(unidade);
        if (!cadastrados.isEmpty() && !cadastrados.contains(s)) {
            throw new IllegalArgumentException("Setor " + s + " nao esta na lista de setores do almoxarifado.");
        }
        return s;
    }

    /** Pedidos de um setor (de qualquer solicitante); outros setores nao aparecem. */
    public List<Map<String, Object>> requisicoesDoSetor(String unidade, String setor, String matricula) {
        String s = setorValido(unidade, setor);
        return AlmoxRequisicao.<AlmoxRequisicao>find("unidade = ?1 and setor = ?2 order by dataSolicitacao desc", unidade, s)
                .page(0, 100).list().stream().map(req -> {
                    Map<String, Object> d = detalhar(req);
                    // So quem pediu pode cancelar; a tela usa isto para mostrar o botao.
                    d.put("meu", matricula != null && matricula.equals(req.matriculaSolicitante));
                    return d;
                }).toList();
    }

    /**
     * Atende o pedido item a item (quantidade entregue pode ser menor que a pedida).
     * Baixa o saldo dos lotes (o que vence antes sai antes, ou os que o almoxarife escolheu),
     * registra a saida para o setor e fecha o pedido. Material vencido pede confirmacao e motivo.
     */
    @Transactional
    public Map<String, Object> atender(String unidade, Long idrequisicao, Map<String, Object> payload, String usuario) {
        AlmoxRequisicao req = requisicaoTravada(unidade, idrequisicao);
        if (!AlmoxRules.REQ_ABERTA.equals(req.status)) {
            throw new IllegalStateException("Pedido ja esta " + req.status.toLowerCase() + ".");
        }
        Map<Long, BigDecimal> entregue = new HashMap<>();
        Map<Long, Map<Long, BigDecimal>> escolhas = new HashMap<>();
        boolean aceitaVencido = "true".equalsIgnoreCase(texto(payload, "confirmarVencido"));
        String motivoVencido = textoOuNulo(payload, "motivoVencido");
        if (aceitaVencido && motivoVencido == null) {
            throw new IllegalArgumentException("Informe por que o material vencido esta sendo entregue.");
        }
        Object bruto = payload == null ? null : payload.get("itens");
        if (bruto instanceof List<?> lista) {
            for (Object o : lista) {
                if (o instanceof Map<?, ?> linha) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> l = (Map<String, Object>) linha;
                    entregue.put(longo(l, "idrequisicaoitem"), naoNegativo(decimal(l, "quantidadeAtendida"), "Quantidade entregue"));
                    if (l.get("lotes") instanceof List<?> escolhidos) {
                        Map<Long, BigDecimal> porLote = new LinkedHashMap<>();
                        for (Object e : escolhidos) {
                            if (!(e instanceof Map<?, ?> el)) continue;
                            @SuppressWarnings("unchecked")
                            Map<String, Object> lote = (Map<String, Object>) el;
                            porLote.merge(longo(lote, "idlote"), naoNegativo(decimal(lote, "quantidade"), "Quantidade do lote"), BigDecimal::add);
                        }
                        escolhas.put(longo(l, "idrequisicaoitem"), porLote);
                    }
                }
            }
        }
        List<AlmoxRequisicaoItem> itens = AlmoxRequisicaoItem.<AlmoxRequisicaoItem>find("idrequisicao", idrequisicao).list();
        Map<Long, AlmoxItem> travados = travarItens(unidade, itens.stream().map(i -> i.iditem).toList());
        List<BigDecimal[]> resumo = new ArrayList<>();
        List<String> entregas = new ArrayList<>();
        for (AlmoxRequisicaoItem ri : itens) {
            BigDecimal qtd = entregue.getOrDefault(ri.idrequisicaoitem, BigDecimal.ZERO);
            if (qtd.compareTo(ri.quantidadeSolicitada) > 0) {
                throw new IllegalArgumentException("Entrega maior que o pedido em um dos itens.");
            }
            AlmoxItem item = travados.get(ri.iditem);
            if (item == null) throw new NotFoundException("Item nao encontrado nesta unidade.");
            if (qtd.compareTo(item.saldo) > 0) {
                throw new IllegalStateException("Saldo insuficiente de " + item.descricao + " (tem "
                        + item.saldo.stripTrailingZeros().toPlainString() + ").");
            }
            ri.quantidadeAtendida = qtd;
            resumo.add(new BigDecimal[] {ri.quantidadeSolicitada, qtd});
            if (qtd.signum() > 0) {
                item.dataAtualizacao = LocalDateTime.now();
                item.usuarioAtualizacao = usuario;
                List<String> deLotes = new ArrayList<>();
                for (AlmoxLoteService.Baixa b : lotes.debitar(item, qtd, escolhas.get(ri.idrequisicaoitem))) {
                    if (b.lote().bloqueio != null) {
                        throw new IllegalStateException("BLOQUEADO: " + item.descricao + " (" + b.lote().rotulo() + "): " + b.lote().bloqueio
                                + ". Entregue outro lote ou libere este na aba Lotes e validade.");
                    }
                    boolean vencido = AlmoxRules.vencido(b.lote().validade, LocalDate.now());
                    if (vencido && !aceitaVencido) {
                        throw new IllegalStateException("VENCIDO: " + item.descricao + " (" + b.lote().rotulo()
                                + "). O certo e dar baixa por vencimento na aba Lotes e validade e entregar material dentro da validade.");
                    }
                    item.saldo = item.saldo.subtract(b.quantidade());
                    AlmoxMovimentacao m = mov(item, AlmoxRules.MOV_SAIDA, b.quantidade().negate(), item.custoMedio, usuario);
                    m.setor = req.setor;
                    m.idrequisicao = req.idrequisicao;
                    comLote(m, b.lote());
                    if (vencido) {
                        m.motivo = "VENCIDO";
                        m.justificativa = motivoVencido;
                    }
                    m.persist();
                    deLotes.add(b.quantidade().stripTrailingZeros().toPlainString() + " do " + b.lote().rotulo()
                            + (vencido ? " VENCIDO, autorizado: " + motivoVencido : ""));
                }
                entregas.add(qtd.stripTrailingZeros().toPlainString() + " " + item.unidadeMedida + " de " + item.descricao
                        + " (" + String.join("; ", deLotes) + ")");
            }
        }
        req.status = AlmoxRules.statusAtendimento(resumo);
        req.motivo = textoOuNulo(payload, "motivo");
        if (AlmoxRules.REQ_RECUSADA.equals(req.status) && req.motivo == null) {
            throw new IllegalArgumentException("Nada foi entregue: informe o motivo da recusa para o setor.");
        }
        req.matriculaAtendente = usuario;
        req.dataAtendimento = LocalDateTime.now();
        auditoria.registrar(unidade, usuario, AlmoxRules.REQ_RECUSADA.equals(req.status)
                ? "recusou o pedido n " + req.idrequisicao + " do setor " + req.setor + ": " + req.motivo
                : "atendeu o pedido n " + req.idrequisicao + " do setor " + req.setor + " (" + req.status.toLowerCase() + "): " + String.join(", ", entregas));
        avisarMovimento(req, usuario);
        return detalhar(req);
    }

    /** Grava o que esta pendente antes de avisar: quem ouve le as movimentacoes direto do banco. */
    void avisarMovimento(AlmoxRequisicao req, String usuario) {
        AlmoxRequisicao.flush();
        movimentado.fire(new PedidoMovimentado(req.unidade, req.idrequisicao, usuario));
    }

    /** Cancela o pedido ainda nao atendido porque o que o gerou foi cancelado (ordem de servico). */
    @Transactional
    public void cancelarPorOrigem(String unidade, Long idrequisicao, String motivo, String matricula) {
        AlmoxRequisicao req = requisicaoTravada(unidade, idrequisicao);
        if (!AlmoxRules.REQ_ABERTA.equals(req.status)) return;
        req.status = AlmoxRules.REQ_CANCELADA;
        req.motivo = motivo;
        req.dataAtendimento = LocalDateTime.now();
        auditoria.registrar(unidade, matricula, "cancelou o pedido n " + req.idrequisicao + " do setor " + req.setor + ": " + motivo);
    }

    /** O proprio solicitante cancela enquanto o pedido nao foi atendido. */
    @Transactional
    public Map<String, Object> cancelar(String unidade, Long idrequisicao, String matricula) {
        AlmoxRequisicao req = requisicaoTravada(unidade, idrequisicao);
        if (!req.matriculaSolicitante.equals(matricula)) {
            throw new IllegalStateException("Somente quem fez o pedido pode cancela-lo.");
        }
        if (!AlmoxRules.REQ_ABERTA.equals(req.status)) {
            throw new IllegalStateException("Pedido ja esta " + req.status.toLowerCase() + ".");
        }
        req.status = AlmoxRules.REQ_CANCELADA;
        req.dataAtendimento = LocalDateTime.now();
        auditoria.registrar(unidade, matricula, "cancelou o proprio pedido n " + req.idrequisicao + " do setor " + req.setor);
        return detalhar(req);
    }

    // ---- Relatorio ----

    /** Saidas do periodo; a devolucao entra com sinal contrario e abate o consumo. Perda nao e consumo. */
    List<AlmoxMovimentacao> consumoDesde(String unidade, int dias) {
        return AlmoxMovimentacao.<AlmoxMovimentacao>find("unidade = ?1 and tipo in ?2 and dataMovimentacao >= ?3", unidade,
                List.of(AlmoxRules.MOV_SAIDA, AlmoxRules.MOV_DEVOLUCAO), LocalDate.now().minusDays(Math.max(1, dias)).atStartOfDay()).list();
    }

    /** Consumo por setor no periodo: pedidos atendidos, itens entregues e gasto (quantidade x custo da saida). */
    public List<Map<String, Object>> consumoPorSetor(String unidade, int dias) {
        List<AlmoxMovimentacao> saidas = consumoDesde(unidade, dias);
        Map<String, BigDecimal> valor = new HashMap<>();
        Map<String, Integer> itens = new HashMap<>();
        Map<String, java.util.Set<Long>> pedidos = new HashMap<>();
        java.util.Set<String> contados = new java.util.HashSet<>();
        for (AlmoxMovimentacao m : saidas) {
            String setor = m.setor == null || m.setor.isBlank() ? "SEM SETOR" : m.setor.trim().toUpperCase();
            BigDecimal q = m.quantidade == null ? BigDecimal.ZERO : m.quantidade.negate();
            BigDecimal c = m.custoUnitario == null ? BigDecimal.ZERO : m.custoUnitario;
            valor.merge(setor, q.multiply(c), BigDecimal::add);
            if (AlmoxRules.MOV_DEVOLUCAO.equals(m.tipo)) continue;
            // Um item tirado de dois lotes continua sendo um item entregue.
            if (contados.add(m.idrequisicao + "/" + m.iditem)) itens.merge(setor, 1, Integer::sum);
            if (m.idrequisicao != null) pedidos.computeIfAbsent(setor, k -> new java.util.HashSet<>()).add(m.idrequisicao);
        }
        BigDecimal total = valor.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Map<String, Object>> resposta = new ArrayList<>();
        valor.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .forEach(e -> {
                    Map<String, Object> l = new LinkedHashMap<>();
                    l.put("setor", e.getKey());
                    l.put("pedidos", pedidos.getOrDefault(e.getKey(), java.util.Set.of()).size());
                    l.put("itens", itens.getOrDefault(e.getKey(), 0));
                    l.put("valor", e.getValue().setScale(2, RoundingMode.HALF_UP));
                    l.put("percentual", total.signum() == 0 ? BigDecimal.ZERO
                            : e.getValue().multiply(BigDecimal.valueOf(100)).divide(total, 1, RoundingMode.HALF_UP));
                    resposta.add(l);
                });
        return resposta;
    }

    /** Curva ABC pelo valor das saidas dos ultimos N dias (quantidade x custo da saida). */
    public List<Map<String, Object>> curvaAbc(String unidade, int dias) {
        List<AlmoxMovimentacao> saidas = consumoDesde(unidade, dias);
        Map<Long, BigDecimal> valor = new HashMap<>();
        Map<Long, BigDecimal> quantidade = new HashMap<>();
        for (AlmoxMovimentacao m : saidas) {
            BigDecimal q = m.quantidade.negate();
            BigDecimal c = m.custoUnitario == null ? BigDecimal.ZERO : m.custoUnitario;
            valor.merge(m.iditem, q.multiply(c), BigDecimal::add);
            quantidade.merge(m.iditem, q, BigDecimal::add);
        }
        Map<Long, String> classes = AlmoxRules.curvaAbc(valor);
        Map<Long, AlmoxItem> itens = itensPorId(new ArrayList<>(classes.keySet()));
        BigDecimal total = valor.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Map<String, Object>> resposta = new ArrayList<>();
        for (Map.Entry<Long, String> e : classes.entrySet()) {
            AlmoxItem i = itens.get(e.getKey());
            Map<String, Object> linha = new LinkedHashMap<>();
            linha.put("iditem", e.getKey());
            linha.put("descricao", i == null ? "" : i.descricao);
            linha.put("unidadeMedida", i == null ? "" : i.unidadeMedida);
            linha.put("quantidade", quantidade.get(e.getKey()));
            linha.put("valor", valor.get(e.getKey()).setScale(2, RoundingMode.HALF_UP));
            linha.put("percentual", total.signum() == 0 ? BigDecimal.ZERO
                    : valor.get(e.getKey()).multiply(BigDecimal.valueOf(100)).divide(total, 1, RoundingMode.HALF_UP));
            linha.put("classe", e.getValue());
            resposta.add(linha);
        }
        return resposta;
    }

    // ---- Apoio ----

    Map<String, Object> detalhar(AlmoxRequisicao req) {
        List<AlmoxRequisicaoItem> itens = AlmoxRequisicaoItem.<AlmoxRequisicaoItem>find("idrequisicao = ?1 order by idrequisicaoitem", req.idrequisicao).list();
        Map<Long, AlmoxItem> cadastro = itensPorId(itens.stream().map(i -> i.iditem).toList());
        // So o pedido aberto precisa dos lotes: e deles que o almoxarife separa.
        Map<Long, List<AlmoxLote>> porItem = !AlmoxRules.REQ_ABERTA.equals(req.status) ? Map.of()
                : lotes.comSaldo(itens.stream().map(i -> i.iditem).toList()).stream().collect(Collectors.groupingBy(l -> l.iditem));
        List<Map<String, Object>> linhas = new ArrayList<>();
        for (AlmoxRequisicaoItem ri : itens) {
            AlmoxItem i = cadastro.get(ri.iditem);
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("idrequisicaoitem", ri.idrequisicaoitem);
            l.put("iditem", ri.iditem);
            l.put("descricao", i == null ? "" : i.descricao);
            l.put("unidadeMedida", i == null ? "" : i.unidadeMedida);
            l.put("saldo", i == null ? BigDecimal.ZERO : i.saldo);
            l.put("quantidadeSolicitada", ri.quantidadeSolicitada);
            l.put("quantidadeAtendida", ri.quantidadeAtendida);
            l.put("quantidadeDevolvida", ri.quantidadeDevolvida);
            l.put("lotes", porItem.getOrDefault(ri.iditem, List.of()));
            linhas.add(l);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("requisicao", req);
        r.put("itens", linhas);
        return r;
    }

    /** Carimba lote e validade na movimentacao. */
    static void comLote(AlmoxMovimentacao m, AlmoxLote l) {
        m.idlote = l.idlote;
        m.lote = l.lote;
        m.validade = l.validade;
    }

    static AlmoxMovimentacao mov(AlmoxItem item, String tipo, BigDecimal qtd, BigDecimal custo, String usuario) {
        AlmoxMovimentacao m = new AlmoxMovimentacao();
        m.unidade = item.unidade;
        m.iditem = item.iditem;
        m.tipo = tipo;
        m.quantidade = qtd;
        m.custoUnitario = custo;
        m.saldoApos = item.saldo;
        m.usuario = usuario;
        return m;
    }

    private Map<Long, AlmoxItem> itensPorId(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return AlmoxItem.<AlmoxItem>find("iditem in ?1", ids.stream().distinct().toList()).list().stream()
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
    }

    private AlmoxItem itemDaUnidade(String unidade, Long iditem) {
        AlmoxItem item = iditem == null ? null
                : AlmoxItem.<AlmoxItem>find("iditem = ?1 and unidade = ?2", iditem, unidade).firstResult();
        if (item == null) throw new NotFoundException("Item nao encontrado nesta unidade.");
        return item;
    }

    /**
     * Item com a linha travada ate o fim da transacao: duas baixas/entradas simultaneas
     * do mesmo item ficam em fila em vez de uma sobrescrever o saldo da outra.
     */
    AlmoxItem itemTravado(String unidade, Long iditem) {
        AlmoxItem item = iditem == null ? null
                : AlmoxItem.<AlmoxItem>find("iditem = ?1 and unidade = ?2", iditem, unidade)
                        .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (item == null) throw new NotFoundException("Item nao encontrado nesta unidade.");
        return item;
    }

    /** Trava varios itens sempre na mesma ordem (por id), para dois atendimentos nao se travarem mutuamente. */
    Map<Long, AlmoxItem> travarItens(String unidade, List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return AlmoxItem.<AlmoxItem>find("iditem in ?1 and unidade = ?2 order by iditem", ids.stream().distinct().toList(), unidade)
                .withLock(LockModeType.PESSIMISTIC_WRITE).list().stream()
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
    }

    /** Pedido travado: dois cliques em "Entregar" nao baixam o estoque duas vezes. */
    AlmoxRequisicao requisicaoTravada(String unidade, Long id) {
        AlmoxRequisicao req = id == null ? null
                : AlmoxRequisicao.<AlmoxRequisicao>find("idrequisicao = ?1 and unidade = ?2", id, unidade)
                        .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (req == null) throw new NotFoundException("Pedido nao encontrado nesta unidade.");
        return req;
    }

    private static boolean vazio(String v) {
        return v == null || v.trim().isEmpty();
    }

    static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        return v == null ? null : String.valueOf(v);
    }

    static String textoOuNulo(Map<String, Object> p, String chave) {
        String v = texto(p, chave);
        return vazio(v) ? null : v.trim();
    }

    static Long longo(Map<String, Object> p, String chave) {
        String v = texto(p, chave);
        if (vazio(v)) throw new IllegalArgumentException("Informe " + chave + ".");
        try {
            return new BigDecimal(v.trim()).longValueExact();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Valor invalido em " + chave + ".");
        }
    }

    static BigDecimal decimal(Map<String, Object> p, String chave) {
        String v = texto(p, chave);
        if (vazio(v)) return null;
        try {
            return new BigDecimal(v.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor numerico invalido em " + chave + ".");
        }
    }

    static BigDecimal positivo(BigDecimal v, String nome) {
        if (v == null || v.signum() <= 0) throw new IllegalArgumentException(nome + " deve ser maior que zero.");
        return v;
    }

    static BigDecimal naoNegativo(BigDecimal v, String nome) {
        if (v == null) return BigDecimal.ZERO;
        if (v.signum() < 0) throw new IllegalArgumentException(nome + " nao pode ser negativo.");
        return v;
    }

    static LocalDate data(Map<String, Object> p, String chave) {
        String v = texto(p, chave);
        if (vazio(v)) return null;
        try {
            return LocalDate.parse(v.trim().substring(0, Math.min(10, v.trim().length())));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Data invalida em " + chave + " (use aaaa-MM-dd).");
        }
    }
}
