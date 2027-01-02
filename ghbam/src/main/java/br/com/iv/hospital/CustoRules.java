package br.com.iv.hospital;

import java.time.YearMonth;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Custeio por absorcao com rateio sequencial: administrativos e auxiliares repassam o custo aos finais. */
public final class CustoRules {

    public record Centro(long id, String tipo, int ordem) {
    }

    public record Rateio(long origem, long destino, double percentual) {
    }

    /** Permanencia num setor: diaria e de onde ela veio, dias no periodo e dias desde a internacao. */
    public record Trecho(Double diaria, String origem, double dias, double diasTotal) {
    }

    /** Leito e custo, no periodo e desde a internacao; origem nula quando nenhum setor tem diaria. */
    public record Estimativa(Double leito, Double leitoTotal, double custo, double total, String origem) {
    }

    private CustoRules() {
    }

    /** Meses em que se procura a diaria apurada. No mes corrente os custos ainda nao fecharam: vale antes o ultimo fechado. */
    public static List<YearMonth> mesesDaDiaria(YearMonth fim, YearMonth hoje) {
        YearMonth m = fim.isBefore(hoje) ? fim : hoje.minusMonths(1);
        return fim.isBefore(hoje) ? List.of(m, m.minusMonths(1), m.minusMonths(2)) : List.of(m, m.minusMonths(1), m.minusMonths(2), hoje);
    }

    /**
     * Procedimentos lancados mais o leito. O leito so entra com diaria apurada ou informada pela unidade: sem ela, nada e presumido.
     * A diaria apurada ja traz o rateio dos exames e do apoio, entao nesse caso vale sozinha.
     */
    public static Estimativa estimar(List<Trecho> trechos, double procedimentos, double procedimentosTotal) {
        List<Trecho> comDiaria = trechos.stream().filter(t -> t.diaria() != null).toList();
        if (comDiaria.isEmpty()) return new Estimativa(null, null, cent(procedimentos), cent(procedimentosTotal), null);
        double leito = comDiaria.stream().mapToDouble(t -> t.diaria() * t.dias()).sum();
        double leitoTotal = comDiaria.stream().mapToDouble(t -> t.diaria() * t.diasTotal()).sum();
        boolean apurado = trechos.stream().allMatch(t -> "APURADO".equals(t.origem()));
        return new Estimativa(cent(leito), cent(leitoTotal), cent(leito + (apurado ? 0 : procedimentos)), cent(leitoTotal + (apurado ? 0 : procedimentosTotal)), apurado ? "APURADO" : "INFORMADA");
    }

    private static double cent(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static int nivel(String tipo) {
        return "ADMINISTRATIVO".equals(tipo) ? 0 : "AUXILIAR".equals(tipo) ? 1 : 2;
    }

    /** Ordem em que os centros repassam; so pode repassar para quem vem depois. */
    public static boolean podeRepassar(Centro origem, Centro destino) {
        if (nivel(origem.tipo()) == 2 || origem.id() == destino.id()) return false;
        int a = nivel(origem.tipo());
        int b = nivel(destino.tipo());
        return a < b || a == b && origem.ordem() < destino.ordem();
    }

    /** Custo de cada centro depois do rateio. O que nao foi repassado (percentual abaixo de 100) fica na origem. */
    public static Map<Long, Double> ratear(List<Centro> centros, Map<Long, Double> diretos, List<Rateio> rateios) {
        Map<Long, Double> total = new LinkedHashMap<>();
        centros.forEach(c -> total.put(c.id(), diretos.getOrDefault(c.id(), 0.0)));
        centros.stream().filter(c -> nivel(c.tipo()) < 2)
                .sorted(Comparator.comparingInt((Centro c) -> nivel(c.tipo())).thenComparingInt(Centro::ordem).thenComparingLong(Centro::id))
                .forEach(origem -> {
                    double valor = total.get(origem.id());
                    double repassado = 0;
                    for (Rateio r : rateios) {
                        if (r.origem() != origem.id() || !total.containsKey(r.destino())) continue;
                        double parte = valor * r.percentual() / 100;
                        total.merge(r.destino(), parte, Double::sum);
                        repassado += parte;
                    }
                    total.put(origem.id(), valor - repassado);
                });
        return total;
    }
}
