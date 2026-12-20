package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaContagem;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;
import br.com.iv.enums.MomentoChecklistCirurgico;

class CirurgiaRegrasTest {

    private static final LocalDateTime H = LocalDateTime.of(2026, 12, 21, 8, 0);

    private static CirurgiaContagem contagem(String momento, String tipo, int qtd, boolean conforme) {
        CirurgiaContagem c = new CirurgiaContagem();
        c.setMomento(momento);
        c.setTipo(tipo);
        c.setQuantidade(qtd);
        c.setConforme(conforme);
        return c;
    }

    private static CirurgiaSrpaAvaliacao avaliacao(int item, Integer spo2, Integer dor, LocalDateTime quando) {
        CirurgiaSrpaAvaliacao a = new CirurgiaSrpaAvaliacao();
        a.atividade = a.respiracao = a.circulacao = a.consciencia = a.saturacao = item;
        a.aldrete = CirurgiaRegras.totalAldrete(a);
        a.spo2 = spo2;
        a.dor = dor;
        a.registradoEm = quando;
        return a;
    }

    @Test
    void recontagemResolveADivergenciaSemApagarARegistrada() {
        List<CirurgiaContagem> divergente = List.of(contagem("INICIAL", "COMPRESSA", 10, true), contagem("FINAL", "COMPRESSA", 9, false));
        assertEquals(1, CirurgiaRegras.pendenciasContagem(divergente).size());
        List<CirurgiaContagem> resolvida = List.of(divergente.get(0), divergente.get(1), contagem("FINAL", "COMPRESSA", 10, true));
        assertTrue(CirurgiaRegras.pendenciasContagem(resolvida).isEmpty());
    }

    @Test
    void todoItemContadoNoInicioPrecisaDeContagemFinal() {
        var p = CirurgiaRegras.pendenciasContagem(List.of(contagem("INICIAL", "COMPRESSA", 10, true),
                contagem("INICIAL", "AGULHA", 4, true), contagem("FINAL", "COMPRESSA", 10, true)));
        assertEquals(1, p.size());
        assertTrue(p.get(0).contains("agulha"));
        assertEquals(1, CirurgiaRegras.pendenciasContagem(List.of()).size());
    }

    @Test
    void altaDaRecuperacaoExigeAldreteSinaisEAvaliacaoRecente() {
        assertTrue(CirurgiaRegras.pendenciasAltaSrpa(avaliacao(2, 98, 1, H), "ENFERMARIA", H.plusMinutes(10)).isEmpty());
        assertEquals(1, CirurgiaRegras.pendenciasAltaSrpa(avaliacao(2, 98, 1, H), "ENFERMARIA", H.plusMinutes(45)).size());
        assertEquals(3, CirurgiaRegras.pendenciasAltaSrpa(avaliacao(1, 88, 7, H), "ENFERMARIA", H).size());
        assertEquals(1, CirurgiaRegras.pendenciasAltaSrpa(null, "ENFERMARIA", H).size());
        assertTrue(CirurgiaRegras.pendenciasAltaSrpa(null, "UTI", H).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> avaliacao(3, 98, 0, H));
    }

    @Test
    void jejumSegueOAnexoDaResolucaoDoCfm() {
        assertNull(CirurgiaRegras.avaliarJejum(null, null, null, H));
        assertEquals("", CirurgiaRegras.avaliarJejum(H.minusHours(8), "DIETA_GERAL", H.minusHours(2), H));
        assertFalse(CirurgiaRegras.avaliarJejum(H.minusHours(7), "DIETA_GERAL", null, H).isEmpty());
        assertEquals("", CirurgiaRegras.avaliarJejum(H.minusHours(4), "LEITE_MATERNO", null, H));
        assertFalse(CirurgiaRegras.avaliarJejum(H.minusHours(10), null, H.minusMinutes(90), H).isEmpty());
    }

    @Test
    void antibioticoTemJanelaDe60MinutosE120ParaInfusaoLenta() {
        assertTrue(CirurgiaRegras.antibioticoNoTempo("Cefazolina", H.minusMinutes(60), H));
        assertFalse(CirurgiaRegras.antibioticoNoTempo("Cefazolina", H.minusMinutes(61), H));
        assertTrue(CirurgiaRegras.antibioticoNoTempo("Vancomicina", H.minusMinutes(110), H));
        assertFalse(CirurgiaRegras.antibioticoNoTempo("Cefazolina", H.plusMinutes(5), H));
    }

