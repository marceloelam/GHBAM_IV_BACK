package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.iv.security.AuthenticatedUser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SigiloPsicologiaTest {

	private static final String GRAVADO = "{\"humor\":\"Rebaixado\",\"registroSigiloso\":\"relato reservado\"}";

	@Test
	void equipeNaoRecebeOTextoReservadoMasSabeQueExiste() {
		String visivel = SigiloPsicologia.ocultar(GRAVADO);
		assertFalse(visivel.contains("relato reservado"));
		assertTrue(visivel.contains("Rebaixado"));
		assertTrue(visivel.contains("registroSigilosoExiste"));
	}

	private static AuthenticatedUser usuario(String... permissoes) {
		Map<String, Boolean> mapa = new java.util.HashMap<>();
		for (String p : permissoes) mapa.put(p, true);
		return new AuthenticatedUser("1", "1", "Teste", "", "QA", "", "", "", "", "", "", "", false, mapa);
	}

	@Test
	void soAPsicologiaLeENemOSuperusuarioEscapa() {
		assertTrue(SigiloPsicologia.podeLer(usuario("kpsicologia")));
		assertFalse(SigiloPsicologia.podeLer(usuario("kfisioterapia")));
		assertFalse(SigiloPsicologia.podeLer(usuario("kadm")));
		assertFalse(SigiloPsicologia.podeLer(usuario("ksuperusuario")));
		assertFalse(SigiloPsicologia.podeLer(usuario("ksuperusuario", "kpsicologia")));
		assertFalse(SigiloPsicologia.podeLer(usuario("superusuario", "kpsicologia")));
		assertFalse(SigiloPsicologia.podeLer(null));
	}

	@Test
	void jsonIlegivelComSigiloNaoVaza() {
		assertEquals("{}", SigiloPsicologia.ocultar("{\"registroSigiloso\":\"relato"));
	}

	@Test
	void registroSemSigiloPassaIgual() {
		assertEquals("{\"peso\":70}", SigiloPsicologia.ocultar("{\"peso\":70}"));
		assertEquals(null, SigiloPsicologia.ocultar(null));
	}

	@Test
	void salvarPorOutraCategoriaNaoApagaNemTrocaOSigilo() {
		String semTexto = SigiloPsicologia.preservar(GRAVADO, SigiloPsicologia.ocultar(GRAVADO), false);
		assertTrue(semTexto.contains("relato reservado"));
		assertFalse(semTexto.contains("registroSigilosoExiste"));
		String forjado = SigiloPsicologia.preservar(GRAVADO, "{\"registroSigiloso\":\"trocado\"}", false);
		assertTrue(forjado.contains("relato reservado"));
		assertFalse(forjado.contains("trocado"));
		assertTrue(SigiloPsicologia.preservar(GRAVADO, null, false).contains("relato reservado"));
	}

	@Test
	void psicologiaAlteraOuApagaOProprioTexto() {
		assertTrue(SigiloPsicologia.preservar(GRAVADO, "{\"registroSigiloso\":\"novo\"}", true).contains("novo"));
		assertEquals("{\"humor\":\"x\"}", SigiloPsicologia.preservar(GRAVADO, "{\"humor\":\"x\"}", true));
	}
}
