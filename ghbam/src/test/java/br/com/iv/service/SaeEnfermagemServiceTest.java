package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.dto.SaeEnfermagemDto;
import br.com.iv.entity.SaeEnfermagem;
import br.com.iv.repository.SaeEnfermagemRepository;
import br.com.iv.security.AuthenticatedUser;

// Regras da SAE sem banco: papel por cargo (Lei 7.498/86, Res. COFEN 736/2024), checagem apos concluir,
// item nao realizado com justificativa, trava de edicao concorrente e retificacao.
class SaeEnfermagemServiceTest {

    private static final LocalDateTime ABERTA_EM = LocalDateTime.of(2026, 12, 2, 10, 0, 0, 123_000_000);
    private static final String PRESCRICAO_PENDENTE = "[{\"uuid\":\"p1\",\"descricao\":\"Curativo\",\"checado\":false}]";
    private static final String HISTORICO = "{\"queixa\":\"dor\"}";
    private static final String DIAGNOSTICOS = "[{\"uuid\":\"d1\",\"descricao\":\"Dor aguda\"}]";

    private final ObjectMapper mapper = new ObjectMapper();
    private SaeEnfermagemService service;
    private SaeEnfermagemRepository repository;
    private AssinaturaClinicaService assinaturas;
    private EnfermagemLogService logEnfermagem;

    @BeforeEach
    void preparar() {
        service = new SaeEnfermagemService();
        repository = mock(SaeEnfermagemRepository.class);
        service.repository = repository;
        service.mapper = mapper;
        assinaturas = mock(AssinaturaClinicaService.class);
        service.assinaturas = assinaturas;
        logEnfermagem = mock(EnfermagemLogService.class);
        service.logEnfermagem = logEnfermagem;
    }

    private AuthenticatedUser usuario(String cargo) {
        return new AuthenticatedUser("1", "123", "Profissional", cargo, "UN", "", "", "", "", "", "", "", false,
                Map.of("kenfermagem", true));
    }

    private SaeEnfermagem registro(String status, String prescricoes) {
        SaeEnfermagem sae = spy(new SaeEnfermagem());
        doNothing().when(sae).persist();
        sae.setUuid("u1");
        sae.setStatus(status);
        sae.setTipoSae("GERAL");
        sae.setVersao(1);
        sae.setIdbam(10);
        sae.setData(LocalDate.of(2026, 12, 2));
        sae.setHistoricoJson(HISTORICO);
        sae.setDiagnosticosJson(DIAGNOSTICOS);
        sae.setCuidadosJson("[]");
        sae.setEvolucoesJson("[]");
        sae.setPrescricoesJson(prescricoes);
        sae.setAtualizadoEm(ABERTA_EM);
        when(repository.buscarPorUuid("u1")).thenReturn(sae);
        when(repository.buscarRegistro(any(), any(), any(), anyString())).thenReturn(sae);
        return sae;
    }

    private SaeEnfermagemDto envio(String status, String prescricoes, String historico, String diagnosticos) throws Exception {
        SaeEnfermagemDto dto = new SaeEnfermagemDto();
        dto.setUuid("u1");
        dto.setStatus(status);
        dto.setTipoSae("GERAL");
        dto.setData(LocalDate.of(2026, 12, 2));
        dto.setPaciente(mapper.readTree("{\"bam\":10}"));
        dto.setHistorico(mapper.readTree(historico));
        dto.setDiagnosticos(mapper.readTree(diagnosticos));
        dto.setCuidados(mapper.readTree("[]"));
        dto.setEvolucoes(mapper.readTree("[]"));
        dto.setPrescricoes(mapper.readTree(prescricoes));
        dto.setAtualizadoEmLido(ABERTA_EM);
        return dto;
    }

    private static String checado(String extra) {
        return "[{\"uuid\":\"p1\",\"descricao\":\"Curativo\",\"checado\":true,\"checadoPor\":\"Tec - TE\",\"checadoEm\":\"2026-12-02T11:00:00Z\"" + extra + "}]";
    }

    @Test
    void tecnicoNaoIniciaSae() throws Exception {
        when(repository.buscarPorUuid(anyString())).thenReturn(null);
        SaeEnfermagemDto dto = envio("EM_ANDAMENTO", "[]", HISTORICO, DIAGNOSTICOS);
        assertThrows(SecurityException.class, () -> service.salvar(dto, usuario("TECNICO DE ENFERMAGEM")));
    }

    @Test
    void cargoForaDaEnfermagemNaoGrava() throws Exception {
        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto dto = envio("EM_ANDAMENTO", checado(""), HISTORICO, DIAGNOSTICOS);
        assertThrows(SecurityException.class, () -> service.salvar(dto, usuario("MEDICO")));
    }