    @Test
    void alergiaCruzaPorNomeEPorFamilia() {
        assertNotNull(CirurgiaPreparoService.alergiaAoAntibiotico(List.of("Penicilina"), "Cefazolina 2 g"));
        assertNotNull(CirurgiaPreparoService.alergiaAoAntibiotico(List.of("Vancomicina"), "Vancomicina"));
        assertNull(CirurgiaPreparoService.alergiaAoAntibiotico(List.of("Dipirona"), "Cefazolina"));
        assertNull(CirurgiaPreparoService.alergiaAoAntibiotico(List.of("Penicilina"), ""));
    }

    @Test
    void horarioDosMarcosRespeitaAOrdemDoAto() {
        Map<String, LocalDateTime> m = new HashMap<>();
        m.put("ENTRADA_SALA", H);
        m.put("FIM_CIRURGIA", H.plusHours(2));
        LocalDateTime agora = H.plusHours(5);
        assertNull(CirurgiaRegras.erroCronologia(m, "INICIO_CIRURGIA", H.plusMinutes(30), agora));
        assertNotNull(CirurgiaRegras.erroCronologia(m, "INICIO_CIRURGIA", H.minusMinutes(1), agora));
        assertNotNull(CirurgiaRegras.erroCronologia(m, "INICIO_CIRURGIA", H.plusHours(3), agora));
        assertNotNull(CirurgiaRegras.erroCronologia(m, "SAIDA_SALA", agora.plusHours(1), agora));
    }

    @Test
    void checklistSoFechaComTodosOsItensEIdentidadeNaoAdmiteNaoSeAplica() {
        Map<String, Object> r = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            r.put("item " + i, true);
        }
        assertFalse(CirurgiaExecucaoService.checklistCompleto(MomentoChecklistCirurgico.SIGN_IN, r));
        r.put("item 6", "NA");
        assertTrue(CirurgiaExecucaoService.checklistCompleto(MomentoChecklistCirurgico.SIGN_IN, r));
        r.put("item 5", false);
        assertFalse(CirurgiaExecucaoService.checklistCompleto(MomentoChecklistCirurgico.SIGN_IN, r));
        r.put("Paciente confirmou identidade, sitio, procedimento e consentimento", "NA");
        assertThrows(IllegalArgumentException.class, () -> CirurgiaExecucaoService.checklistCompleto(MomentoChecklistCirurgico.SIGN_IN, r));
    }

    @Test
    void consentimentoAnestesicoDispensadoNaUrgenciaENaAnestesiaLocal() {
        CirurgiaAgendamento c = new CirurgiaAgendamento();
        c.setCarater("ELETIVA");
        c.setTipoAnestesia("GERAL");
        assertTrue(CirurgiaPreparoService.exigido(c, "CONSENT_ANESTESICO"));
        c.setTipoAnestesia("LOCAL");
        assertFalse(CirurgiaPreparoService.exigido(c, "CONSENT_ANESTESICO"));
        assertTrue(CirurgiaPreparoService.exigido(c, "CONSENT_CIRURGICO"));
        c.setCarater("URGENCIA");
        assertFalse(CirurgiaPreparoService.exigido(c, "CONSENT_CIRURGICO"));
    }

    @Test
    void logMostraSoOQueMudouComAntesEDepois() {
        assertEquals("sala: Sala 1 -> Sala 2; UTI: não -> sim", CirurgiaRegras.diferencas(
                CirurgiaRegras.campos("sala", "Sala 1", "UTI", false, "porte", "2"),
                CirurgiaRegras.campos("sala", "Sala 2", "UTI", true, "porte", "2")));
    }

    @Test
    void medianaEPercentil() {
        assertNull(CirurgiaRegras.mediana(List.of()));
        assertEquals(60, CirurgiaRegras.mediana(List.of(90, 30, 60)));
        assertEquals(84, CirurgiaRegras.percentil(List.of(60, 70, 80, 90), 0.8));
    }
}
