package br.com.iv.rag2.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.rag2.dto.Rag2FonteDto;

/**
 * Trava as garantias de governanca de IA do RAG de prontuario: se alguem
 * editar o prompt de sistema e remover uma dessas clausulas sem perceber,
 * este teste quebra antes de ir para producao.
 */
class Rag2ProntuarioServiceTest {

    @Test
    void promptDeSistemaProibeInventarInformacao() {
        String prompt = Rag2ProntuarioService.obterSystemPrompt();

        assertTrue(prompt.toLowerCase().contains("nao invente"),
                "Prompt precisa proibir explicitamente invencao de informacao (guarda anti-alucinacao).");
    }

    @Test
    void promptDeSistemaExigeRespostaLiteralQuandoSemEvidencia() {
        String prompt = Rag2ProntuarioService.obterSystemPrompt();

        assertTrue(prompt.contains("Nao encontrei essa informacao no prontuario do paciente"),
                "Sem evidencia no contexto, o modelo precisa recusar com a frase literal, nunca inferir.");
    }

    @Test
    void promptDeSistemaProibeDiagnosticoNovoENaoSubstituiProfissional() {
        String prompt = Rag2ProntuarioService.obterSystemPrompt();
        String normalizado = prompt.toLowerCase();

        assertTrue(normalizado.contains("nao forneca diagnostico"),
                "IA nao pode gerar diagnostico novo - so relatar o que ja esta registrado.");
        assertTrue(normalizado.contains("nao substitua a avaliacao do profissional"),
                "Separacao explicita entre sugestao da IA e decisao clinica humana.");
    }

    @Test
    void promptDeSistemaRecusaInterpretarRiscoPrognosticoEConduta() {
        // RDC 657/2022 (Anvisa, P&R 45, 66 e 67): avaliar risco/prognostico ou indicar
        // conduta/dose transformaria o RAG em software como dispositivo medico.
        String normalizado = Rag2ProntuarioService.obterSystemPrompt().toLowerCase();

        assertTrue(normalizado.contains("nao avalie risco, gravidade, prognostico"),
                "IA nao pode avaliar risco, gravidade ou prognostico.");
        assertTrue(normalizado.contains("nao recomende conduta, exame, medicamento ou dose"),
                "IA nao pode recomendar conduta, exame, medicamento ou dose.");
        assertTrue(Rag2ProntuarioService.obterSystemPrompt()
                .contains("Essa avaliacao cabe ao profissional de saude. Registros relacionados:"),
                "Pedido de avaliacao deve devolver os registros relacionados, nao uma recusa seca.");
    }

    @Test
    void promptDeSistemaContinuaRespondendoOQueEstaRegistrado() {
        // Contraprova: a trava de interpretacao nao pode bloquear consulta ao que ja foi registrado.
        String normalizado = Rag2ProntuarioService.obterSystemPrompt().toLowerCase();

        assertTrue(normalizado.contains("perguntas sobre o que ja esta registrado"),
                "Consulta a dado registrado precisa continuar liberada.");
        assertTrue(normalizado.contains("dose prescrita"),
                "Dose ja prescrita e dado registrado, nao recomendacao.");
        assertTrue(normalizado.contains("devem ser respondidas normalmente"),
                "Pergunta factual sobre o registro nao pode ser recusada.");
    }

    @Test
    void extraiTrechoRealDaSecaoNaoSoONomeDela() {
        String contexto = "TRIAGEM:\n"
            + "  Classificacao: amarelo\n"
            + "  Prioridade: 2\n"
            + "SINAIS VITAIS:\n"
            + "  PA: 130x80\n";

        List<Rag2FonteDto> fontes = Rag2ProntuarioService.extrairFontes(contexto);

        assertEquals(2, fontes.size());
        assertEquals("TRIAGEM", fontes.get(0).getTipo());
        assertTrue(fontes.get(0).getTrecho().contains("Classificacao: amarelo"));
        assertTrue(fontes.get(0).getTrecho().contains("Prioridade: 2"));
        assertEquals("SINAIS VITAIS", fontes.get(1).getTipo());
        assertTrue(fontes.get(1).getTrecho().contains("PA: 130x80"));
    }

