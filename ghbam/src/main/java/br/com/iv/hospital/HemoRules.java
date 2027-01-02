package br.com.iv.hospital;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Regras da hemoterapia (RDC 34/2014, Portaria 158/2016 e Resolucao Cofen 629/2020). */
public final class HemoRules {

    public static final List<String> PRODUTOS = List.of("HEMACIAS", "PLAQUETAS", "PLASMA", "CRIO");
    public static final List<String> ABO = List.of("A", "B", "AB", "O");
    public static final List<String> RH = List.of("+", "-");
    public static final int HORAS_AMOSTRA = 72;
    public static final int MINUTOS_PARA_INSTALAR = 30;
    public static final int HORAS_MAXIMO_INFUSAO = 4;

    private static final Map<String, List<String>> HEMACIAS_PODE_RECEBER = Map.of(
            "O", List.of("O"), "A", List.of("A", "O"), "B", List.of("B", "O"), "AB", List.of("AB", "A", "B", "O"));
    private static final Map<String, List<String>> PLASMA_PODE_RECEBER = Map.of(
            "O", List.of("O", "A", "B", "AB"), "A", List.of("A", "AB"), "B", List.of("B", "AB"), "AB", List.of("AB"));

    private HemoRules() {
    }

    public static boolean aboCompativel(String produto, String receptor, String bolsa) {
        return ("HEMACIAS".equals(produto) ? HEMACIAS_PODE_RECEBER : PLASMA_PODE_RECEBER)
                .getOrDefault(receptor, List.of()).contains(bolsa);
    }

    /** O que precisa de atencao antes de reservar a bolsa para o paciente. */
    public static List<String> alertasReserva(String produto, String abo, String rh, String pai, LocalDateTime amostra,
            String aboBolsa, String rhBolsa, LocalDateTime validade, String compatibilidade, LocalDateTime agora) {
        List<String> a = new ArrayList<>();
        boolean hemacias = "HEMACIAS".equals(produto);
        if (abo == null || rh == null) {
            a.add("Paciente sem tipagem ABO/Rh nesta requisição" + (hemacias && !"O".equals(aboBolsa) ? " e a bolsa não é O." : "."));
        } else {
            if (!aboCompativel(produto, abo, aboBolsa)) {
                a.add((hemacias ? "ABO INCOMPATÍVEL: risco de reação hemolítica fatal" : "ABO não isogrupo para este hemocomponente")
                        + " (paciente " + abo + rh + ", bolsa " + aboBolsa + rhBolsa + ").");
            }
            if ("-".equals(rh) && "+".equals(rhBolsa) && !"PLASMA".equals(produto) && !"CRIO".equals(produto)) {
                a.add("Paciente Rh negativo recebendo bolsa Rh positivo.");
            }
        }
        if (hemacias) {
            if (amostra == null) {
                a.add("Sem amostra pré-transfusional registrada.");
            } else if (Duration.between(amostra, agora).toMinutes() > HORAS_AMOSTRA * 60L) {
                a.add("Amostra pré-transfusional com mais de 72 horas: colha outra.");
            }
            if (pai == null) a.add("Pesquisa de anticorpos irregulares não registrada.");
            if ("NAO_REALIZADA".equals(compatibilidade)) a.add("Prova de compatibilidade não realizada.");
            if ("INCOMPATIVEL".equals(compatibilidade)) a.add("Prova de compatibilidade INCOMPATÍVEL.");
        }
        if (validade.isBefore(agora)) a.add("Bolsa VENCIDA.");
        return a;
    }

    public static List<String> alertasInstalacao(LocalDateTime entregue, LocalDateTime validade, LocalDateTime inicio) {
        List<String> a = new ArrayList<>();
        if (validade.isBefore(inicio)) a.add("Bolsa VENCIDA.");
        if (entregue != null && Duration.between(entregue, inicio).toMinutes() > MINUTOS_PARA_INSTALAR) {
            a.add("Mais de 30 minutos desde a entrega da bolsa: consulte a agência transfusional antes de instalar.");
        }
        return a;
    }

    /** Sinais vitais durante a transfusao: o que levanta suspeita de reacao. */
    public static List<String> suspeitaReacao(Double tempInicial, Double temp, Integer pasInicial, Integer pas, Integer sat) {
        List<String> a = new ArrayList<>();
        if (tempInicial != null && temp != null && temp >= 38 && temp - tempInicial >= 1) {
            a.add("Febre com aumento de 1 °C ou mais: pare a transfusão, mantenha o acesso e chame o médico.");
        }
        if (pasInicial != null && pas != null && pasInicial - pas >= 30) {
            a.add("Queda de 30 mmHg ou mais na pressão sistólica: pare a transfusão e chame o médico.");
        }
        if (sat != null && sat < 90) a.add("Saturação abaixo de 90%: pare a transfusão e avalie TRALI ou sobrecarga.");
        return a;
    }
}
