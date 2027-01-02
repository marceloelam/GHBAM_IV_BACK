package br.com.iv.hospital;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HospitalRulesTest {

    private static final LocalDateTime AGORA = LocalDateTime.of(2027, 1, 2, 12, 0);

    @Test
    void hemaciasEPlasmaSeguemTabelasOpostas() {
        assertTrue(HemoRules.aboCompativel("HEMACIAS", "AB", "O"));
        assertFalse(HemoRules.aboCompativel("HEMACIAS", "O", "A"));
        assertTrue(HemoRules.aboCompativel("PLASMA", "O", "AB"));
        assertFalse(HemoRules.aboCompativel("PLASMA", "AB", "O"));
    }

    @Test
    void reservaCompletaNaoGeraAlerta() {
        assertTrue(HemoRules.alertasReserva("HEMACIAS", "A", "+", "NEGATIVA", AGORA.minusHours(2), "A", "+", AGORA.plusDays(5), "COMPATIVEL", AGORA).isEmpty());
    }

    @Test
    void amostraVenceEm72HorasERhNegativoAvisa() {
        List<String> a = HemoRules.alertasReserva("HEMACIAS", "A", "-", "NEGATIVA", AGORA.minusHours(73), "A", "+", AGORA.plusDays(5), "COMPATIVEL", AGORA);
        assertEquals(2, a.size(), a.toString());
    }

    @Test
    void limitesDaOmsNoPartograma() {
        var exames = List.of(new PartogramaRules.Exame(AGORA.minusHours(6), 5), new PartogramaRules.Exame(AGORA.minusHours(2), 5.5));
        assertNotNull(PartogramaRules.alertaDilatacao(exames, AGORA));
        assertNull(PartogramaRules.alertaDilatacao(exames, AGORA.minusMinutes(1)));
        assertNull(PartogramaRules.alertaExpulsivo(AGORA.minusMinutes(150), 0, AGORA));
        assertNotNull(PartogramaRules.alertaExpulsivo(AGORA.minusMinutes(150), 1, AGORA));
    }

    @Test
    void expulsivoNaoComecaDepoisDoNascimento() {
        assertTrue(PartogramaRules.expulsivoDepoisDoNascimento(AGORA, AGORA.minusDays(4)));
        assertFalse(PartogramaRules.expulsivoDepoisDoNascimento(AGORA.minusMinutes(20), AGORA));
        // Mesmo minuto vale, e sem uma das horas nao ha o que comparar.
        LocalDateTime minuto = AGORA.withSecond(0).withNano(0);
        assertFalse(PartogramaRules.expulsivoDepoisDoNascimento(minuto.plusSeconds(40), minuto));
        assertFalse(PartogramaRules.expulsivoDepoisDoNascimento(null, AGORA));
        assertFalse(PartogramaRules.expulsivoDepoisDoNascimento(AGORA, null));
    }

    @Test
    void ktvDeDaugirdas() {
        // R = 0,3; 4 h; 3 l em 70 kg: -ln(0,268) + 2,95 x 3 / 70.
        assertEquals(1.443, DialiseRules.ktv(100, 30, 4, 73, 70), 0.001);
        assertNull(DialiseRules.ktv(100, 120, 4, 73, 70));
        assertEquals(70, DialiseRules.urr(100, 30), 0.01);
    }

    @Test
    void dialisadorComSorologiaPositivaNaoReusa() {
        List<String> a = DialiseRules.alertasInicio("NEGATIVO", "POSITIVO", "NEGATIVO", LocalDate.of(2027, 1, 1), 2, 100, 79, true, 240, 2000, 70, LocalDate.of(2027, 1, 2));
        assertEquals(2, a.size(), a.toString());
    }

    @Test
    void aguaForaDoPadrao() {
        assertTrue(DialiseRules.agua(new BigDecimal("0.1"), BigDecimal.TEN, 49, new BigDecimal("0.25"), false, false).isEmpty());
        assertEquals(1, DialiseRules.agua(null, null, 150, null, null, false).size());
        assertEquals(1, DialiseRules.agua(null, null, 150, null, null, true).size());
    }

    @Test
    void dosesDeQuimioterapia() {
        assertEquals(1.73, QuimioRules.superficie(65, 166), 0.01);
        assertEquals(700, QuimioRules.dose("AUC", 5, 1.7, 60, 115.0), 0.001);
        assertEquals(750, QuimioRules.dose("AUC", 5, 1.7, 60, 300.0), 0.001);
        assertNull(QuimioRules.dose("AUC", 5, 1.7, 60, null));
        assertThrows(IllegalArgumentException.class, () -> QuimioRules.dose("X", 1, 1, 1, 1.0));
        assertTrue(QuimioRules.alertasDose("X", 100, 104, null, null, null, 1.7).isEmpty());
        assertEquals(1, QuimioRules.alertasDose("X", 100, 110, null, null, null, 1.7).size());
        assertEquals(36, QuimioterapiaService.idade("1990/05/10", LocalDate.of(2027, 1, 2)));
        assertEquals(36, QuimioterapiaService.idade("10-05-1990", LocalDate.of(2027, 1, 2)));
        assertNull(QuimioterapiaService.idade("sem data", LocalDate.of(2027, 1, 2)));
    }

    @Test
    void custoDoPacienteCresceComOsDiasDeLeito() {
        var apurado = new CustoRules.Trecho(500.0, "APURADO", 2, 10);
        assertEquals(new CustoRules.Estimativa(1000.0, 5000.0, 1000.0, 5000.0, "APURADO"), CustoRules.estimar(List.of(apurado), 50, 90));
        var informada = new CustoRules.Trecho(300.0, "INFORMADA", 1, 1);
        assertEquals(new CustoRules.Estimativa(1300.0, 5300.0, 1350.0, 5390.0, "INFORMADA"), CustoRules.estimar(List.of(apurado, informada), 50, 90));
        // Sem diaria, so o que foi lancado: nada de valor presumido.
        var semDiaria = new CustoRules.Trecho(null, null, 2, 3);
        assertEquals(new CustoRules.Estimativa(null, null, 50.0, 90.0, null), CustoRules.estimar(List.of(semDiaria), 50, 90));
        assertEquals("INFORMADA", CustoRules.estimar(List.of(apurado, semDiaria), 50, 90).origem());
    }

    @Test
    void diariaUsaOMesFechado() {
        var jan = java.time.YearMonth.of(2027, 1);
        assertEquals(jan.minusMonths(1), CustoRules.mesesDaDiaria(jan, jan).get(0));
        assertEquals(jan, CustoRules.mesesDaDiaria(jan, jan).get(3));
        assertEquals(jan.minusMonths(2), CustoRules.mesesDaDiaria(jan.minusMonths(2), jan).get(0));
    }

    @Test
    void rateioSequencialNaoPerdeNemDuplicaCusto() {
        var centros = List.of(new CustoRules.Centro(1, "ADMINISTRATIVO", 1), new CustoRules.Centro(2, "AUXILIAR", 1), new CustoRules.Centro(3, "FINAL", 1), new CustoRules.Centro(4, "FINAL", 1));
        Map<Long, Double> total = CustoRules.ratear(centros, Map.of(1L, 100.0, 2L, 50.0, 3L, 200.0),
                List.of(new CustoRules.Rateio(1, 2, 50), new CustoRules.Rateio(1, 3, 50), new CustoRules.Rateio(2, 3, 30), new CustoRules.Rateio(2, 4, 70)));
        assertEquals(350, total.values().stream().mapToDouble(Double::doubleValue).sum(), 0.001);
        assertEquals(70, total.get(4L), 0.001);
        assertFalse(CustoRules.podeRepassar(centros.get(2), centros.get(0)));
        assertFalse(CustoRules.podeRepassar(centros.get(1), centros.get(0)));
    }

    @Test
    void leHl7ComSpmEIgnoraHistograma() {
        var r = LabMensagem.ler("HL7", "\u000BMSH|^~\\&|A|B|||1||OUL^R22|9|P|2.5\rSPM|1|000123&X||SANG\rOBR|1||OUTRO\rOBX|1|NM|WBC^x||7.5|10*9/L|4-10|N\rOBX|2|ED|HIST||abc\r\u001C\r");
        assertEquals(1, r.size());
        assertEquals("000123", r.get(0).amostra());
        assertEquals("7.5", r.get(0).valor());
        assertTrue(LabMensagem.ack("MSH|^~\\&|A|B|||1||OUL^R22|9|P|2.5\r", true, null).contains("MSA|AA|9"));
    }

    @Test
    void leAstmEExigeCabecalho() {
        var r = LabMensagem.ler("ASTM", "H|\\^&|||X\rP|1\rO|1|0000000017||^^^GLU\rR|1|^^^GLU|98|mg/dL|70-99|N\rL|1|N");
        assertEquals(List.of(new LabMensagem.Resultado("0000000017", "GLU", "98", "mg/dL", "70-99", "N")), r);
        assertThrows(IllegalArgumentException.class, () -> LabMensagem.ler("ASTM", "R|1|^^^GLU|98"));
        assertThrows(IllegalArgumentException.class, () -> LabMensagem.ler("HL7", "lixo"));
    }

    @Test
    void codigoDaAmostraPegaTrocaDeDigito() {
        String c = LabInterfaceService.codigoAmostra(12);
        assertEquals(10, c.length());
        assertFalse(LabInterfaceService.codigoAmostra(13).endsWith(c.substring(9)));
    }

    @Test
    void avisoSoPassaComJustificativa() {
        assertNull(new Entrada(Map.of()).assumir(List.of()));
        HospErro e = assertThrows(HospErro.class, () -> new Entrada(Map.of("justificativa", "ok")).assumir(List.of("Alerta.")));
        assertEquals(409, e.status);
        assertEquals(List.of("Alerta."), e.avisos);
        assertTrue(new Entrada(Map.of("justificativa", "motivo escrito")).assumir(List.of("Alerta.")).contains("motivo escrito"));
    }

    private static String lido(String texto) {
        var a = GestacaoEscrita.ler(java.util.List.of(new GestacaoEscrita.Trecho(java.time.LocalDate.of(2026, 12, 30), null, texto)), java.time.LocalDate.of(2027, 1, 2));
        return a.gestacoes() + "/" + a.partos() + "/" + (a.igDias() == null ? null : a.igDias() / 7 + "+" + a.igDias() % 7);
    }

    @Test
    void leHorasDoPartoSoDentroDaJanela() {
        var dia = java.time.LocalDate.of(2026, 12, 28);
        var nasceu = dia.atTime(5, 36);
        var t = java.util.List.of(new GestacaoEscrita.Trecho(dia, java.time.LocalTime.of(1, 0), "Colo 3 cm. Sem indução do parto"),
                new GestacaoEscrita.Trecho(dia, java.time.LocalTime.of(2, 20), "TV: colo fino, 6cm, bolsa íntegra"),
                new GestacaoEscrita.Trecho(dia, java.time.LocalTime.of(8, 0), "Dilatação 10 cm. Indução do parto"));
        var p = GestacaoEscrita.lerParto(t, nasceu.minusHours(48), nasceu);
        assertEquals(dia.atTime(2, 20), p.faseAtiva());
        assertNull(p.bolsaRota());
        assertNull(p.inicio());
        assertNull(GestacaoEscrita.lerParto(t.subList(2, 3), nasceu.minusHours(48), nasceu).faseAtiva());
    }

    @Test
    void leGestacaoEscritaPelaEquipe() {
        // Escrito em 30/12: em 02/01 somam-se 3 dias.
        assertEquals("2/1/39+5", lido("Paciente G2P1A0, IG 39s2d, em TP"));
        assertEquals("3/2/40+0", lido("G3 P2 (2PN) A0 - IG: 39+4 (USG)"));
        assertEquals("1/0/38+3", lido("Gesta: 1 Para: 0 Aborto: 0 IG (sem./dias): 38"));
        assertEquals("2/1/null", lido("GII PI A0"));
        assertEquals("2/1/39+3", lido("Puérpera G2P2A0, idade gestacional de 39 semanas"));
        assertEquals("3/1/38+4", lido("G3P1A1. IG 38 semanas e 1 dia"));
        assertEquals("null/null/40+0", lido("DUM: 28/03/2026"));
        assertEquals("null/null/40+0", lido("DPP 02/01/27"));
        // Nada disto e paridade nem idade gestacional.
        assertEquals("null/null/null", lido("G1 P INTERNADA. SG 5% PA 120x80. IG pela USG de 25/05/2026. IG corrigida 36 semanas"));
        assertEquals("null/null/null", lido(null));
    }

    @Test
    void enxovalDoAlmoxarifadoSomaSoADiferenca() {
        java.math.BigDecimal zero = java.math.BigDecimal.ZERO;
        java.math.BigDecimal tres = new java.math.BigDecimal("3.000");
        assertEquals(30, LavanderiaService.pecasDaEntrega(zero, tres, 10));
        assertEquals(0, LavanderiaService.pecasDaEntrega(tres, tres, 10));
        assertEquals(-20, LavanderiaService.pecasDaEntrega(tres, java.math.BigDecimal.ONE, 10));
        assertEquals(1, LavanderiaService.pecasDaEntrega(zero, new java.math.BigDecimal("1.5"), 1));
    }
}
