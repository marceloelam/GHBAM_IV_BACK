package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import br.com.iv.entity.CirurgiaContagem;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;

/**
 * Regras do centro cirurgico sem banco e sem tela, para poderem ser testadas.
 *
 * Fontes: Resolucao CFM 2.174/2017 (ato anestesico e SRPA), Protocolo para Cirurgia Segura
 * (MS/Anvisa/Fiocruz, 2013) e indice de Aldrete e Kroulik.
 */
public final class CirurgiaRegras {

    private CirurgiaRegras() {
    }

    static final int ALDRETE_ALTA = 9;
    static final int SPO2_MINIMA_ALTA = 92;
    static final int DOR_MAXIMA_ALTA = 3;
    /** Avaliacao mais velha que isto nao sustenta a alta da SRPA. */
    static final int VALIDADE_AVALIACAO_MIN = 30;

    /** Ordem dos marcos na sala. O fim da anestesia corre em paralelo e so depende do inicio dela. */
    private static final List<String> ORDEM = List.of("ENTRADA_SALA", "INICIO_ANESTESIA", "INICIO_CIRURGIA",
            "FIM_CIRURGIA", "SAIDA_SALA", "INICIO_LIMPEZA", "FIM_LIMPEZA");

    static boolean sobrepoe(LocalDateTime iniA, LocalDateTime fimA, LocalDateTime iniB, LocalDateTime fimB) {
        return iniA.isBefore(fimB) && fimA.isAfter(iniB);
    }

    /** Horario coerente com os marcos ja registrados; devolve o problema ou null. */
    static String erroCronologia(Map<String, LocalDateTime> marcos, String marco, LocalDateTime horario,
            LocalDateTime agora) {
        if (horario.isAfter(agora.plusMinutes(1))) {
            return "O horário informado esta no futuro.";
        }
        if ("FIM_ANESTESIA".equals(marco)) {
            LocalDateTime inicio = marcos.get("INICIO_ANESTESIA");
            return inicio != null && horario.isBefore(inicio) ? "O fim da anestesia não pode ser antes do início." : null;
        }
        if ("INICIO_ANESTESIA".equals(marco) && marcos.get("FIM_ANESTESIA") != null
                && horario.isAfter(marcos.get("FIM_ANESTESIA"))) {
            return "O início da anestesia não pode ser depois do fim.";
        }
        int posicao = ORDEM.indexOf(marco);
        for (int i = 0; i < ORDEM.size(); i++) {
            LocalDateTime outro = marcos.get(ORDEM.get(i));
            if (outro == null || i == posicao) {
                continue;
            }
            if (i < posicao && horario.isBefore(outro)) {
                return "Horário anterior a " + rotuloMarco(ORDEM.get(i)) + ".";
            }
            if (i > posicao && horario.isAfter(outro)) {
                return "Horário posterior a " + rotuloMarco(ORDEM.get(i)) + ".";
            }
        }
        return null;
    }

    static String rotuloMarco(String marco) {
        return switch (marco) {
            case "ENTRADA_SALA" -> "entrada em sala";
            case "INICIO_ANESTESIA" -> "início da anestesia";
            case "FIM_ANESTESIA" -> "fim da anestesia";
            case "INICIO_CIRURGIA" -> "incisão";
            case "FIM_CIRURGIA" -> "fim da cirurgia";
            case "SAIDA_SALA" -> "saída de sala";
            case "INICIO_LIMPEZA" -> "início da limpeza";
            case "FIM_LIMPEZA" -> "fim da limpeza";
            default -> marco;
        };
    }

    /**
     * Pendencias da contagem. Vale sempre a ULTIMA contagem final de cada item: a recontagem que
     * resolveu a divergencia substitui a anterior, sem apagar o registro dela.
     */
    static List<String> pendenciasContagem(List<CirurgiaContagem> contagens) {
        Map<String, CirurgiaContagem> inicial = new LinkedHashMap<>();
        Map<String, CirurgiaContagem> fim = new LinkedHashMap<>();
        for (CirurgiaContagem c : contagens) {
            if ("INICIAL".equals(c.getMomento())) {
                inicial.put(c.getTipo(), c);
            } else if ("FINAL".equals(c.getMomento())) {
                fim.put(c.getTipo(), c);
            }
        }
        List<String> pendencias = new ArrayList<>();
        if (fim.isEmpty()) {
            pendencias.add("Registrar a contagem final de compressas e instrumentais.");
            return pendencias;
        }
        for (String tipo : inicial.keySet()) {
            if (!fim.containsKey(tipo)) {
                pendencias.add("Registrar a contagem final de " + tipo.toLowerCase(Locale.ROOT) + ".");
            }
        }
        for (CirurgiaContagem c : fim.values()) {
            if (!c.isConforme()) {
                pendencias.add("Resolver a divergência da contagem final de " + c.getTipo().toLowerCase(Locale.ROOT) + ".");
            }
        }
        return pendencias;
    }

    static int totalAldrete(CirurgiaSrpaAvaliacao a) {
        for (int item : new int[] { a.atividade, a.respiracao, a.circulacao, a.consciencia, a.saturacao }) {
            if (item < 0 || item > 2) {
                throw new IllegalArgumentException("Cada item do Aldrete vale 0, 1 ou 2.");
            }
        }
        return a.atividade + a.respiracao + a.circulacao + a.consciencia + a.saturacao;
    }

