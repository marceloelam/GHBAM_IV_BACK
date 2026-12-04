package br.com.iv.cdss.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.service.PainelHojeService.PedidoPendente;
import br.com.iv.security.RoutePermissionCatalog;

class PainelHojeServiceTest {
    private static final LocalDateTime AGORA = LocalDateTime.of(2026, 12, 2, 10, 0);

    @Test
    void dataDoLegadoEIso() {
        assertEquals(LocalDateTime.of(2026, 11, 30, 22, 51), PainelHojeService.dataHora("30/11/2026", "22:51"));
        assertEquals(LocalDateTime.of(2026, 11, 30, 8, 5), PainelHojeService.dataHora("2026-11-30", "8:05"));
        assertEquals(LocalDateTime.of(2026, 11, 30, 0, 0), PainelHojeService.dataHora("2026/11/30", null));
        assertNull(PainelHojeService.dataHora("", "10:00"));
        assertNull(PainelHojeService.dataHora("31/02/2026", "10:00"));
    }

    @Test
    void pedidoRecenteAindaNaoEPendencia() {
        List<PedidoPendente> pedidos = List.of(
                new PedidoPendente(1, "HEMOGRAMA", false, AGORA.minusHours(1)),
                new PedidoPendente(1, "UREIA", false, AGORA.minusHours(5)),
                new PedidoPendente(1, "PCR", true, AGORA.minusHours(5)));
        String coletados = PainelHojeService.descreverPedidos(pedidos, false, 4, AGORA);
        assertTrue(coletados.startsWith("UREIA"));
        assertTrue(!coletados.contains("HEMOGRAMA") && !coletados.contains("PCR"));
        assertTrue(PainelHojeService.descreverPedidos(pedidos, true, 2, AGORA).startsWith("PCR"));
        assertNull(PainelHojeService.descreverPedidos(null, true, 2, AGORA));
    }

    @Test
    void agrupaPorPendencia() {
        Map<String, Object> news2 = new HashMap<>();
        news2.put("total", 7);
        news2.put("risco", "ALTO");
        news2.put("tendencia", "PIORA");
        news2.put("anterior", Map.of("total", 4));
        news2.put("horasDesdeAfericao", 2);
        news2.put("aferidoEm", "2026-12-02T08:00");

        Map<String, Object> grave = paciente(1);
        grave.put("news2", news2);
        grave.put("criticosPendentes", List.of("POTASSIO 6,8"));

        Map<String, Object> ciente = paciente(2);
        ciente.put("news2", news2);
        ciente.put("cienciaNews2", Map.of("em", "agora"));

        Map<String, Object> estavel = paciente(3);

        List<Map<String, Object>> grupos = PainelHojeService.agrupar(List.of(grave, ciente, estavel),
                Map.of(), Set.of(3), AGORA);

        assertEquals(List.of(1), bams(grupos, "NEWS2_ALTO"));     // com ciencia sai do critico
        assertEquals(List.of(1), bams(grupos, "CRITICO_LAB"));
        assertEquals(List.of(1, 2), bams(grupos, "NEWS2_PIORA")); // piora continua visivel
        assertEquals(List.of(1, 2), bams(grupos, "SEM_EVOLUCAO"));
        assertEquals(List.of(), bams(grupos, "RECONCILIACAO"));
    }

    @Test
    void news2AntigoNaoAparece() {
        Map<String, Object> p = paciente(1);
        p.put("news2", Map.of("total", 8, "risco", "ALTO", "horasDesdeAfericao", 30));
        List<Map<String, Object>> grupos = PainelHojeService.agrupar(List.of(p), Map.of(), Set.of(1), AGORA);
        assertEquals(List.of(), bams(grupos, "NEWS2_ALTO"));
    }

    @Test
    void semUnidadeRecusaEPermissaoIgualAoPlantao() {
        PainelHojeService s = new PainelHojeService();
        s.plantaoService = new PlantaoEnfermagemService();
        assertThrows(SecurityException.class, () -> s.montar(" "));
        RoutePermissionCatalog catalogo = new RoutePermissionCatalog();
        assertEquals(catalogo.requiredPermissionsFor("cdss/plantao").orElseThrow(),
                catalogo.requiredPermissionsFor("cdss/hoje").orElseThrow());
    }

    private static Map<String, Object> paciente(int idbam) {
        Map<String, Object> p = new HashMap<>();
        p.put("idbam", idbam);
        p.put("idpaciente", idbam * 10);
        p.put("nome", "PACIENTE " + idbam);
        p.put("criticosPendentes", List.of());
        p.put("aprazamentosAtrasados", List.of());
        p.put("reconciliacaoPendente", 0L);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> bams(List<Map<String, Object>> grupos, String codigo) {
        return grupos.stream().filter(g -> codigo.equals(g.get("codigo"))).findFirst().map(g ->
                ((List<Map<String, Object>>) g.get("itens")).stream().map(i -> i.get("idbam")).toList())
                .orElseThrow();
    }
}
