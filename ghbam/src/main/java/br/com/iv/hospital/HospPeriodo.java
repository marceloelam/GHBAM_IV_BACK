package br.com.iv.hospital;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;

/** Periodo dos relatorios: padrao do primeiro dia do mes ate hoje. */
final class HospPeriodo {

    private HospPeriodo() {
    }

    static LocalDate de(String texto) {
        return ler(texto, LocalDate.now().withDayOfMonth(1));
    }

    static LocalDate ate(String texto) {
        return ler(texto, LocalDate.now());
    }

    static String competencia(String texto) {
        try {
            return (texto == null || texto.isBlank() ? YearMonth.now() : YearMonth.parse(texto)).toString();
        } catch (DateTimeException e) {
            throw HospErro.invalido("Competência inválida.");
        }
    }

    private static LocalDate ler(String texto, LocalDate padrao) {
        try {
            return texto == null || texto.isBlank() ? padrao : LocalDate.parse(texto);
        } catch (DateTimeException e) {
            throw HospErro.invalido("Período inválido.");
        }
    }
}