    /** O que falta para a alta da SRPA. UTI recebe o paciente ainda monitorizado, entao nao exige o escore. */
    static List<String> pendenciasAltaSrpa(CirurgiaSrpaAvaliacao ultima, String destino, LocalDateTime agora) {
        List<String> p = new ArrayList<>();
        if ("UTI".equals(destino) || "OBITO".equals(destino) || "SALA_CIRURGICA".equals(destino)) {
            return p;
        }
        if (ultima == null) {
            p.add("nenhuma avaliação registrada na recuperação");
            return p;
        }
        if (Duration.between(ultima.registradoEm, agora).toMinutes() > VALIDADE_AVALIACAO_MIN) {
            p.add("última avaliação tem mais de " + VALIDADE_AVALIACAO_MIN + " minutos");
        }
        if (ultima.aldrete < ALDRETE_ALTA) {
            p.add("Aldrete " + ultima.aldrete + " (mínimo " + ALDRETE_ALTA + ")");
        }
        if (ultima.spo2 != null && ultima.spo2 < SPO2_MINIMA_ALTA) {
            p.add("saturação " + ultima.spo2 + "% (mínimo " + SPO2_MINIMA_ALTA + "%)");
        }
        if (ultima.dor != null && ultima.dor > DOR_MAXIMA_ALTA) {
            p.add("dor " + ultima.dor + "/10 sem controle");
        }
        if (ultima.nausea) {
            p.add("náusea ou vômito sem controle");
        }
        if (ultima.sangramento) {
            p.add("sangramento ativo");
        }
        return p;
    }

    /** 15 em 15 minutos na primeira hora, 30 em 30 na segunda, depois de hora em hora. */
    static int intervaloAvaliacaoSrpa(long minutosNaSrpa) {
        return minutosNaSrpa < 60 ? 15 : minutosNaSrpa < 120 ? 30 : 60;
    }

    /** Horas de jejum do Anexo II da Resolucao CFM 2.174/2017. */
    static int horasJejum(String tipoAlimento) {
        return switch (tipoAlimento == null ? "" : tipoAlimento) {
            case "LEITE_MATERNO" -> 4;
            case "LEITE_FORMULA", "REFEICAO_LEVE" -> 6;
            default -> 8;
        };
    }

    /** Devolve o problema do jejum na hora de referencia, "" se cumprido e null se nada foi informado. */
    static String avaliarJejum(LocalDateTime alimento, String tipoAlimento, LocalDateTime liquido,
            LocalDateTime referencia) {
        if (alimento == null && liquido == null) {
            return null;
        }
        List<String> faltas = new ArrayList<>();
        if (alimento == null) {
            faltas.add("falta informar a última refeição");
        } else if (alimento.plusHours(horasJejum(tipoAlimento)).isAfter(referencia)) {
            faltas.add("alimento exige " + horasJejum(tipoAlimento) + " h de jejum, liberado a partir de "
                    + hora(alimento.plusHours(horasJejum(tipoAlimento))));
        }
        if (liquido != null && liquido.plusHours(2).isAfter(referencia)) {
            faltas.add("líquido claro exige 2 h, liberado a partir de " + hora(liquido.plusHours(2)));
        }
        return String.join("; ", faltas);
    }

    /** Vancomicina e quinolonas infundem devagar: janela de 120 minutos; os demais, 60. */
    static int janelaAntibiotico(String nome) {
        String n = nome == null ? "" : nome.toLowerCase(Locale.ROOT);
        return n.contains("vanco") || n.contains("floxacin") ? 120 : 60;
    }

    /** Minutos entre a dose e a incisao dentro da janela. */
    static boolean antibioticoNoTempo(String nome, LocalDateTime dose, LocalDateTime incisao) {
        long min = Duration.between(dose, incisao).toMinutes();
        return min >= 0 && min <= janelaAntibiotico(nome);
    }

    static Integer mediana(List<Integer> valores) {
        return percentil(valores, 0.5);
    }

    static Integer percentil(List<Integer> valores, double p) {
        if (valores == null || valores.isEmpty()) {
            return null;
        }
        int[] v = valores.stream().mapToInt(Integer::intValue).sorted().toArray();
        double pos = p * (v.length - 1);
        int base = (int) Math.floor(pos);
        double resto = pos - base;
        return (int) Math.round(base + 1 < v.length ? v[base] + resto * (v[base + 1] - v[base]) : v[base]);
    }

    /** "campo: antes -> depois" so do que mudou. */
    static String diferencas(Map<String, Object> antes, Map<String, Object> depois) {
        List<String> mudou = new ArrayList<>();
        depois.forEach((campo, novo) -> {
            String a = valor(antes.get(campo));
            String d = valor(novo);
            if (!a.equals(d)) {
                mudou.add(campo + ": " + (a.isEmpty() ? "(vazio)" : a) + " -> " + (d.isEmpty() ? "(vazio)" : d));
            }
        });
        return String.join("; ", mudou);
    }

    /** "campo: valor" só do que foi preenchido. */
    static String descrever(Map<String, Object> campos) {
        List<String> r = new ArrayList<>();
        campos.forEach((campo, v) -> {
            if (!valor(v).isEmpty()) {
                r.add(campo + ": " + valor(v));
            }
        });
        return String.join("; ", r);
    }

    static String valor(Object o) {
        if (o == null) {
            return "";
        }
        if (o instanceof Boolean b) {
            return b ? "sim" : "não";
        }
        if ("NA".equals(o)) {
            return "não se aplica";
        }
        if (o instanceof LocalDateTime d) {
            return hora(d);
        }
        return String.valueOf(o).trim();
    }

    static String hora(LocalDateTime d) {
        return d.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
    }

    static Map<String, Object> campos(Object... pares) {
        if (pares.length % 2 != 0) {
            throw new IllegalArgumentException("pares incompletos: " + Arrays.toString(pares));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) {
            m.put(String.valueOf(pares[i]), pares[i + 1]);
        }
        return m;
    }
}
