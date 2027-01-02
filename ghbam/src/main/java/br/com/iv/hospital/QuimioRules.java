package br.com.iv.hospital;

import java.util.ArrayList;
import java.util.List;

/**
 * Calculos da quimioterapia. A dose de referencia vem do protocolo cadastrado e aprovado pela propria unidade:
 * o sistema faz a conta e confere, nunca sugere esquema de tratamento.
 */
public final class QuimioRules {

    public static final List<String> BASES = List.of("M2", "KG", "AUC", "FIXA");

    private QuimioRules() {
    }

    /** Superficie corporal de Mosteller, em m2. */
    public static double superficie(double pesoKg, double alturaCm) {
        return Math.round(Math.sqrt(pesoKg * alturaCm / 3600) * 100) / 100.0;
    }

    /** Depuracao de creatinina de Cockcroft-Gault, em ml/min. */
    public static double depuracao(int idade, double pesoKg, double creatinina, boolean mulher) {
        return (140 - idade) * pesoKg / (72 * creatinina) * (mulher ? 0.85 : 1);
    }

    /** Dose calculada; AUC por Calvert com a depuracao limitada a 125 ml/min. Null se faltar a creatinina. */
    public static Double dose(String base, double valor, double superficie, double pesoKg, Double depuracao) {
        return switch (base) {
            case "M2" -> valor * superficie;
            case "KG" -> valor * pesoKg;
            case "FIXA" -> valor;
            case "AUC" -> depuracao == null ? null : valor * (Math.min(depuracao, 125) + 25);
            default -> throw new IllegalArgumentException("Base de dose inválida: " + base);
        };
    }

    public static List<String> alertasCiclo(Integer neutrofilos, Integer plaquetas, Double pesoAnterior, double peso, Integer ecog) {
        List<String> a = new ArrayList<>();
        if (neutrofilos == null || plaquetas == null) a.add("Sem hemograma (neutrófilos e plaquetas) para liberar o ciclo.");
        if (neutrofilos != null && neutrofilos < 1500) a.add("Neutrófilos " + neutrofilos + "/mm³ (abaixo de 1.500).");
        if (plaquetas != null && plaquetas < 100000) a.add("Plaquetas " + plaquetas + "/mm³ (abaixo de 100.000).");
        if (pesoAnterior != null && Math.abs(peso - pesoAnterior) / pesoAnterior >= 0.1) a.add("Peso mudou 10% ou mais desde o último ciclo.");
        if (ecog != null && ecog >= 3) a.add("ECOG " + ecog + ": reavalie a indicação.");
        return a;
    }

    /** Diferenca entre a dose prescrita e a calculada, e dose acumulada na vida. */
    public static List<String> alertasDose(String farmaco, double calculada, double prescrita, Double maxima, Double acumuladaM2, Double limiteAcumuladoM2, double superficie) {
        List<String> a = new ArrayList<>();
        if (calculada > 0 && prescrita > calculada * 1.05) a.add(farmaco + ": dose " + pct(prescrita / calculada - 1) + " acima da calculada.");
        if (calculada > 0 && prescrita < calculada * 0.95) a.add(farmaco + ": dose reduzida em " + pct(1 - prescrita / calculada) + ".");
        if (maxima != null && prescrita > maxima) a.add(farmaco + ": acima da dose máxima do protocolo.");
        if (limiteAcumuladoM2 != null) {
            double total = (acumuladaM2 == null ? 0 : acumuladaM2) + prescrita / superficie;
            if (total > limiteAcumuladoM2) a.add(farmaco + ": dose acumulada chegará a " + Math.round(total) + " mg/m² (limite " + Math.round(limiteAcumuladoM2) + ").");
        }
        return a;
    }

    private static String pct(double v) {
        return Math.round(v * 100) + "%";
    }
}
