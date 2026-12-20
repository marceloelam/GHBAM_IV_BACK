package br.com.iv.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.TreeMap;

/**
 * Regras puras do "dia de balanço": começa às 08:00 da data de competência e termina
 * às 07:59 do dia seguinte. {@code dataRegistro} guarda sempre a data REAL do calendário
 * (yyyy/MM/dd); a competência é derivada dela com a hora.
 */
public final class BalancoHidricoDia {

    public static final int HORA_INICIO = 8;
    private static final DateTimeFormatter GRAVACAO = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private BalancoHidricoDia() {
    }

    /** Data de calendário de um lançamento feito na folha da competência. Nunca no futuro. */
    public static String dataRegistro(LocalDate competencia, String hora, LocalDate hoje) {
        LocalDate real = antesDoInicio(hora) ? competencia.plusDays(1) : competencia;
        // Tela antiga aberta de madrugada manda a data de hoje para um lançamento desta madrugada.
        if (real.isAfter(hoje) && !competencia.isAfter(hoje)) real = competencia;
        return real.format(GRAVACAO);
    }

    public static LocalDate competencia(String dataRegistro, String hora) {
        LocalDate real = parse(dataRegistro);
        if (real == null) return null;
        return antesDoInicio(hora) ? real.minusDays(1) : real;
    }

    public static LocalDate parse(String data) {
        if (data == null || data.isBlank()) return null;
        String texto = data.trim().replace('/', '-');
        try {
            return LocalDate.parse(texto.length() > 10 ? texto.substring(0, 10) : texto);
        } catch (Exception e) {
            return null;
        }
    }

    public record Lancamento(String dataRegistro, String hora, String tipo, double volumeMl) {
    }

    /** folha -> [entradas, saídas, diurese]. Regra única da tela do balanço e do histórico do paciente. */
    public static TreeMap<LocalDate, double[]> somarPorDia(List<Lancamento> entradas, List<Lancamento> saidas) {
        TreeMap<LocalDate, double[]> dias = new TreeMap<>();
        for (Lancamento e : entradas) {
            LocalDate dia = competencia(e.dataRegistro(), e.hora());
            if (dia != null) dias.computeIfAbsent(dia, k -> new double[3])[0] += e.volumeMl();
        }
        for (Lancamento s : saidas) {
            LocalDate dia = competencia(s.dataRegistro(), s.hora());
            if (dia == null) continue;
            double[] total = dias.computeIfAbsent(dia, k -> new double[3]);
            total[1] += s.volumeMl();
            if (ehUrina(s.tipo())) total[2] += s.volumeMl();
        }
        return dias;
    }

    public static boolean ehUrina(String tipo) {
        return tipo != null && tipo.trim().toUpperCase().contains("URINA");
    }

    private static boolean antesDoInicio(String hora) {
        if (hora == null || !hora.trim().matches("\\d{1,2}:\\d{2}.*")) return false;
        return Integer.parseInt(hora.trim().split(":")[0]) < HORA_INICIO;
    }
}
