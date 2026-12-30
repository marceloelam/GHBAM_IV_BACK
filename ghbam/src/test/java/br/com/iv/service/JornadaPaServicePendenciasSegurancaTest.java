package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.dto.ResultadoCriticoDto;
import br.com.iv.cdss.service.ReconciliacaoMedicamentosService;
import br.com.iv.cdss.service.ResultadoCriticoService;
import br.com.iv.entity.Bam;
import br.com.iv.entity.ConformidadePendenciaBaixa;
import br.com.iv.entity.Pacientes;

class JornadaPaServicePendenciasSegurancaTest {

    private Bam bam() {
        Pacientes paciente = new Pacientes();
        paciente.setIdpaciente(10);
        Bam bam = new Bam();
        bam.setIdbam(500);
        bam.setPaciente(paciente);
        return bam;
    }

    @Test
    void listaCriticoSemCienciaEReconciliacaoPendente() {
        JornadaPaService service = new JornadaPaService();
        service.resultadoCriticoService = new ResultadoCriticoService() {
            @Override
            public List<ResultadoCriticoDto> listarPorBam(int idbam) {
                return List.of(
                        new ResultadoCriticoDto(1, 2, idbam, "Potassio", "6,8", "mEq/L", "Potassio", "ALTO", 6.2, null, false, null, null, null),
                        new ResultadoCriticoDto(3, 2, idbam, "Sodio", "118", "mEq/L", "Sodio", "BAIXO", 120, null, true, null, "Dra. X", "ok"));
            }
        };
        service.reconciliacaoService = new ReconciliacaoMedicamentosService() {
            @Override
            public List<Map<String, Object>> listar(int idbam, int idpaciente) {
                Map<String, Object> pendente = new LinkedHashMap<>();
                pendente.put("medicamento", "Losartana 50mg");
                pendente.put("decisao", null);
                Map<String, Object> decidido = new LinkedHashMap<>();
                decidido.put("medicamento", "Metformina");
                decidido.put("decisao", "MANTER");
                return List.of(pendente, decidido);
            }
        };

        List<Map<String, Object>> pendencias = service.pendenciasSegurancaPaciente(bam());

        assertEquals(2, pendencias.size());
        assertTrue(String.valueOf(pendencias.get(0).get("titulo")).contains("Potassio 6,8"));
        assertTrue(String.valueOf(pendencias.get(1).get("titulo")).contains("Losartana"));
    }

    @Test
    void falhaNaConsultaNaoDerrubaConformidade() {
        JornadaPaService service = new JornadaPaService();
        service.resultadoCriticoService = new ResultadoCriticoService() {
            @Override
            public List<ResultadoCriticoDto> listarPorBam(int idbam) {
                throw new IllegalStateException("banco indisponivel");
            }
        };
        assertTrue(service.pendenciasSegurancaPaciente(bam()).isEmpty());
    }

    @Test
    void documentosComMesmoTituloViramUmaEntradaComQuantidade() {
        Map<String, Integer> contagem = JornadaPaService.contarPendenciasPorTitulo(
                List.of(Map.of("titulo", "3 documento(s) pendente(s) de assinatura")),
                List.of(Map.of("titulo", "Evolucao medica"), Map.of("titulo", "Evolucao de enfermagem"),
                        Map.of("titulo", "Evolucao medica")));

        assertEquals(List.of("3 documento(s) pendente(s) de assinatura", "Evolucao medica", "Evolucao de enfermagem"),
                List.copyOf(contagem.keySet()));
        assertEquals(2, contagem.get("Evolucao medica"));
        assertEquals(1, contagem.get("Evolucao de enfermagem"));
    }

    private Map<String, ConformidadePendenciaBaixa> baixas(String chave, String status, String quando) {
        ConformidadePendenciaBaixa baixa = new ConformidadePendenciaBaixa();
        baixa.setChavePendencia(chave);
        baixa.setStatus(status);
        baixa.setCriadoEm(LocalDateTime.parse(quando));
        return Map.of(chave, baixa);
    }

    private int restantes(Map<String, ConformidadePendenciaBaixa> baixas) {
        JornadaPaService service = new JornadaPaService();
        service.conformidadePendenciaBaixaService = new ConformidadePendenciaBaixaService();
        List<Map<String, Object>> ativas = service.assinaturasAtivas(List.of(
                Map.of("titulo", "Evolucao medica", "data", "2026-12-29", "hora", "9:5"),
                Map.of("titulo", "Evolucao medica", "data", "2026-12-30", "hora", "15:00"),
                Map.of("titulo", "Anamnese de internacao", "data", "2026-12-29", "hora", "")), baixas);
        List<Map<String, Object>> total = service.operacionaisAtivas(
                List.of("3 documento(s) pendente(s) de assinatura"), ativas.size(), baixas);
        assertEquals(ativas.isEmpty() ? List.of() : List.of(ativas.size() + " documento(s) pendente(s) de assinatura"),
                total.stream().map(item -> item.get("titulo")).toList());
        return ativas.size();
    }

    @Test
    void baixaDeAssinaturaTiraDaListaSoOQueJaExistia() {
        assertEquals(3, restantes(Map.of()));
        assertEquals(1, restantes(baixas("Assinatura:Evolucao medica", "TRATADA", "2026-12-30T16:00:00")));
        assertEquals(1, restantes(baixas("Operacional:Evolucao medica", "RESOLVIDA", "2026-12-30T16:00:00")));
        assertEquals(2, restantes(baixas("Assinatura:Evolucao medica", "TRATADA", "2026-12-30T10:00:00")));
        assertEquals(3, restantes(baixas("Assinatura:Evolucao medica", "REABERTA", "2026-12-30T16:00:00")));
    }

    @Test
    void baixaDoTotalDeAssinaturasValeParaTodosOsDocumentosAteAli() {
        assertEquals(0, restantes(baixas("Assinatura:3 documento(s) pendente(s) de assinatura", "JUSTIFICADA", "2026-12-30T16:00:00")));
        assertEquals(1, restantes(baixas("Operacional:7 documento(s) pendente(s) de assinatura", "JUSTIFICADA", "2026-12-30T10:00:00")));
    }
}
