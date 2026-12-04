package br.com.iv.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Regra de destino do aviso geral (sem banco). */
class AvisoGeralRegraTest {

    private static final Map<String, Boolean> TECNICO = Map.of("ktcenfermagem", true);
    private static final Map<String, Boolean> LAB = Map.of("klaboratorio", true);

    @Test
    void todosAlcancaQualquerUm() {
        assertTrue(AvisoGeralResource.vale(new String[] {"TODOS"}, false, "1", Set.of(), Map.of()));
    }

    @Test
    void categoriaSeparaEnfermeiroDeTecnico() {
        assertTrue(AvisoGeralResource.vale(new String[] {"CATEGORIA:ktcenfermagem"}, false, "1", Set.of(), TECNICO));
        assertFalse(AvisoGeralResource.vale(new String[] {"CATEGORIA:kenfermagem"}, false, "1", Set.of(), TECNICO));
    }

    @Test
    void pessoaSoAlcancaAMatriculaEscolhida() {
        assertTrue(AvisoGeralResource.vale(new String[] {"PESSOA:abc1"}, false, "ABC1", Set.of(), Map.of()));
        assertFalse(AvisoGeralResource.vale(new String[] {"PESSOA:abc1"}, false, "abc2", Set.of(), Map.of()));
    }

    @Test
    void setorDaCoordenacaoSoAlcancaAEquipe() {
        String[] setor = {"SETOR:Laboratório"};
        // Enviado pelo coordenador: quem tem o perfil mas não está na equipe não recebe.
        assertFalse(AvisoGeralResource.vale(setor, true, "1", Set.of(), LAB));
        assertTrue(AvisoGeralResource.vale(setor, true, "1", Set.of("Laboratório"), Map.of()));
    }

    @Test
    void superusuarioNaoRecebeAvisoDeCategoriaSoPorSerSuper() {
        assertFalse(AvisoGeralResource.vale(new String[] {"CATEGORIA:kmedico"}, false, "1", Set.of(),
                Map.of("ksuperusuario", true, "superusuario", true)));
    }

    @Test
    void individualSoQuandoTodosOsDestinosSaoPessoas() {
        assertTrue(AvisoGeralResource.individual(new String[] {"PESSOA:1", "PESSOA:2"}));
        assertFalse(AvisoGeralResource.individual(new String[] {"PESSOA:1", "SETOR:SPA"}));
    }
}
