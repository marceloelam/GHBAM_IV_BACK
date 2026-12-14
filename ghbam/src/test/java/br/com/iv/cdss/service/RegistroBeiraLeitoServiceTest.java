package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.entity.RegistroBeiraLeito;

class RegistroBeiraLeitoServiceTest {

    @Test
    void compatibilidadeAboDeHemaciasEPlasmaEInversa() {
        assertNull(RegistroBeiraLeitoService.incompatibilidade("CH", "O-", "AB+"));
        assertNotNull(RegistroBeiraLeitoService.incompatibilidade("CH", "A+", "O+"));
        assertNull(RegistroBeiraLeitoService.incompatibilidade("PFC", "AB+", "O+"));
        assertNotNull(RegistroBeiraLeitoService.incompatibilidade("PFC", "O+", "A+"));
        assertNull(RegistroBeiraLeitoService.incompatibilidade("CP", "A+", "O+"));
    }

    @Test
    void somenteFrequenciaComIntervaloGeraHorario() {
        assertEquals(2, RegistroBeiraLeitoService.intervaloHoras("2/2h"));
        assertEquals(12, RegistroBeiraLeitoService.intervaloHoras("12 / 12 h"));
        assertEquals(24, RegistroBeiraLeitoService.intervaloHoras("Diário"));
        assertNull(RegistroBeiraLeitoService.intervaloHoras("Plantão"));
        assertNull(RegistroBeiraLeitoService.intervaloHoras("SOS"));
    }

    private static RegistroBeiraLeito registro(String grupo, String etapa, String dados) {
        RegistroBeiraLeito r = new RegistroBeiraLeito();
        r.setTipo("TRANSFUSAO");
        r.setGrupo(grupo);
        r.setEtapa(etapa);
        r.setDados(dados);
        return r;
    }

    @Test
    void terminoOuReacaoComInterrupcaoEncerra() {
        assertEquals(1, RegistroBeiraLeitoService.abertas(List.of(
                registro("a", "INICIO", "{}"), registro("a", "TERMINO", "{}"),
                registro("b", "INICIO", "{}"), registro("b", "REACAO", "{\"interrompida\":\"sim\"}"),
                registro("c", "INICIO", "{}"), registro("c", "REACAO", "{}")), "TRANSFUSAO").size());
    }
}
