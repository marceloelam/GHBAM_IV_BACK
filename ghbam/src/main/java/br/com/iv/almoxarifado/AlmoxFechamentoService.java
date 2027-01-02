package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Fechamento mensal: saldo inicial + entradas - saidas - perdas +/- transferencias +/- ajustes = saldo final, em
 * quantidade e valor. Sai das movimentacoes, que nunca sao alteradas nem lancadas com data
 * passada; fechar guarda o retrato do mes para a contabilidade.
 */
@ApplicationScoped
public class AlmoxFechamentoService {

    @Inject
    AlmoxAuditoria auditoria;

    /** Mes fechado: o retrato guardado. Mes em aberto: calculado agora. */
    public Map<String, Object> consultar(String unidade, String competencia) {
        LocalDate mes = mesValido(competencia);
        AlmoxFechamento f = fechado(unidade, mes);
        List<AlmoxFechamentoItem> itens = f == null ? calcular(unidade, mes)
                : AlmoxFechamentoItem.<AlmoxFechamentoItem>find("idfechamento = ?1 order by descricao", f.idfechamento).list();
        return resposta(unidade, mes, f, itens);
    }

    @Transactional
    public Map<String, Object> fechar(String unidade, String competencia, String usuario) {
        LocalDate mes = mesValido(competencia);
        if (!mes.plusMonths(1).isBefore(LocalDate.now().plusDays(1))) {
            throw new IllegalStateException("O mes ainda nao terminou: feche a partir do dia 1 do mes seguinte.");
        }
        if (fechado(unidade, mes) != null) throw new IllegalStateException("Esse mes ja esta fechado.");
        List<AlmoxFechamentoItem> itens = calcular(unidade, mes);
        if (itens.isEmpty()) throw new IllegalStateException("Nao ha estoque nem movimentacao nesse mes.");
        AlmoxFechamento f = new AlmoxFechamento();
        f.unidade = unidade;
        f.competencia = mes;
        f.usuarioFechamento = usuario;
        f.persist();
        for (AlmoxFechamentoItem i : itens) {
            i.idfechamento = f.idfechamento;
            i.persist();
        }
        auditoria.registrar(unidade, usuario, "fechou o mes " + competencia.trim() + ": " + itens.size() + " item(ns), valor final R$ "
                + itens.stream().map(i -> i.valorFinal).reduce(BigDecimal.ZERO, BigDecimal::add));
        return resposta(unidade, mes, f, itens);
    }

    private static LocalDate mesValido(String competencia) {
        LocalDate mes = AlmoxRules.competencia(competencia);
        if (mes.isAfter(LocalDate.now())) throw new IllegalArgumentException("Mes no futuro.");
        return mes;
    }

    private static AlmoxFechamento fechado(String unidade, LocalDate mes) {
        return AlmoxFechamento.<AlmoxFechamento>find("unidade = ?1 and competencia = ?2", unidade, mes).firstResult();
    }

    private List<AlmoxFechamentoItem> calcular(String unidade, LocalDate mes) {
        List<Object[]> antes = somas(unidade, null, mes);
        List<Object[]> noMes = somas(unidade, mes, mes.plusMonths(1));
        List<Long> ids = java.util.stream.Stream.concat(antes.stream(), noMes.stream()).map(s -> (Long) s[0]).distinct().toList();
        if (ids.isEmpty()) return new ArrayList<>();
        Map<Long, AlmoxFechamentoItem> porItem = new LinkedHashMap<>();
        AlmoxItem.<AlmoxItem>find("iditem in ?1", ids).list().forEach(i -> porItem.put(i.iditem, nova(i)));
        for (Object[] s : antes) {
            AlmoxFechamentoItem l = porItem.get((Long) s[0]);
            l.qtdInicial = l.qtdInicial.add((BigDecimal) s[2]);
            l.valorInicial = l.valorInicial.add(centavos(s[3]));
        }
        // Estoque zerado vale zero: sobra de centavos do custo medio nao passa para o mes seguinte.
        porItem.values().stream().filter(l -> l.qtdInicial.signum() == 0).forEach(l -> l.valorInicial = BigDecimal.ZERO);
        // Mes anterior fechado: comeca exatamente com o valor com que ele terminou.
        AlmoxFechamento anterior = fechado(unidade, mes.minusMonths(1));
        if (anterior != null) {
            for (AlmoxFechamentoItem a : AlmoxFechamentoItem.<AlmoxFechamentoItem>find("idfechamento = ?1", anterior.idfechamento).list()) {
                AlmoxFechamentoItem l = porItem.get(a.iditem);
                if (l != null) l.valorInicial = a.valorFinal;
            }
        }
        for (Object[] s : noMes) {
            AlmoxFechamentoItem l = porItem.get((Long) s[0]);
            BigDecimal q = (BigDecimal) s[2];
            BigDecimal v = centavos(s[3]);
            switch ((String) s[1]) {
                // Estorno (quantidade negativa) abate a entrada.
                case AlmoxRules.MOV_ENTRADA, AlmoxRules.MOV_ESTORNO -> { l.qtdEntradas = l.qtdEntradas.add(q); l.valorEntradas = l.valorEntradas.add(v); }
                // Devolucao do setor abate a saida.
                case AlmoxRules.MOV_SAIDA, AlmoxRules.MOV_DEVOLUCAO -> { l.qtdSaidas = l.qtdSaidas.subtract(q); l.valorSaidas = l.valorSaidas.subtract(v); }
                case AlmoxRules.MOV_PERDA -> { l.qtdPerdas = l.qtdPerdas.subtract(q); l.valorPerdas = l.valorPerdas.subtract(v); }
                case AlmoxRules.MOV_TRANSF_SAIDA, AlmoxRules.MOV_TRANSF_ENTRADA -> { l.qtdTransferencias = l.qtdTransferencias.add(q); l.valorTransferencias = l.valorTransferencias.add(v); }
                default -> { l.qtdAjustes = l.qtdAjustes.add(q); l.valorAjustes = l.valorAjustes.add(v); }
            }
        }
        List<AlmoxFechamentoItem> itens = new ArrayList<>();
        for (AlmoxFechamentoItem l : porItem.values()) {
            l.qtdFinal = l.qtdInicial.add(l.qtdEntradas).subtract(l.qtdSaidas).subtract(l.qtdPerdas).add(l.qtdTransferencias).add(l.qtdAjustes);
            l.valorFinal = l.valorInicial.add(l.valorEntradas).subtract(l.valorSaidas).subtract(l.valorPerdas).add(l.valorTransferencias).add(l.valorAjustes);
            if (l.qtdFinal.signum() == 0) {
                l.valorAjustes = l.valorAjustes.subtract(l.valorFinal);
                l.valorFinal = BigDecimal.ZERO;
            }
            boolean parado = List.of(l.qtdInicial, l.qtdEntradas, l.qtdSaidas, l.qtdPerdas, l.qtdTransferencias, l.qtdAjustes).stream().allMatch(x -> x.signum() == 0);
            if (!parado) itens.add(l);
        }
        itens.sort(Comparator.comparing(i -> i.descricao));
        return itens;
    }

