package br.com.iv.ccih;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CcihMicrobiologiaRulesTest {

    @Test
    void perfilPeloFenotipo() {
        assertEquals("MRSA", CcihMicrobiologiaRules.perfilSugerido("Staphylococcus aureus", Map.of("Oxacilina", "R")));
        assertNull(CcihMicrobiologiaRules.perfilSugerido("Staphylococcus aureus", Map.of("Oxacilina", "S")));
        assertEquals("VRE", CcihMicrobiologiaRules.perfilSugerido("Enterococcus faecium", Map.of("VANCOMICINA", "R")));
        assertEquals("ERC", CcihMicrobiologiaRules.perfilSugerido("Klebsiella pneumoniae", Map.of("Meropenem", "R", "Ceftriaxona", "R")));
        assertEquals("ESBL", CcihMicrobiologiaRules.perfilSugerido("Escherichia coli", Map.of("Ceftriaxona", "R", "Meropenem", "S")));
        assertEquals("ACB_MR", CcihMicrobiologiaRules.perfilSugerido("Acinetobacter baumannii", Map.of("Imipenem", "R")));
        assertEquals("PSA_MR", CcihMicrobiologiaRules.perfilSugerido("Pseudomonas aeruginosa", Map.of("Meropenem", "R")));
        assertEquals("CAURIS", CcihMicrobiologiaRules.perfilSugerido("Candida auris", Map.of()));
        assertNull(CcihMicrobiologiaRules.perfilSugerido("Klebsiella pneumoniae", Map.of("Meropenem", "I")));
        assertNull(CcihMicrobiologiaRules.perfilSugerido("", Map.of("Meropenem", "R")));
    }

    @Test
    void aquisicaoHospitalarAPartirDoTerceiroDia() {
        LocalDate adm = LocalDate.of(2026, 12, 1);
        assertEquals("COMUNITARIA", CcihMicrobiologiaRules.aquisicao(adm, adm.plusDays(1)));
        assertEquals("HOSPITALAR", CcihMicrobiologiaRules.aquisicao(adm, adm.plusDays(2)));
        assertNull(CcihMicrobiologiaRules.aquisicao(null, adm));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cumulativoContaPrimeiroIsoladoPorPaciente() {
        LocalDate d = LocalDate.of(2026, 11, 1);
        List<Map<String, Object>> r = CcihMicrobiologiaRules.cumulativo(List.of(
                new CcihMicrobiologiaRules.Isolado(1, "Klebsiella pneumoniae", d.plusDays(5), Map.of("MEROPENEM", "R")),
                new CcihMicrobiologiaRules.Isolado(1, "Klebsiella pneumoniae", d, Map.of("MEROPENEM", "S")),
                new CcihMicrobiologiaRules.Isolado(2, "klebsiella  pneumoniae", d, Map.of("MEROPENEM", "R", "AMICACINA", "S")),
                new CcihMicrobiologiaRules.Isolado(3, "Escherichia coli", d, Map.of("MEROPENEM", "S"))));
        assertEquals(2, r.size());
        Map<String, Object> kp = r.get(0);
        assertEquals(2, kp.get("isolados"));
        assertTrue((Boolean) kp.get("cautela"));
        List<Map<String, Object>> atms = (List<Map<String, Object>>) kp.get("antimicrobianos");
        Map<String, Object> mero = atms.stream().filter(a -> "MEROPENEM".equals(a.get("antimicrobiano"))).findFirst().orElseThrow();
        assertEquals(2, mero.get("testados"));
        assertEquals(50.0, mero.get("percentual"));
    }
}