    @Test
    void naoDuplicaSecaoRepetidaEPreservaOPrimeiroTrecho() {
        String contexto = "EVOLUCOES MEDICAS:\n"
            + "  Primeira evolucao registrada\n"
            + "EVOLUCOES MEDICAS:\n"
            + "  Segunda ocorrencia da mesma secao\n";

        List<Rag2FonteDto> fontes = Rag2ProntuarioService.extrairFontes(contexto);

        assertEquals(1, fontes.size());
        assertTrue(fontes.get(0).getTrecho().contains("Primeira evolucao registrada"));
    }

    @Test
    void contextoVazioNaoGeraFonteNemQuebra() {
        assertTrue(Rag2ProntuarioService.extrairFontes(null).isEmpty());
        assertTrue(Rag2ProntuarioService.extrairFontes("   ").isEmpty());
    }

    @Test
    void promptExigeLinhaDeIdentificacaoDoPaciente() {
        String prompt = Rag2ProntuarioService.obterSystemPrompt();
        assertTrue(prompt.contains("Paciente: <nome> | <idade> | Prontuario <numero> | BAM <numero>"),
                "Toda resposta precisa abrir identificando paciente, idade, prontuario e BAM.");
    }

    @Test
    void modoApoioAvaliaMasNaoInventaNemTiraADecisaoDoProfissional() {
        String prompt = Rag2ProntuarioService.obterSystemPromptApoio();
        assertTrue(prompt.contains("Paciente: <nome> | <idade> | Prontuario <numero> | BAM <numero>"));
        assertTrue(prompt.contains("Nao invente dado do paciente"));
        assertTrue(prompt.contains("Nunca afirme diagnostico"));
        assertTrue(prompt.contains("Nao encontrei essa informacao no prontuario do paciente."));
        assertTrue(prompt.contains("A avaliacao e a conduta final sao do profissional responsavel."));
        assertTrue(prompt.contains("## Como proceder"));
    }

    @Test
    void contextoGrandeECortadoSemPerderIdentificacao() {
        StringBuilder ctx = new StringBuilder("--- DADOS DO PACIENTE ---\n\nIDENTIFICACAO:\n  Nome: TESTE FICTICIO\n\n"
                + "PERIODO DO ATENDIMENTO:\n  BAM: 123\n\nPRESCRICOES (BAM 123):\n");
        for (int i = 0; i < 2000; i++) ctx.append("- item de prescricao ficticio ").append(i).append('\n');
        ctx.append("EXAMES LABORATORIAIS (BAM 123):\n[01-01-2026] Hemograma\n");
        String r = Rag2ProntuarioService.limitarContexto(ctx.toString(), 1800, 9500);
        assertTrue(r.length() < 9600, "contexto precisa caber no limite de tokens do Groq");
        assertTrue(r.contains("Nome: TESTE FICTICIO") && r.contains("BAM: 123"));
        assertTrue(r.contains("EXAMES LABORATORIAIS"), "secao grande nao pode engolir as seguintes");
    }

    @Test
    void idadeVemDoNascimentoENaoDoCampoGravado() {
        br.com.iv.entity.Pacientes p = new br.com.iv.entity.Pacientes();
        p.setIdade(3); // gravado no cadastro anos atras
        java.time.LocalDate nasc = java.time.LocalDate.now().minusYears(40).minusDays(2);
        p.setNascimento(nasc.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd")));
        assertEquals(40, br.com.iv.service.RagPacienteService.idadeAtual(p));

        p.setNascimento(nasc.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")));
        assertEquals(40, br.com.iv.service.RagPacienteService.idadeAtual(p));

        p.setNascimento(null);
        p.setIdade(0);
        assertEquals(null, br.com.iv.service.RagPacienteService.idadeAtual(p));
    }
}