    /** Soma por item e tipo. HQL e nao SQL nativo: a hora e gravada em UTC e so a entidade converte o limite do mes. */
    private static List<Object[]> somas(String unidade, LocalDate de, LocalDate ate) {
        var q = AlmoxMovimentacao.getEntityManager().createQuery(
                "select m.iditem, m.tipo, sum(m.quantidade), sum(m.quantidade * coalesce(m.custoUnitario, 0)) from AlmoxMovimentacao m "
                        + "where m.unidade = :un and m.dataMovimentacao < :ate" + (de == null ? "" : " and m.dataMovimentacao >= :de")
                        + " group by m.iditem, m.tipo", Object[].class)
                .setParameter("un", unidade).setParameter("ate", ate.atStartOfDay());
        if (de != null) q.setParameter("de", de.atStartOfDay());
        return q.getResultList();
    }

    private static BigDecimal centavos(Object valor) {
        return new BigDecimal(String.valueOf(valor)).setScale(2, RoundingMode.HALF_UP);
    }

    private static AlmoxFechamentoItem nova(AlmoxItem i) {
        AlmoxFechamentoItem l = new AlmoxFechamentoItem();
        l.iditem = i.iditem;
        l.descricao = i.descricao;
        l.unidadeMedida = i.unidadeMedida;
        l.grupo = i.grupo;
        BigDecimal z = BigDecimal.ZERO;
        l.qtdInicial = l.qtdEntradas = l.qtdSaidas = l.qtdPerdas = l.qtdTransferencias = l.qtdAjustes = l.qtdFinal = z;
        l.valorInicial = l.valorEntradas = l.valorSaidas = l.valorPerdas = l.valorTransferencias = l.valorAjustes = l.valorFinal = z;
        return l;
    }

    /** Itens cujo saldo de hoje nao bate com a soma das movimentacoes (saldo alterado fora do sistema). */
    private static List<String> semExplicacao(String unidade, List<AlmoxFechamentoItem> itens) {
        Map<Long, BigDecimal> pelasMovimentacoes = itens.stream().collect(Collectors.toMap(i -> i.iditem, i -> i.qtdFinal));
        return AlmoxItem.<AlmoxItem>find("unidade = ?1 order by descricao", unidade).list().stream()
                .filter(i -> i.saldo.compareTo(pelasMovimentacoes.getOrDefault(i.iditem, BigDecimal.ZERO)) != 0)
                .map(i -> i.descricao).toList();
    }

    private Map<String, Object> resposta(String unidade, LocalDate mes, AlmoxFechamento f, List<AlmoxFechamentoItem> itens) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("competencia", mes.toString().substring(0, 7));
        r.put("fechamento", f);
        r.put("podeFechar", f == null && !itens.isEmpty() && !mes.plusMonths(1).isAfter(LocalDate.now()));
        r.put("itens", itens);
        r.put("semExplicacao", f == null && mes.equals(LocalDate.now().withDayOfMonth(1)) ? semExplicacao(unidade, itens) : List.of());
        r.put("mesesFechados", AlmoxFechamento.<AlmoxFechamento>find("unidade = ?1 order by competencia desc", unidade).list().stream()
                .map(x -> x.competencia.toString().substring(0, 7)).toList());
        return r;
    }
}
