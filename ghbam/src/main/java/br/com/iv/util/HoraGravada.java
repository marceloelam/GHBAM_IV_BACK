package br.com.iv.util;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * Hora de uma coluna TIMESTAMP (sem fuso) exatamente como esta gravada, lida por SQL nativo do Hibernate.
 *
 * <p>Por que existe: o backend roda com {@code quarkus.hibernate-orm.jdbc.timezone=UTC} e a JVM em
 * America/Sao_Paulo. Entidades JPA gravam a hora em UTC, mas colunas preenchidas pelo proprio banco
 * ({@code DEFAULT now()}, {@code LOCALTIMESTAMP}, {@code set x = now()}) guardam a hora local. Quando o
 * SQL nativo le essas colunas, o driver entrega o valor como se fosse UTC e {@code Timestamp.toLocalDateTime()}
 * o converte para o fuso da JVM: a tela mostra 3 horas a menos (e o dia anterior de madrugada).
 *
 * <p>Use {@link #de(Object)} SOMENTE para colunas gravadas pelo banco. Coluna gravada por entidade JPA
 * (ex.: {@code @PrePersist LocalDateTime.now()}) ja chega certa com {@code toLocalDateTime()}.
 * Alternativa equivalente no SQL: {@code CAST(coluna AS text)}.
 */
public final class HoraGravada {

    private HoraGravada() {
    }

    /** Hora gravada na coluna, ou null quando o valor nao e data/hora. */
    public static LocalDateTime de(Object valor) {
        if (valor instanceof java.sql.Timestamp t) {
            return t.toInstant().atZone(ZoneOffset.UTC).toLocalDateTime();
        }
        if (valor instanceof LocalDateTime ldt) {
            // O Hibernate ja converteu o "UTC" para o fuso da JVM: desfaz para voltar a hora gravada.
            return ldt.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        if (valor instanceof OffsetDateTime o) {
            return o.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        return null;
    }

    /** Mesmo que {@link #de(Object)}, em ISO sem nanos ("aaaa-MM-ddTHH:mm:ss"); null quando vazio. */
    public static String iso(Object valor) {
        LocalDateTime dt = de(valor);
        return dt == null ? null : dt.withNano(0).toString();
    }
}
