package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.service.AchadosClinicosService.Afericao;
import br.com.iv.cdss.service.AchadosClinicosService.Evolucao;
import br.com.iv.cdss.service.AchadosClinicosService.ItemPrescricao;

class AchadosClinicosServiceTest {
    private static final LocalDateTime T = LocalDateTime.of(2026, 11, 30, 8, 0);

    private static Afericao sv(int horasAntes, Double tax, Double pas, Double fc, Double spo, Double hgt) {
        return new Afericao(T.minusHours(horasAntes), tax, pas, fc, spo, hgt);
    }

    private static ItemPrescricao rx(int horasAntes, String texto) {
        return new ItemPrescricao(T.minusHours(horasAntes), texto);
    }

    private static Evolucao ev(int diasAntes, String texto) {
        return new Evolucao(T.toLocalDate().minusDays(diasAntes), texto);
    }

    @SuppressWarnings("unchecked")
    private static List<String> codigos(Map<String, Object> r) {
        return ((List<Map<String, Object>>) r.get("achados")).stream().map(a -> (String) a.get("codigo")).toList();
    }

    private static Map<String, Object> rodar(List<Afericao> a, List<ItemPrescricao> p, List<Evolucao> e,
            List<String> exames, List<String> alergias) {
        return AchadosClinicosService.montar(1, a, p, e, exames, alergias);
    }

    @Test
    void hipoglicemiaComInsulina() {
        Map<String, Object> r = rodar(List.of(sv(2, null, null, null, null, 54.0)),
                List.of(rx(10, "INSULINA NPH 10 UI SC 7H")), List.of(), List.of(), List.of());
        assertEquals(List.of("HIPOGLICEMIA_INSULINA"), codigos(r));
    }

    @Test
    void hipotensaoComAntiHipertensivo() {
        Map<String, Object> r = rodar(List.of(sv(1, null, 82.0, null, null, null)),
                List.of(rx(6, "LOSARTANA 50 MG VO 12/12H")), List.of(), List.of(), List.of());
        assertEquals(List.of("HIPOTENSAO_ANTI_HIPERTENSIVO"), codigos(r));
        assertTrue(codigos(rodar(List.of(sv(1, null, 82.0, null, null, null)), List.of(rx(6, "DIPIRONA 1G")),
                List.of(), List.of(), List.of())).isEmpty());
    }

    @Test
    void antibioticoProlongadoSoSeAindaPrescrito() {
        List<ItemPrescricao> p = new ArrayList<>();
        for (int d = 9; d >= 0; d--) p.add(rx(d * 24, "CEFEPIME 2 G EV DE 8/8H"));
        assertEquals(List.of("ANTIBIOTICO_PROLONGADO"), codigos(rodar(List.of(), p, List.of(), List.of(), List.of())));

        List<ItemPrescricao> suspenso = new ArrayList<>();
        for (int d = 12; d >= 4; d--) suspenso.add(rx(d * 24, "CEFEPIME 2 G EV DE 8/8H"));
        suspenso.add(rx(0, "DIPIRONA 1G EV"));
        assertTrue(codigos(rodar(List.of(), suspenso, List.of(), List.of(), List.of())).isEmpty());
    }

    @Test
    void febreNoTextoSemFebreMedida() {
        List<Afericao> temps = List.of(sv(60, 36.5, null, null, null, null), sv(30, 36.9, null, null, null, null),
                sv(5, 37.1, null, null, null, null));
        List<Evolucao> evol = List.of(ev(3, "Paciente com febre e tosse"), ev(2, "Mantém febre"), ev(1, "Febre persistente"));
        assertEquals(List.of("CONTRADICAO_FEBRE"), codigos(rodar(temps, List.of(), evol, List.of(), List.of())));
    }

    @Test
    void sintomaNegadoNaoConta() {
        List<Evolucao> evol = List.of(ev(3, "Nega dispneia."), ev(2, "Sem dispneia no momento"), ev(1, "Paciente nega dispneia"));
        assertTrue(codigos(rodar(List.of(), List.of(), evol, List.of(), List.of())).isEmpty());
    }

    @Test
    void dispneiaRepetidaSemExameEComExame() {
        List<Evolucao> evol = List.of(ev(3, "Refere dispneia aos esforços"), ev(2, "Dispneia leve"), ev(1, "Persiste dispnéia"));
        assertEquals(List.of("SINTOMA_SEM_INVESTIGACAO"), codigos(rodar(List.of(), List.of(), evol, List.of(), List.of())));
        // Ja investigado: nao vira achado.
        assertTrue(codigos(rodar(List.of(), List.of(), evol, List.of("RX DE TÓRAX PA"), List.of())).isEmpty());
    }

    @Test
    void confusaoEHipoglicemiaViramUmAchadoSo() {
        List<Evolucao> evol = List.of(ev(3, "Paciente sonolento"), ev(2, "Rebaixamento do nível de consciência"),
                ev(1, "Segue confuso"));
        List<String> c = codigos(rodar(List.of(sv(40, null, null, null, null, 45.0)), List.of(), evol,
                List.of("GLICOSE"), List.of()));
        assertTrue(c.contains("CONFUSAO_HIPOGLICEMIA"));
        assertFalse(c.contains("SINTOMA_RECORRENTE"));
    }

    @Test
    void alergiaNaPrescricaoIgnoraAcento() {
        Map<String, Object> r = rodar(List.of(), List.of(rx(3, "DIPIRONA SÓDICA 1G EV SE DOR")), List.of(),
                List.of(), List.of("Dipirona"));
        assertEquals(List.of("ALERGIA_PRESCRICAO"), codigos(r));
    }

    @Test
    void ordenaPorGravidadeESemDadoNaoQuebra() {
        List<Afericao> a = List.of(sv(3, null, null, 120.0, 89.0, null), sv(1, null, null, 118.0, 88.0, null));
        assertEquals(List.of("SPO2_BAIXA", "TAQUICARDIA"), codigos(rodar(a, List.of(), List.of(), List.of(), List.of())));
        Map<String, Object> vazio = rodar(List.of(), List.of(), List.of(), List.of(), List.of());
        assertTrue(codigos(vazio).isEmpty());
        assertNull(vazio.get("referencia"));
    }

    @Test
    void evolucaoCopiadaDoDiaAnterior() {
        String texto = "Paciente em regular estado geral, consciente, orientado, hidratado, eupneico em ar ambiente, "
                + "abdome flácido, indolor. Conduta mantida.";
        assertEquals(List.of("EVOLUCAO_IDENTICA"), codigos(rodar(List.of(), List.of(),
                List.of(ev(1, texto), ev(0, texto)), List.of(), List.of())));
        assertFalse(codigos(rodar(List.of(), List.of(), List.of(ev(1, texto), ev(0, texto + " Dor nova.")),
                List.of(), List.of())).contains("EVOLUCAO_IDENTICA"));
    }

    @Test
    void numeroZeroEVirgula() {
        assertNull(AchadosClinicosService.numero(0));
        assertEquals(36.5, AchadosClinicosService.numero("36,5"));
        assertNull(AchadosClinicosService.numero("abc"));
    }
}
