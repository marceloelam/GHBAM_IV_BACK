package br.com.iv.controller;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Obito com investigacao obrigatoria pela vigilancia (Portaria GM/MS 1.119/2008 - materno e
 * mulher em idade fertil; Portaria GM/MS 72/2010 - infantil). So classifica: nao bloqueia o
 * sumario nem substitui a avaliacao da comissao de obito.
 */
final class ObitoInvestigacao {
    static final String MATERNO = "MATERNO";
    static final String MULHER_IDADE_FERTIL = "MULHER_IDADE_FERTIL";
    static final String INFANTIL = "INFANTIL";

    private static final List<DateTimeFormatter> FORMATOS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd-MM-yyyy"));
    private static final Pattern NUMERO = Pattern.compile("(\\d+)");

    private ObitoInvestigacao() {}

    static String classificar(String sexo, String idade, String dataNascimento, LocalDate dataObito, String periodoMulher) {
        boolean feminino = sexo != null && sexo.trim().toUpperCase(Locale.ROOT).startsWith("F");
        if (feminino && periodoGravidicoPuerperal(periodoMulher)) return MATERNO;
        Integer anos = anosCompletos(idade, dataNascimento, dataObito);
        if (anos == null) return null;
        if (anos < 1) return INFANTIL;
        if (feminino && anos >= 10 && anos <= 49) return MULHER_IDADE_FERTIL;
        return null;
    }

    /** "Na gravidez", "No parto", "No aborto", "Ate 42 dias..." e "De 43 dias a 1 ano apos o parto". */
    static boolean periodoGravidicoPuerperal(String periodo) {
        String p = semAcento(periodo);
        if (p.isEmpty() || p.contains("nao ocorreu") || p.contains("ignorado")) return false;
        return p.contains("gravidez") || p.contains("parto") || p.contains("aborto");
    }

    /** Pela data de nascimento quando houver; senao pelo texto da idade ("3 meses", "15 dias", "42"). */
    static Integer anosCompletos(String idade, String dataNascimento, LocalDate dataObito) {
        LocalDate nascimento = data(dataNascimento);
        if (nascimento != null) {
            LocalDate referencia = dataObito != null ? dataObito : LocalDate.now();
            if (!nascimento.isAfter(referencia)) return Period.between(nascimento, referencia).getYears();
        }
        String texto = semAcento(idade);
        if (texto.isEmpty()) return null;
        boolean temAno = texto.contains("ano");
        if (!temAno && (texto.contains("mes") || texto.contains("dia") || texto.contains("hora"))) return 0;
        Matcher m = NUMERO.matcher(texto);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    static LocalDate data(String valor) {
        if (valor == null || valor.isBlank()) return null;
        String limpo = valor.trim();
        if (limpo.length() > 10) limpo = limpo.substring(0, 10);
        for (DateTimeFormatter formato : FORMATOS) {
            try { return LocalDate.parse(limpo, formato); } catch (RuntimeException ignorado) { /* tenta o proximo */ }
        }
        return null;
    }

    private static String semAcento(String valor) {
        if (valor == null) return "";
        return Normalizer.normalize(valor, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }
}
