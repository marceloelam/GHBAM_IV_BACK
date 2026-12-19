package br.com.iv.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Regras do teste rapido, sem banco. HIV fica fora por sigilo; sifilis e hepatite C tambem, porque o anticorpo
 * reagente pode ser de infeccao antiga e viraria confirmacao indevida na vigilancia.
 */
public final class TesteRapidoRegra {

    private TesteRapidoRegra() {}

    /** Os nomes precisam citar a doenca como em EvidenciaCasoEpidemiologico. */
    public static final Map<String, String> TESTES = new LinkedHashMap<>();
    static {
        TESTES.put("DENGUE_NS1", "Dengue NS1");
        TESTES.put("DENGUE_IGM", "Dengue IgM");
        TESTES.put("COVID_ANTIGENO", "COVID-19 antígeno");
        TESTES.put("INFLUENZA_ANTIGENO", "Influenza antígeno");
    }
    private static final Set<String> RESULTADOS = Set.of("REAGENTE", "NAO_REAGENTE", "INVALIDO");
    private static final int DIAS_RETROATIVOS = 30;

    /** Mensagem de erro, ou null quando pode gravar. */
    public static String validar(String teste, String resultado, String data, String lote, LocalDate hoje) {
        if (!TESTES.containsKey(teste)) return "Escolha o teste realizado.";
        if (!RESULTADOS.contains(resultado)) return "Escolha o resultado do teste.";
        if (lote != null && lote.length() > 40) return "O lote pode ter até 40 caracteres.";
        LocalDate dia;
        try {
            dia = LocalDate.parse(data == null ? "" : data);
        } catch (DateTimeParseException e) {
            return "Informe a data do teste.";
        }
        if (dia.isAfter(hoje)) return "A data do teste não pode ser futura.";
        if (dia.isBefore(hoje.minusDays(DIAS_RETROATIVOS))) return "A data do teste não pode passar de " + DIAS_RETROATIVOS + " dias atrás.";
        return null;
    }
}
