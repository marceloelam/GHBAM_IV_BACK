package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Saldo por lote. Quem chama ja travou o item (AlmoxService.itemTravado/travarItens), o que
 * tambem protege os lotes dele; a soma dos lotes acompanha sempre o saldo do item.
 */
@ApplicationScoped
public class AlmoxLoteService {

    /** Parte de uma saida tirada de um lote. */
    public record Baixa(AlmoxLote lote, BigDecimal quantidade) { }

    /** Lotes com saldo, na ordem em que devem sair. */
    public List<AlmoxLote> comSaldo(List<Long> itens) {
        if (itens.isEmpty()) return List.of();
        return AlmoxLote.<AlmoxLote>find("iditem in ?1 and saldo > 0 order by iditem, validade asc nulls last, idlote",
                itens.stream().distinct().toList()).list();
    }

    /**
     * Acerta os lotes se o saldo do item mudou por fora (ex.: servidor antigo no ar durante a
     * publicacao): sobra vira "sem lote"; falta sai dos lotes na ordem normal.
     */
    public List<AlmoxLote> conciliados(AlmoxItem item) {
        List<AlmoxLote> lotes = new ArrayList<>(comSaldo(List.of(item.iditem)));
        BigDecimal soma = lotes.stream().map(l -> l.saldo).reduce(BigDecimal.ZERO, BigDecimal::add);
        int dif = item.saldo.compareTo(soma);
        if (dif > 0) {
            AlmoxLote l = loteDe(item, null, null);
            l.saldo = l.saldo.add(item.saldo.subtract(soma));
            l.conferir = Boolean.TRUE;
            if (!lotes.contains(l)) lotes.add(l);
        } else if (dif < 0) {
            tirar(lotes, soma.subtract(item.saldo));
        }
        return lotes;
    }

    /** Poe material no lote (cria se for a primeira vez). Chamar antes de mudar o saldo do item. */
    public AlmoxLote creditar(AlmoxItem item, String lote, LocalDate validade, BigDecimal quantidade) {
        conciliados(item);
        AlmoxLote l = loteDe(item, lote, validade);
        l.saldo = l.saldo.add(quantidade);
        return l;
    }

    /**
     * Tira material dos lotes. Sem escolha: vence antes, sai antes, e vencido ou bloqueado so por ultimo.
     * Com escolha (idlote -> quantidade): exatamente o que o almoxarife separou.
     * Chamar antes de mudar o saldo do item.
     */
    public List<Baixa> debitar(AlmoxItem item, BigDecimal quantidade, Map<Long, BigDecimal> escolha) {
        List<AlmoxLote> lotes = conciliados(item);
        if (escolha == null || escolha.isEmpty()) return tirar(lotes, quantidade);
        BigDecimal soma = escolha.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (soma.compareTo(quantidade) != 0) {
            throw new IllegalArgumentException("A soma dos lotes de " + item.descricao + " e diferente da quantidade.");
        }
        Map<Long, AlmoxLote> porId = lotes.stream().collect(Collectors.toMap(l -> l.idlote, Function.identity()));
        List<Baixa> baixas = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> e : escolha.entrySet()) {
            if (e.getValue().signum() == 0) continue;
            AlmoxLote l = porId.get(e.getKey());
            if (l == null || l.saldo.compareTo(e.getValue()) < 0) {
                throw new IllegalStateException("Saldo insuficiente de " + item.descricao + (l == null ? " no lote escolhido."
                        : " no " + l.rotulo() + " (tem " + l.saldo.stripTrailingZeros().toPlainString() + ")."));
            }
            l.saldo = l.saldo.subtract(e.getValue());
            baixas.add(new Baixa(l, e.getValue()));
        }
        return baixas;
    }

    private List<Baixa> tirar(List<AlmoxLote> lotes, BigDecimal quantidade) {
        Map<Long, AlmoxLote> porId = lotes.stream().collect(Collectors.toMap(l -> l.idlote, Function.identity()));
        Map<Long, BigDecimal> plano = AlmoxRules.separarPorValidade(
                lotes.stream().map(l -> new AlmoxRules.SaldoLote(l.idlote, l.validade, l.saldo, l.bloqueio != null)).toList(), quantidade, LocalDate.now());
        List<Baixa> baixas = new ArrayList<>();
        plano.forEach((id, q) -> {
            AlmoxLote l = porId.get(id);
            l.saldo = l.saldo.subtract(q);
            baixas.add(new Baixa(l, q));
        });
        return baixas;
    }

    /** Linha do lote/validade do item; cria com saldo zero se nao existir. */
    public AlmoxLote loteDe(AlmoxItem item, String lote, LocalDate validade) {
        String nome = AlmoxRules.loteLimpo(lote);
        List<AlmoxLote> doItem = AlmoxLote.<AlmoxLote>find("iditem = ?1", item.iditem).list();
        AlmoxLote achado = doItem.stream()
                .filter(l -> Objects.equals(l.lote, nome) && Objects.equals(l.validade, validade)).findFirst().orElse(null);
        if (achado != null) return achado;
        AlmoxLote l = new AlmoxLote();
        l.unidade = item.unidade;
        l.iditem = item.iditem;
        l.lote = nome;
        l.validade = validade;
        l.saldo = BigDecimal.ZERO;
        l.conferir = Boolean.FALSE;
        // Lote bloqueado que chega de novo, mesmo com outra validade, ja entra bloqueado.
        if (nome != null) {
            doItem.stream().filter(o -> nome.equals(o.lote) && o.bloqueio != null).findFirst().ifPresent(o -> {
                l.bloqueio = o.bloqueio;
                l.bloqueadoEm = o.bloqueadoEm;
                l.bloqueadoPor = o.bloqueadoPor;
            });
        }
        l.persist();
        return l;
    }
}
