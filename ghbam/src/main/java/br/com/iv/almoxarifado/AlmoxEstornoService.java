package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Desfaz uma entrada lancada errada, toda ou em parte. A entrada continua no historico e o estorno
 * aparece ao lado dela. Se veio de uma compra, o pedido volta a esperar a quantidade e o empenho recupera o valor.
 */
@ApplicationScoped
public class AlmoxEstornoService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxLoteService lotes;

    @Inject
    AlmoxGestaoService gestao;

    @Inject
    AlmoxAuditoria auditoria;

    /** O que da para estornar de uma entrada ou de um recebimento inteiro. */
    public List<Map<String, Object>> consultar(String unidade, Long idmovimentacao, Long idrecebimento) {
        List<AlmoxMovimentacao> entradas;
        if (idrecebimento != null) {
            if (AlmoxRecebimento.count("idrecebimento = ?1 and unidade = ?2", idrecebimento, unidade) == 0) {
                throw new NotFoundException("Recebimento nao encontrado nesta unidade.");
            }
            List<Long> linhas = AlmoxRecebimentoItem.<AlmoxRecebimentoItem>find("idrecebimento = ?1", idrecebimento).list().stream().map(i -> i.idrecebimentoitem).toList();
            entradas = AlmoxMovimentacao.<AlmoxMovimentacao>find("idrecebimentoitem in ?1 and tipo = ?2 order by idmovimentacao", linhas, AlmoxRules.MOV_ENTRADA).list();
        } else {
            entradas = AlmoxMovimentacao.<AlmoxMovimentacao>find("idmovimentacao = ?1 and unidade = ?2 and tipo = ?3", idmovimentacao, unidade, AlmoxRules.MOV_ENTRADA).list();
        }
        if (entradas.isEmpty()) throw new NotFoundException("Entrada nao encontrada nesta unidade.");
        Map<Long, BigDecimal> ja = estornado(entradas.stream().map(m -> m.idmovimentacao).toList());
        List<Map<String, Object>> r = new ArrayList<>();
        for (AlmoxMovimentacao m : entradas) {
            AlmoxItem item = AlmoxItem.findById(m.iditem);
            AlmoxLote lote = loteDa(m);
            BigDecimal resta = m.quantidade.subtract(ja.getOrDefault(m.idmovimentacao, BigDecimal.ZERO));
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("idmovimentacao", m.idmovimentacao);
            l.put("descricao", item.descricao);
            l.put("unidadeMedida", item.unidadeMedida);
            l.put("lote", m.lote);
            l.put("validade", m.validade);
            l.put("quantidade", m.quantidade);
            l.put("estornado", ja.getOrDefault(m.idmovimentacao, BigDecimal.ZERO));
            l.put("maximo", resta.min(lote == null ? BigDecimal.ZERO : lote.saldo).max(BigDecimal.ZERO));
            r.add(l);
        }
        return r;
    }

    @Transactional
    public Map<String, Object> estornar(String unidade, Map<String, Object> p, String usuario) {
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo do estorno.");
        Map<Long, BigDecimal> pedido = new LinkedHashMap<>();
        AlmoxRecebimentoService.linhas(p, "idmovimentacao").forEach((id, l) -> {
            BigDecimal q = AlmoxService.naoNegativo(AlmoxService.decimal(l, "quantidade"), "Quantidade");
            if (q.signum() > 0) pedido.put(id, q);
        });
        if (pedido.isEmpty()) throw new IllegalArgumentException("Informe a quantidade a estornar.");
        List<Long> ids = List.copyOf(pedido.keySet());

        // So os numeros, antes das travas: compra primeiro e itens depois, na mesma ordem do recebimento.
        List<Object[]> origem = AlmoxMovimentacao.getEntityManager().createQuery(
                "select m.iditem, r.idrecebimento, r.idcompra from AlmoxMovimentacao m left join AlmoxRecebimentoItem i on i.idrecebimentoitem = m.idrecebimentoitem "
                        + "left join AlmoxRecebimento r on r.idrecebimento = i.idrecebimento where m.idmovimentacao in :ids and m.unidade = :un and m.tipo = :tipo", Object[].class)
                .setParameter("ids", ids).setParameter("un", unidade).setParameter("tipo", AlmoxRules.MOV_ENTRADA).getResultList();
        if (origem.size() != ids.size()) throw new NotFoundException("Entrada nao encontrada nesta unidade.");
        Long idrecebimento = (Long) origem.get(0)[1];
        if (origem.stream().anyMatch(o -> !Objects.equals(o[1], idrecebimento))) throw new IllegalArgumentException("Estorne um recebimento por vez.");
        AlmoxCompra compra = idrecebimento == null ? null : gestao.compraTravada(unidade, (Long) origem.get(0)[2]);
        Map<Long, AlmoxItem> itens = almox.travarItens(unidade, origem.stream().map(o -> (Long) o[0]).toList());

        Map<Long, BigDecimal> ja = estornado(ids);
        Map<Long, BigDecimal> porLinha = new HashMap<>();
        List<String> resumo = new ArrayList<>();
        for (AlmoxMovimentacao m : AlmoxMovimentacao.<AlmoxMovimentacao>find("idmovimentacao in ?1 order by idmovimentacao", ids).list()) {
            BigDecimal q = pedido.get(m.idmovimentacao);
            AlmoxItem item = itens.get(m.iditem);
            BigDecimal resta = m.quantidade.subtract(ja.getOrDefault(m.idmovimentacao, BigDecimal.ZERO));
            if (q.compareTo(resta) > 0) {
                throw new IllegalStateException(resta.signum() == 0 ? "A entrada de " + item.descricao + " ja foi estornada."
                        : "So da para estornar " + numero(resta) + " de " + item.descricao + ".");
            }
            AlmoxLote lote = loteDa(m);
            BigDecimal tem = lote == null ? BigDecimal.ZERO : lote.saldo;
            if (q.compareTo(tem) > 0) {
                throw new IllegalStateException("Parte de " + item.descricao + " ja saiu do estoque: restam " + numero(tem) + " " + item.unidadeMedida
                        + (lote == null ? "" : " no " + lote.rotulo()) + ".");
            }
            lotes.debitar(item, q, Map.of(lote.idlote, q));
            item.custoMedio = AlmoxRules.custoSemEntrada(item.saldo, item.custoMedio, q, m.custoUnitario);
            item.saldo = item.saldo.subtract(q);
            item.dataAtualizacao = LocalDateTime.now();
            item.usuarioAtualizacao = usuario;
            AlmoxMovimentacao e = AlmoxService.mov(item, AlmoxRules.MOV_ESTORNO, q.negate(), m.custoUnitario, usuario);
            e.idmovEstornada = m.idmovimentacao;
            e.idrecebimentoitem = m.idrecebimentoitem;
            e.documento = m.documento;
            e.fornecedor = m.fornecedor;
            e.justificativa = motivo;
            AlmoxService.comLote(e, lote);
            e.persist();
            if (m.idrecebimentoitem != null) porLinha.merge(m.idrecebimentoitem, q, BigDecimal::add);
            resumo.add(numero(q) + " " + item.unidadeMedida + " de " + item.descricao + " (" + lote.rotulo() + "; saldo agora " + numero(item.saldo) + ")");
        }
        if (compra != null) desfazerRecebimento(compra, idrecebimento, porLinha);
        auditoria.registrar(unidade, usuario, "estornou a entrada de " + String.join(", ", resumo)
                + (compra == null ? "" : " do pedido de compra n " + compra.idcompra) + ". Motivo: " + motivo);
        return Map.of("estornados", ids.size());
    }

    private void desfazerRecebimento(AlmoxCompra compra, Long idrecebimento, Map<Long, BigDecimal> porLinha) {
        AlmoxRecebimento rec = AlmoxRecebimento.findById(idrecebimento);
        Map<Long, AlmoxCompraItem> daCompra = gestao.itensDaCompra(compra.idcompra).stream().collect(Collectors.toMap(i -> i.idcompraitem, Function.identity()));
        BigDecimal valor = BigDecimal.ZERO;
        boolean sobrou = false;
        for (AlmoxRecebimentoItem ri : AlmoxRecebimentoItem.<AlmoxRecebimentoItem>find("idrecebimento = ?1", idrecebimento).list()) {
            BigDecimal q = porLinha.get(ri.idrecebimentoitem);
            if (q != null) {
                ri.quantidadeEstornada = zero(ri.quantidadeEstornada).add(q);
                AlmoxCompraItem ci = daCompra.get(ri.idcompraitem);
                ci.quantidadeRecebida = zero(ci.quantidadeRecebida).subtract(q);
            }
            BigDecimal ficou = zero(ri.quantidadeAceita).subtract(zero(ri.quantidadeEstornada));
            if (ficou.signum() > 0) sobrou = true;
            valor = valor.add(ficou.multiply(zero(ri.custoUnitario)));
        }
        rec.valor = valor.setScale(2, RoundingMode.HALF_UP);
        if (!sobrou) {
            rec.status = AlmoxRules.REC_ESTORNADO;
            AlmoxNota.liberar(idrecebimento, AlmoxRules.NOTA_ESTORNADA);
        }
        compra.status = daCompra.values().stream().anyMatch(i -> zero(i.quantidadeRecebida).signum() > 0) ? AlmoxRules.COMPRA_PARCIAL
                : compra.dataEnvio != null ? AlmoxRules.COMPRA_ENVIADO : AlmoxRules.COMPRA_ABERTO;
    }

    /** idmovimentacao -> quanto da entrada ja foi estornado. */
    static Map<Long, BigDecimal> estornado(List<Long> ids) {
        Map<Long, BigDecimal> r = new HashMap<>();
        if (ids.isEmpty()) return r;
        AlmoxMovimentacao.getEntityManager().createQuery(
                "select m.idmovEstornada, sum(m.quantidade) from AlmoxMovimentacao m where m.idmovEstornada in :ids group by m.idmovEstornada", Object[].class)
                .setParameter("ids", ids).getResultList().forEach(l -> r.put((Long) l[0], ((BigDecimal) l[1]).negate()));
        return r;
    }

    /** Entrada antiga pode nao ter o lote anotado: procura pelo numero e validade. */
    private static AlmoxLote loteDa(AlmoxMovimentacao m) {
        if (m.idlote != null) return AlmoxLote.findById(m.idlote);
        String nome = AlmoxRules.loteLimpo(m.lote);
        return AlmoxLote.<AlmoxLote>find("iditem = ?1", m.iditem).list().stream()
                .filter(l -> Objects.equals(l.lote, nome) && Objects.equals(l.validade, m.validade)).findFirst().orElse(null);
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
