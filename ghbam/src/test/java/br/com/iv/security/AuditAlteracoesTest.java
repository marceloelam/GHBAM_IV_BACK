package br.com.iv.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class AuditAlteracoesTest {

    @Test
    void mostraAntesEDepoisSoDoQueMudou() {
        String[] nomes = { "local", "disponivel", "excluido", "senha", "cpf" };
        assertEquals("alterou LocalCenso #5 \"UTI 01\" [disponivel: sim → não, senha: alterado, cpf: alterado]",
                AuditAlteracoes.descrever("alterou", "LocalCenso", 5, "UTI 01",
                        new Object[] { "UTI 01", false, false, "nova", "222" },
                        new Object[] { "UTI 01", true, null, "velha", "111" }, nomes));
        assertNull(AuditAlteracoes.descrever("alterou", "LocalCenso", 5, "",
                new Object[] { "A", false }, new Object[] { "A", null }, new String[] { "local", "excluido" }));
    }

    @Test
    void textoLongoNaoVaiParaOLog() {
        String texto = "x".repeat(200);
        assertEquals("criou Evolucao [evolucao: (texto, 200 caracteres)]",
                AuditAlteracoes.descrever("criou", "Evolucao", null, "", new Object[] { texto }, null,
                        new String[] { "evolucao" }));
    }

    @Test
    void resumeOCorpoSemSegredos() {
        byte[] corpo = "{\"local\":\"A|B\",\"pwd\":\"123\",\"setorCenso\":{\"idsetorcenso\":3},\"itens\":[1,2],\"x\":null}"
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("local: A/B, pwd: informado, setorCenso {idsetorcenso: 3}, itens: 2 item(ns)",
                AuditAlteracoes.resumirCorpo(new ObjectMapper(), corpo));
    }

    @Test
    void avisaQuantosRegistrosFicaramDeFora() {
        assertTrue(AuditAlteracoes.juntar(Collections.nCopies(20, "criou X")).endsWith("e mais 8 registro(s)"));
    }
}
