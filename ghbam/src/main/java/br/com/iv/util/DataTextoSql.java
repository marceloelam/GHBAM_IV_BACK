package br.com.iv.util;

/**
 * Filtro de data em coluna gravada como texto (avaliacao.data).
 *
 * A coluna tem dois formatos misturados, 2026/12/30 e 2026-12-30. Converter a coluna (to_date, cast)
 * impede o uso do indice e le a tabela inteira; aqui quem e' convertido e' o parametro, nos dois formatos.
 * As expressoes de data devem ser do tipo date e nunca texto vindo da tela.
 */
public final class DataTextoSql {

    private static final String[] FORMATOS = { "YYYY/MM/DD", "YYYY-MM-DD" };

    private DataTextoSql() {
    }

    public static String igual(String coluna, String data) {
        return coluna + " IN (" + texto(data, FORMATOS[0]) + ", " + texto(data, FORMATOS[1]) + ")";
    }

    /** Inclui as duas pontas. Cada formato tem a sua faixa: '/' e '-' nao ordenam juntos. */
    public static String entre(String coluna, String inicio, String fim) {
        StringBuilder sql = new StringBuilder("(");
        for (int i = 0; i < FORMATOS.length; i++) {
            sql.append(i == 0 ? "" : " OR ").append(coluna).append(" BETWEEN ").append(texto(inicio, FORMATOS[i]))
                    .append(" AND ").append(texto(fim, FORMATOS[i]));
        }
        return sql.append(")").toString();
    }

    private static String texto(String data, String formato) {
        return "to_char(" + data + ", '" + formato + "')";
    }
}
