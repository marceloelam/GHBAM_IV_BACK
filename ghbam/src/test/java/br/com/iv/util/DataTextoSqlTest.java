package br.com.iv.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DataTextoSqlTest {

    @Test
    void igualProcuraOsDoisFormatosSemConverterAColuna() {
        assertEquals("a.data IN (to_char(CURRENT_DATE, 'YYYY/MM/DD'), to_char(CURRENT_DATE, 'YYYY-MM-DD'))",
                DataTextoSql.igual("a.data", "CURRENT_DATE"));
    }

    @Test
    void entreUsaUmaFaixaPorFormatoEntreParenteses() {
        assertEquals("(data BETWEEN to_char(:i, 'YYYY/MM/DD') AND to_char(:f, 'YYYY/MM/DD')"
                + " OR data BETWEEN to_char(:i, 'YYYY-MM-DD') AND to_char(:f, 'YYYY-MM-DD'))",
                DataTextoSql.entre("data", ":i", ":f"));
    }
}
