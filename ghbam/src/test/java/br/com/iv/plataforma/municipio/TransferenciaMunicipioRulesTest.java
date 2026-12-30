package br.com.iv.plataforma.municipio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class TransferenciaMunicipioRulesTest {

    @Test
    void controleIdentificaMunicipioEBamDeOrigem() {
        assertEquals("TRM330200-542354", TransferenciaMunicipioRules.controle("330200", 542354));
        assertTrue(TransferenciaMunicipioRules.controle("330200", Integer.MAX_VALUE).length() <= 40);
    }

    @Test
    void avaliadoSegueAFilaDoSetorDeDestino() {
        assertEquals(1, TransferenciaMunicipioRules.avaliadoNoDestino(true, 1));
        assertEquals(0, TransferenciaMunicipioRules.avaliadoNoDestino(true, 0)); // passa pela triagem
        assertEquals(0, TransferenciaMunicipioRules.avaliadoNoDestino(false, 1)); // senao some da fila do medico
        assertEquals(0, TransferenciaMunicipioRules.avaliadoNoDestino(false, 0));
    }

    @Test
    void pendentesVaoComoTextoSemHtml() {
        String t = TransferenciaMunicipioRules.anamneseDestino("CAB", "dor", List.of("LAB: <b>Hemograma</b>"));
        assertTrue(t.startsWith("CAB\n\ndor"));
        assertTrue(t.contains("PENDENTE NA ORIGEM"));
        assertTrue(t.endsWith("- LAB: Hemograma"));
        assertFalse(TransferenciaMunicipioRules.anamneseDestino("CAB", "dor", List.of()).contains("PENDENTE"));
    }

    @Test
    void listaGrandeCabeNaColunaEAvisaOCorte() {
        String t = TransferenciaMunicipioRules.anamneseDestino("C", "x".repeat(9000),
                Collections.nCopies(200, "MED: dipirona 1 g EV agora"));
        assertTrue(t.length() <= TransferenciaMunicipioRules.LIMITE_ANAMNESE);
        assertTrue(t.contains("lista cortada"));
    }
}
