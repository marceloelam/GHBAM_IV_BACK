package br.com.iv.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class VigilanciaMencaoNegadaTest {

    private static final String TERMOS = "mpox, monkeypox, febre";

    /** Mesmo teste da SQL: o termo continua no texto depois de retirar as mencoes negadas? */
    private static boolean conta(String texto) {
        String limpo = (" " + texto + " ").replaceAll(VigilanciaEpidemiologicaController.regexMencaoNegada(TERMOS), " ");
        return VigilanciaEpidemiologicaController.termosNormalizados(TERMOS).stream()
                .anyMatch(termo -> limpo.contains(" " + termo + " "));
    }

    @Test
    void mencaoNegadaNaoConta() {
        for (String texto : List.of("paciente nega febre", "sem febre ha dois dias", "ausencia de febre",
                "sem sinais de mpox", "mpox descartado", "mpox negativo", "descartado mpox", "afastada suspeita de mpox")) {
            assertFalse(conta(texto), texto);
        }
    }

    @Test
    void suspeitaRealContinuaContando() {
        for (String texto : List.of("febre ha tres dias", "suspeita de mpox", "mpox nao descartado", "nao descartado mpox",
                "nao se descarta mpox", "nao foi afastado mpox", "para descartar mpox", "nao nega febre",
                "sem melhora da febre", "nega tosse e febre")) {
            assertTrue(conta(texto), texto);
        }
    }

    @Test
    void mencaoAfirmadaJuntoComNegadaContinuaContando() {
        assertTrue(conta("nega febre na admissao evoluiu com febre"));
    }

    @Test
    void normalizaTermosComoOTextoDoAtendimento() {
        assertEquals(List.of("variola dos macacos", "m pox"),
                VigilanciaEpidemiologicaController.termosNormalizados("Varíola dos Macacos, m-pox, ,M-POX"));
    }

    @Test
    void semTermoNaoRemoveNada() {
        assertEquals("^$", VigilanciaEpidemiologicaController.regexMencaoNegada(" , "));
    }

    @Test
    void osMesmosCamposValemEmTodasAsContagens() {
        for (String campo : List.of("r.queixaprincipal", "r.obsentrada", "a.anamnese", "a.comentario", "a.risco",
                "t.diagnostico_provisorio", "t.evolucao_prescricao", "t.obs_enfermagem", "ai.frente", "ai.verso",
                "FROM atendimento", "FROM evolucaopaciente ", "FROM evolucaopacienteenf", "FROM novointernado")) {
            assertTrue(VigilanciaEpidemiologicaController.TEXTO_BAM_SQL.contains(campo), campo);
        }
    }

    @Test
    void historicoPregressoNaoEDoencaAtual() {
        assertFalse(VigilanciaEpidemiologicaController.TEXTO_BAM_SQL.contains("a.hpp"));
    }

    @Test
    void sinaisDaTriagemSoAmpliamOFiltroDaAnaliseSindromica() {
        String comSinais = VigilanciaEpidemiologicaController.sqlVarredura(true);
        String semSinais = VigilanciaEpidemiologicaController.sqlVarredura();
        for (String campo : List.of("a.tax", "a.spo", "a.icterico", "a.rigideznuca", "a.glasgow")) {
            assertTrue(VigilanciaEpidemiologicaController.SINAIS_TRIAGEM_SQL.contains(campo), campo);
        }
        assertTrue(comSinais.contains("OR s.sinais LIKE"));
        assertFalse(semSinais.contains("OR s.sinais LIKE"));
        // "?" em consulta nativa vira parametro posicional no Hibernate e derruba o mapa inteiro.
        assertFalse(comSinais.contains("?"));
        assertFalse(VigilanciaEpidemiologicaController.SINAIS_TRIAGEM_SQL.contains("{"));
        // Text block apaga o espaco final de "AND ": sem o espaco no filtro, o SQL virava "ANDx.txt".
        assertTrue(semSinais.contains("AND  x.txt ~") || semSinais.contains("AND x.txt ~"), "AND colado no filtro");
        assertFalse(semSinais.contains("ANDx"));
        assertFalse(semSinais.contains("CROSS JOIN LATERAL (SELECT CONCAT_WS"), "sinais so na analise por sindrome");
        assertFalse(VigilanciaEpidemiologicaController.TEXTO_BAM_SQL.contains("?"));
    }

    @org.junit.jupiter.api.Test
    void metodosChamadosPeloAlertaNaoMudamOPrazoDaTransacao() throws NoSuchMethodException {
        // Com a anotacao, o alerta do cabecalho (ja em transacao) passava a responder 503.
        var mapa = VigilanciaEpidemiologicaController.class.getMethod("mapa",
                String.class, String.class, String.class, String.class, String.class);
        assertFalse(mapa.isAnnotationPresent(io.quarkus.narayana.jta.runtime.TransactionConfiguration.class));
    }
}
