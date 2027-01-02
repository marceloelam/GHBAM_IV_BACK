package br.com.iv.odontologia;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OdontologiaRulesTest {
    private static final String MOTIVO = "Ficha aberta no paciente errado";

    @Test
    void cancelaFichaAbertaPeloAutorOuPelaAdministracao() {
        OdontologiaRules.exigirCancelavel("RASCUNHO", "100", " 100 ", false, MOTIVO);
        OdontologiaRules.exigirCancelavel("RASCUNHO", "100", "200", true, MOTIVO);
        assertThrows(IllegalStateException.class,
                () -> OdontologiaRules.exigirCancelavel("RASCUNHO", "100", "200", false, MOTIVO));
        assertThrows(IllegalStateException.class,
                () -> OdontologiaRules.exigirCancelavel("RASCUNHO", "", "", false, MOTIVO));
    }

    @Test
    void naoCancelaFichaFinalizadaNemJaCanceladaNemSemMotivo() {
        assertThrows(IllegalStateException.class,
                () -> OdontologiaRules.exigirCancelavel("ASSINADO", "100", "100", true, MOTIVO));
        assertThrows(IllegalStateException.class,
                () -> OdontologiaRules.exigirCancelavel("CANCELADO", "100", "100", true, MOTIVO));
        assertThrows(IllegalArgumentException.class,
                () -> OdontologiaRules.exigirCancelavel("RASCUNHO", "100", "100", true, "   erro   "));
        assertThrows(IllegalArgumentException.class,
                () -> OdontologiaRules.exigirCancelavel("RASCUNHO", "100", "100", true, null));
        assertThrows(IllegalStateException.class, () -> OdontologiaRules.exigirEditavel("CANCELADO"));
    }

    @Test
    void soEstornaProducaoQueAindaNaoSaiu() {
        assertTrue(OdontologiaRules.estornoPermitido(null, null, null, null));
        assertTrue(OdontologiaRules.estornoPermitido(false, false, " ", "ABERTA"));
        assertFalse(OdontologiaRules.estornoPermitido(true, false, null, "ABERTA"));
        assertFalse(OdontologiaRules.estornoPermitido(false, true, null, "ABERTA"));
        assertFalse(OdontologiaRules.estornoPermitido(false, false, "12", "ABERTA"));
        assertFalse(OdontologiaRules.estornoPermitido(false, false, null, "FECHADA"));
        assertFalse(OdontologiaRules.estornoPermitido(false, false, null, "TRANSMITIDA"));
    }

    @Test
    void deveGerarNumeroVitalicioComAnoDeCriacao() {
        assertEquals("2026-000123", OdontologiaRules.numeroProntuario(2026, 123));
    }

    @Test
    void reconheceNumeracaoFdiPermanenteEDecidua() {
        assertTrue(OdontologiaRules.numeroFdiValido(11));
        assertTrue(OdontologiaRules.numeroFdiValido(48));
        assertTrue(OdontologiaRules.numeroFdiValido(51));
        assertTrue(OdontologiaRules.numeroFdiValido(85));
        assertFalse(OdontologiaRules.numeroFdiValido(19));
        assertFalse(OdontologiaRules.numeroFdiValido(99));
    }

    @Test
    void bloqueiaEdicaoDepoisDaAssinatura() {
        assertThrows(IllegalStateException.class, () -> OdontologiaRules.exigirEditavel("ASSINADO"));
        assertThrows(IllegalStateException.class, () -> OdontologiaRules.exigirEditavel("ADENDO"));
        OdontologiaRules.exigirEditavel("RASCUNHO");
    }

    @Test
    void validaFacesECondicoesClinicas() {
        assertTrue(OdontologiaRules.faceValida("OCLUSAL"));
        assertTrue(OdontologiaRules.faceValida("DENTE_INTEIRO"));
        assertFalse(OdontologiaRules.faceValida("SUPERIOR"));
        assertTrue(OdontologiaRules.condicaoValida("CARIE"));
        assertFalse(OdontologiaRules.condicaoValida("QUALQUER"));
    }
}
