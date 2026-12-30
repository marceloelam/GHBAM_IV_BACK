package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ObitoPacienteServiceTest {

    private static Object[] linha(int pid, Integer bam, String fonte, String data, Integer posterior) {
        return new Object[] { pid, bam, "UPA", fonte, data, null, posterior };
    }

    @Test
    void umRegistroPorPacienteComAMelhorFontePrimeiro() {
        List<Map<String, Object>> r = ObitoPacienteService.resumir(List.of(
                linha(1, 10, "Resumo de alta", "2026-05-01", null),
                linha(1, 10, "Saída do leito (censo)", "2026-05-02", null),
                linha(2, null, "Cadastro do paciente", null, null)));
        assertEquals(2, r.size());
        assertEquals("Resumo de alta", r.get(0).get("titulo"));
        assertEquals("2026-05-01", r.get(0).get("data"));
        assertEquals(List.of("Resumo de alta", "Saída do leito (censo)"), r.get(0).get("fontes"));
        assertEquals("Cadastro do paciente", r.get(1).get("titulo"));
    }

    @Test
    void obitoConsistenteExigeJustificativaEscrita() {
        Map<String, Object> obito = Map.of("divergente", false);
        assertTrue(ObitoPacienteService.exigeJustificativa(obito, null));
        assertTrue(ObitoPacienteService.exigeJustificativa(obito, "ok"));
        assertFalse(ObitoPacienteService.exigeJustificativa(obito, "Paciente presente, homônimo"));
    }

    @Test
    void semObitoOuComAtendimentoPosteriorNaoTrava() {
        assertFalse(ObitoPacienteService.exigeJustificativa(null, null));
        assertFalse(ObitoPacienteService.exigeJustificativa(new HashMap<>(Map.of("divergente", true)), null));
        assertEquals(true, ObitoPacienteService.resumir(java.util.Collections.singletonList(
                linha(3, 20, "Saída do leito (censo)", "2023-01-01", 99))).get(0).get("divergente"));
    }

    @Test
    void natimortoNaoMarcaAMaeEIdsInvalidosSaoIgnorados() {
        assertEquals(3, ObitoPacienteService.SQL_OBITOS.split("NOT LIKE '%NATIMORTO%'", -1).length - 1);
        assertEquals(List.of(5, 7), ObitoPacienteService.lerIds("5, x,7,-1,1;drop"));
        assertTrue(ObitoPacienteService.lerIds(null).isEmpty());
    }
}
