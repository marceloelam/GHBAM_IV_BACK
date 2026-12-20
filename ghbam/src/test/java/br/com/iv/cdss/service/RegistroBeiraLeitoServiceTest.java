package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.entity.RegistroBeiraLeito;
import br.com.iv.entity.SaeEnfermagem;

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

    private static SaeEnfermagem sae(String uuid, int dia, String tipo, String prescricoes) {
        SaeEnfermagem s = new SaeEnfermagem();
        s.setUuid(uuid);
        s.setData(java.time.LocalDate.of(2026, 12, dia));
        s.setTipoSae(tipo);
        s.setPrescricoesJson(prescricoes);
        return s;
    }

    private static List<String> vigentes(SaeEnfermagem... saes) {
        return RegistroBeiraLeitoService.vigentes(List.of(saes)).stream().map(SaeEnfermagem::getUuid).toList();
    }

    @Test
    void rascunhoSemPrescricaoNaoApagaOsCuidadosDaSaeAnterior() {
        String itens = "[{\"uuid\":\"p1\"}]";
        assertEquals(List.of("ontem"), vigentes(sae("hoje", 20, "GERAL", "[]"), sae("ontem", 19, "GERAL", itens)));
        assertEquals(List.of("hoje"), vigentes(sae("hoje", 20, "GERAL", itens), sae("ontem", 19, "GERAL", itens)));
        // Retificacao (mais nova primeiro) substitui a original; tipos diferentes no mesmo dia valem juntos.
        assertEquals(List.of("v2", "cti"), vigentes(sae("v2", 20, "GERAL", itens), sae("v1", 20, "GERAL", itens), sae("cti", 20, "CTI", itens)));
        assertEquals(List.of(), vigentes(sae("hoje", 20, "GERAL", null)));
    }

    @Test
    void logDoCuidadoDizOQueFoiFeito() {
        assertEquals("registrou como realizado o cuidado \"Mudar decúbito\"",
                RegistroBeiraLeitoService.textoLog("CUIDADO", "FEITO", java.util.Map.of("descricao", "Mudar decúbito")));
        assertEquals("registrou como NÃO REALIZADO o cuidado \"Banho\", justificativa: \"recusa\"",
                RegistroBeiraLeitoService.textoLog("CUIDADO", "NAO_REALIZADO", java.util.Map.of("descricao", "Banho", "justificativa", "recusa")));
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
