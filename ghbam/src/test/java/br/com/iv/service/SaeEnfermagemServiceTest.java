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

    @BeforeEach
    void preparar() {
        service = new SaeEnfermagemService();
        repository = mock(SaeEnfermagemRepository.class);
        service.repository = repository;
        service.mapper = mapper;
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
}
