package br.com.iv.hospital;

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

    private CustoRules() {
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
