package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.p;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HospHistoricoServiceTest {

    @Test
    void partogramaLevaAvaliacoesAlertasEAnuladas() {
        Map<String, Object> e = HospHistoricoService.partograma(
                p("id", 7L, "bam", 10, "unidade", "HMA", "status", "ENCERRADO", "desfecho", "VAGINAL", "gestacoes", 2, "partos", 1, "ig_semanas", 39, "ig_dias", 2, "inicio", "ESPONTANEO",
                        "inicio_fase_ativa", "2027-01-02T08:05", "criado_por", "Enf. Ana", "peso_rn", 3200, "sexo_rn", "FEMININO", "apgar1", 0),
                List.of(p("momento", "2027-01-02T08:42:10", "fcf", 170, "dilatacao", new BigDecimal("5.5"), "liquido", "M2", "bossa", "0", "moldagem", "2", "alivio_dor", false, "alertas", List.of("BCF alto."), "registrado_por", "Enf. Ana"),
                        p("momento", "2027-01-02T09:00", "fcf", 1, "anulado_motivo", "digitei <errado>", "anulado_por", "Enf. Ana", "alertas", List.of())));
        String c = (String) e.get("conteudo");
        assertEquals("PARTOGRAMA", e.get("tipo"));
        assertEquals("2027-01-02", e.get("data"));
        assertEquals("08:05", e.get("hora"));
        assertTrue(c.contains("02/01/2027 08:42 - BCF 170 bpm"), c);
        assertTrue(c.contains("dilatação 5,5 cm") && c.contains("líquido mecônio ++") && c.contains("bossa ausente") && c.contains("moldagem ++"), c);
        assertTrue(c.contains("sem alívio da dor") && c.contains("ALERTA: BCF alto.") && c.contains("Apgar 1º min 0"), c);
        assertTrue(c.contains("[ANULADA por Enf. Ana: digitei &lt;errado&gt;]"), c);
        assertFalse(c.contains("Bolsa rota") || c.contains("null"), c);
    }

    @Test
    void transfusaoMostraSinaisEReacao() {
        Map<String, Object> e = HospHistoricoService.transfusao(
                p("id", 3L, "bam", 10, "produto", "HEMACIAS", "numero", "B1", "abo", "O", "rh", "-", "compatibilidade", "COMPATIVEL", "reservada_em", "2027-01-02T07:00", "reservada_por", "Agência",
                        "inicio", "2027-01-02T07:40", "instalada_por", "Téc. Léo", "status", "INTERROMPIDA", "sinais", List.of(p("em", "2027-01-02T07:40", "pas", 120, "pad", 80, "fc", 90, "temp", 36.5))),
                List.of(p("ocorrida_em", "2027-01-02T07:55", "tipo", "ALERGICA", "gravidade", "LEVE", "sinais", "urticária", "conduta", "parar")));
        String c = (String) e.get("conteudo");
        assertEquals("Transfusão: Concentrado de hemácias (com reação)", e.get("titulo"));
        assertEquals("Interrompida", e.get("status"));
        assertTrue(c.contains("PA 120x80 · FC 90 · 36,5 °C") && c.contains("Alérgica · gravidade: Leve"), c);
    }

    @Test
    void hemodialiseNaoCopiaSorologia() {
        String c = (String) HospHistoricoService.programaDialise(p("id", 1L, "bam", 10, "tipo", "CRONICO", "acesso", "FAV", "hiv", "POSITIVO", "hcv", "POSITIVO", "hbsag", "POSITIVO", "ativo", true)).get("conteudo");
        assertFalse(c.toUpperCase().contains("POSITIVO"), c);
    }

    @Test
    void cicloMostraDoseEAdministracao() {
        String c = (String) HospHistoricoService.cicloQuimio(
                p("id", 1L, "bam", 10, "numero", 2, "protocolo", "AC", "status", "ADMINISTRACAO", "itens", List.of(p("farmaco", "Doxorrubicina", "dose", 102.5, "via", "EV", "dias", List.of(1, 8)))),
                List.of(p("farmaco", "Doxorrubicina", "dia", 1, "inicio", "2027-01-02T10:00", "intercorrencia", "EXTRAVASAMENTO"))).get("conteudo");
        assertTrue(c.contains("Doxorrubicina 102,5 mg · EV · dia(s) 1, 8") && c.contains("INTERCORRÊNCIA: Extravasamento"), c);
    }
}