    @Test
    void tecnicoChecaItemMasNaoAlteraOutrasEtapas() throws Exception {
        SaeEnfermagem sae = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        assertDoesNotThrow(() -> service.salvar(envio("EM_ANDAMENTO", checado(""), HISTORICO, DIAGNOSTICOS), usuario("Técnico de Enfermagem")));
        assertTrue(sae.getPrescricoesJson().contains("\"checado\":true"));

        SaeEnfermagem outra = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto alterandoDiagnostico = envio("EM_ANDAMENTO", checado(""), HISTORICO, "[]");
        assertThrows(SecurityException.class, () -> service.salvar(alterandoDiagnostico, usuario("TEC")));
        assertEquals(PRESCRICAO_PENDENTE, outra.getPrescricoesJson());
    }

    @Test
    void saeConcluidaAceitaSoChecagem() throws Exception {
        SaeEnfermagem sae = registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        assertDoesNotThrow(() -> service.salvar(envio("CONCLUIDA", checado(""), HISTORICO, DIAGNOSTICOS), usuario("ENFERMEIRO")));
        assertEquals("CONCLUIDA", sae.getStatus());

        registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto alterandoHistorico = envio("CONCLUIDA", checado(""), "{\"queixa\":\"outra\"}", DIAGNOSTICOS);
        assertThrows(IllegalStateException.class, () -> service.salvar(alterandoHistorico, usuario("ENFERMEIRO")));

        registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto reabrindo = envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, HISTORICO, DIAGNOSTICOS);
        assertThrows(IllegalStateException.class, () -> service.salvar(reabrindo, usuario("ENFERMEIRO")));
    }

    @Test
    void naoRealizadoExigeJustificativa() throws Exception {
        registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto semJustificativa = envio("CONCLUIDA", checado(",\"naoRealizado\":true"), HISTORICO, DIAGNOSTICOS);
        assertThrows(IllegalStateException.class, () -> service.salvar(semJustificativa, usuario("TECNICO")));

        SaeEnfermagem sae = registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto comJustificativa = envio("CONCLUIDA", checado(",\"naoRealizado\":true,\"justificativa\":\"Paciente em exame\""), HISTORICO, DIAGNOSTICOS);
        assertDoesNotThrow(() -> service.salvar(comJustificativa, usuario("TECNICO")));
        assertTrue(sae.getPrescricoesJson().contains("Paciente em exame"));
    }

    @Test
    void checagemFeitaNaoPodeSerDesfeita() throws Exception {
        registro("EM_ANDAMENTO", checado(""));
        SaeEnfermagemDto desfazendo = envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, HISTORICO, DIAGNOSTICOS);
        assertThrows(IllegalStateException.class, () -> service.salvar(desfazendo, usuario("ENFERMEIRO")));
    }

    @Test
    void travaDeEdicaoConcorrente() throws Exception {
        SaeEnfermagem sae = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto desatualizado = envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, HISTORICO, DIAGNOSTICOS);
        desatualizado.setAtualizadoEmLido(ABERTA_EM.minusSeconds(5));
        assertThrows(IllegalStateException.class, () -> service.salvar(desatualizado, usuario("ENFERMEIRO")));
        verify(sae, never()).persist();

        // O banco guarda microssegundos; a comparacao em milissegundos nao pode dar falso conflito.
        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE).setAtualizadoEm(ABERTA_EM.plusNanos(456_789));
        assertDoesNotThrow(() -> service.salvar(envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, HISTORICO, DIAGNOSTICOS), usuario("ENFERMEIRO")));
    }

    @Test
    void novaSaeDuplicadaNaMesmaDataEhRecusada() throws Exception {
        registro("EM_ANDAMENTO", "[]");
        SaeEnfermagemDto dto = envio("EM_ANDAMENTO", "[]", HISTORICO, DIAGNOSTICOS);
        dto.setUuid("uuid-gerado-no-navegador");
        assertThrows(IllegalStateException.class, () -> service.salvar(dto, usuario("ENFERMEIRO")));
    }

    @Test
    void retificacaoSoPorEnfermeiroESoDaVersaoVigente() {
        SaeEnfermagem original = registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        assertThrows(SecurityException.class, () -> service.retificar("u1", "motivo", usuario("TECNICO")));

        SaeEnfermagem versao2 = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        versao2.setUuid("u2");
        versao2.setVersao(2);
        when(repository.buscarPorUuid("u1")).thenReturn(original);
        assertThrows(IllegalStateException.class, () -> service.retificar("u1", "motivo", usuario("ENFERMEIRO")));
    }

    private static final String HISTORICO_OK = "{\"queixa\":\"dor\"}";
    private static final String DIAGNOSTICO_OK = "[{\"uuid\":\"d1\",\"descricao\":\"Dor aguda\",\"prioridade\":\"ALTA\",\"resultadoEsperado\":\"Dor ate 3\"}]";
    private static final String EVOLUCAO = "[{\"uuid\":\"e1\",\"relato\":\"Melhora da dor\",\"criadoEm\":\"2020-01-01T00:00:00Z\",\"profissional\":{\"nome\":\"Outro\"}}]";

    private SaeEnfermagemDto envioCompleto(String status) throws Exception {
        SaeEnfermagemDto dto = envio(status, PRESCRICAO_PENDENTE, HISTORICO_OK, DIAGNOSTICO_OK);
        dto.setCuidados(mapper.readTree("[{\"uuid\":\"c1\",\"descricao\":\"Avaliar dor\"}]"));
        dto.setEvolucoes(mapper.readTree(EVOLUCAO));
        return dto;
    }

    private java.util.List<String> logs() {
        org.mockito.ArgumentCaptor<String> acoes = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(logEnfermagem, org.mockito.Mockito.atLeast(0)).registrar(any(), anyString(), any(), any(), acoes.capture());
        return acoes.getAllValues();
    }

    @Test
    void autorEHoraDaChecagemVemDoServidor() throws Exception {
        SaeEnfermagem sae = registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        service.salvar(envio("CONCLUIDA", checado(""), HISTORICO, DIAGNOSTICOS), usuario("TECNICO DE ENFERMAGEM"));
        assertTrue(sae.getPrescricoesJson().contains("Profissional - TE - Mat. 123"));
        assertTrue(!sae.getPrescricoesJson().contains("2026-12-02T11:00:00Z"));
        assertEquals(1, logs().size());
        assertTrue(logs().get(0).startsWith("checou como realizado o item da prescrição \"Curativo\""));
    }

    @Test
    void auxiliarDeEnfermagemChecaMasNaoMonta() throws Exception {
        SaeEnfermagem sae = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        service.salvar(envio("EM_ANDAMENTO", checado(""), HISTORICO, DIAGNOSTICOS), usuario("AUXILIAR DE ENFERMAGEM"));
        assertTrue(sae.getPrescricoesJson().contains(" - AE - "));
        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto alterando = envio("EM_ANDAMENTO", checado(""), HISTORICO, "[]");
        assertThrows(SecurityException.class, () -> service.salvar(alterando, usuario("AUXILIAR DE ENFERMAGEM")));
        SaeEnfermagemDto outroAuxiliar = envio("EM_ANDAMENTO", checado(""), HISTORICO, DIAGNOSTICOS);
        assertThrows(SecurityException.class, () -> service.salvar(outroAuxiliar, usuario("AUXILIAR ADMINISTRATIVO")));
    }

    @Test
    void evolucaoGanhaAutorDaSessaoENaoPodeSerMudadaDepois() throws Exception {
        SaeEnfermagem sae = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        service.salvar(envioCompleto("EM_ANDAMENTO"), usuario("ENFERMEIRO"));
        assertTrue(sae.getEvolucoesJson().contains("\"matricula\":\"123\""));
        assertTrue(!sae.getEvolucoesJson().contains("Outro") && !sae.getEvolucoesJson().contains("2020-01-01"));

        // Reenviar a evolucao com outro texto, ou sem ela, e recusado.
        SaeEnfermagemDto textoTrocado = envioCompleto("EM_ANDAMENTO");
        textoTrocado.setEvolucoes(mapper.readTree(sae.getEvolucoesJson().replace("Melhora", "Piora")));
        assertThrows(IllegalStateException.class, () -> service.salvar(textoTrocado, usuario("ENFERMEIRO")));
        SaeEnfermagemDto semEvolucao = envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, HISTORICO_OK, DIAGNOSTICO_OK);
        assertThrows(IllegalStateException.class, () -> service.salvar(semEvolucao, usuario("ENFERMEIRO")));
    }

    @Test
    void concluirExigeEtapasEAssinatura() throws Exception {
        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto incompleta = envio("CONCLUIDA", PRESCRICAO_PENDENTE, HISTORICO, DIAGNOSTICOS);
        String faltas = assertThrows(IllegalArgumentException.class,
                () -> service.salvar(incompleta, usuario("ENFERMEIRO"))).getMessage();
        assertTrue(faltas.contains("plano de cuidados") && faltas.contains("evolução"), faltas);

        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        assertThrows(IllegalStateException.class, () -> service.salvar(envioCompleto("CONCLUIDA"), usuario("ENFERMEIRO")));

        // Fluxo da tela: salva o rascunho, assina e conclui com o que o servidor devolveu.
        SaeEnfermagem sae = registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        SaeEnfermagemDto rascunho = service.salvar(envioCompleto("EM_ANDAMENTO"), usuario("ENFERMEIRO")).sae();
        when(assinaturas.assinaturaAtivaPorDocumento(anyString(), any())).thenReturn(new br.com.iv.entity.AssinaturaClinica());
        rascunho.setStatus("CONCLUIDA");
        rascunho.setAtualizadoEmLido(ABERTA_EM);
        service.salvar(rascunho, usuario("ENFERMEIRO"));
        assertEquals("CONCLUIDA", sae.getStatus());
        assertTrue(logs().get(logs().size() - 1).startsWith("concluiu e assinou a SAE"), logs().toString());
    }

    @Test
    void rascunhoJaAssinadoNaoMudaDeConteudo() throws Exception {
        registro("EM_ANDAMENTO", PRESCRICAO_PENDENTE);
        when(assinaturas.assinaturaAtivaPorDocumento(anyString(), any())).thenReturn(new br.com.iv.entity.AssinaturaClinica());
        SaeEnfermagemDto alterando = envio("EM_ANDAMENTO", PRESCRICAO_PENDENTE, "{\"queixa\":\"outra\"}", DIAGNOSTICOS);
        assertThrows(IllegalStateException.class, () -> service.salvar(alterando, usuario("ENFERMEIRO")));
        assertDoesNotThrow(() -> service.salvar(envio("EM_ANDAMENTO", checado(""), HISTORICO, DIAGNOSTICOS), usuario("ENFERMEIRO")));
    }

    @Test
    void logDizOQueMudouComValorAnteriorENovo() throws Exception {
        registro("EM_ANDAMENTO", checado(""));
        service.salvar(envio("EM_ANDAMENTO", "[]", "{\"queixa\":\"falta de ar\"}", "[]"), usuario("ENFERMEIRO"));
        String tudo = String.join(" | ", logs());
        assertTrue(tudo.contains("de \"dor\" para \"falta de ar\""), tudo);
        assertTrue(tudo.contains("excluiu o diagnóstico \"Dor aguda\""), tudo);
        assertTrue(tudo.contains("excluiu o item da prescrição \"Curativo\""), tudo);
        String linha = EnfermagemLogService.texto(usuario("ENFERMEIRO"), "SAE Enfermagem", "FULANO TESTE", 10, "iniciou a SAE");
        assertTrue(linha.startsWith("Profissional (mat. 123, ENFERMEIRO), SAE Enfermagem: iniciou a SAE — paciente FULANO TESTE"), linha);
        assertTrue(linha.contains("BAM 10"), linha);
    }

    @Test
    void execucoesDoPlantaoVoltamNaSaeENoHistorico() throws Exception {
        SaeEnfermagem sae = registro("CONCLUIDA", PRESCRICAO_PENDENTE);
        br.com.iv.cdss.entity.RegistroBeiraLeito feito = new br.com.iv.cdss.entity.RegistroBeiraLeito();
        feito.setGrupo("p1");
        feito.setEtapa("FEITO");
        feito.setDados("{}");
        feito.setRegistradoPor("Tecnica Teste");
        feito.setRegistradoPorMatricula("9");
        feito.setRegistradoEm(ABERTA_EM);
        br.com.iv.cdss.entity.RegistroBeiraLeito deOutraSae = new br.com.iv.cdss.entity.RegistroBeiraLeito();
        deOutraSae.setGrupo("x");
        java.util.List<br.com.iv.cdss.entity.RegistroBeiraLeito> registros = java.util.List.of(feito, deOutraSae);
        when(repository.listarExecucoes(10)).thenReturn(registros);
        SaeEnfermagemDto dto = service.buscar(10, null, LocalDate.of(2026, 12, 2), "GERAL");
        assertEquals(1, dto.getExecucoes().size());
        assertTrue(dto.getExecucoes().get(0).path("por").asText().contains("Tecnica Teste"));

        sae.setHistoricoJson("{\"queixa\":\"<b>dor</b>\"}");
        String html = SaeHistorico.conteudo(sae, registros);
        assertTrue(html.contains("Curativo") && html.contains("realizado 1x"), html);
        assertTrue(html.contains("&lt;b&gt;dor") && !html.contains("<b>dor"), html);
    }
}
