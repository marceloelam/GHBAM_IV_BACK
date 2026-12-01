package br.com.iv.plataforma;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import br.com.iv.security.AuthenticatedUser;

/** Credencial de sistema integrador: permissoes limpas, nunca de plataforma, usuario no formato padrao. */
class ApiClienteServiceTest {

    @Test
    void permissoesSaoLimpasESemPoderDePlataforma() {
        assertEquals(List.of("kenfermagem", "prealizarexames"),
                ApiClienteService.normalizarPermissoes(" KENFERMAGEM, prealizarexames;kenfermagem superusuario ksuperusuario"));
        assertEquals(List.of(), ApiClienteService.normalizarPermissoes(""));
        assertEquals(List.of(), ApiClienteService.normalizarPermissoes("drop table;--"));
    }

    @Test
    void clienteViraUsuarioComUnidadeEPermissoes() {
        AuthenticatedUser u = ApiClienteService.paraUsuario(new ApiClienteService.Cliente("cli_ab", "Laboratorio X",
                "HPS", List.of("prealizarexames"), true, ApiClienteService.ACESSO_LEITURA, true));
        assertEquals("cliente:cli_ab", u.matricula());
        assertEquals("HPS", u.unidade());
        assertEquals(ApiClienteService.CARGO, u.cargo());
        assertTrue(u.hasPermission("prealizarexames"));
        assertFalse(u.hasPermission("superusuario"));
        assertFalse(u.hasPermission("kadm"));
    }

    @Test
    void tipoDeAcessoBarraPeloMetodoEPeloGetLegadoComEscrita() {
        // Somente leitura: GET de consulta passa; POST/DELETE e GET legado que grava sao barrados.
        assertNull(ApiClienteService.bloqueioPorAcesso("leitura", "GET", "/jornada-pa/pep/10"));
        assertNotNull(ApiClienteService.bloqueioPorAcesso("leitura", "POST", "/jornada-pa/pep/10/anotacoes-rascunho"));
        assertNotNull(ApiClienteService.bloqueioPorAcesso("leitura", "DELETE", "/api/pedidos/1"));
        assertNotNull(ApiClienteService.bloqueioPorAcesso("leitura", "GET", "/prescricao/inativar/5"));
        // GET legado que grava sem palavra de acao (escapava do detector da auditoria).
        assertNotNull(ApiClienteService.bloqueioPorAcesso("leitura", "GET", "/api/pedidos/iditemrecebido/7"));
        assertNotNull(ApiClienteService.bloqueioPorAcesso("leitura", "GET", "/bam/idbam/1/novacor/2/idservidor/3"));
        // Somente escrita: consulta barrada, gravacao passa.
        assertNotNull(ApiClienteService.bloqueioPorAcesso("escrita", "GET", "/jornada-pa/pep/10"));
        assertNull(ApiClienteService.bloqueioPorAcesso("escrita", "POST", "/pedidoresultadolaboratorio"));
        // Leitura e escrita (e valor antigo/desconhecido): tudo passa.
        assertNull(ApiClienteService.bloqueioPorAcesso("leitura_escrita", "DELETE", "/api/pedidos/1"));
        assertNull(ApiClienteService.bloqueioPorAcesso(null, "POST", "/x"));
        // "Quem sou eu" vale para qualquer tipo.
        assertNull(ApiClienteService.bloqueioPorAcesso("escrita", "GET", "/seguranca/contexto"));
        assertEquals("leitura_escrita", ApiClienteService.normalizarAcesso("qualquer"));
    }

    @Test
    void validadeCalculadaNoServidorERecusaPassado() {
        java.time.LocalDate hoje = java.time.LocalDate.of(2026, 11, 26);
        assertEquals(ApiClienteService.Validade.SEM_PRAZO, ApiClienteService.lerValidade("sem", hoje));
        assertEquals(ApiClienteService.Validade.SEM_PRAZO, ApiClienteService.lerValidade("", hoje));
        assertEquals(7, ApiClienteService.lerValidade("7d", hoje).dias());
        assertEquals(java.time.LocalDate.of(2026, 12, 31), ApiClienteService.lerValidade("data:2026-12-31", hoje).data());
        assertThrows(IllegalArgumentException.class, () -> ApiClienteService.lerValidade("data:2026-11-26", hoje));
        assertThrows(IllegalArgumentException.class, () -> ApiClienteService.lerValidade("data:xx", hoje));
        assertThrows(IllegalArgumentException.class, () -> ApiClienteService.lerValidade("99d", hoje));
    }

    @Test
    void segredoEIdSaoAleatorios() {
        String s1 = ApiClienteService.gerarSegredo();
        assertTrue(s1.length() >= 40);
        assertNotEquals(s1, ApiClienteService.gerarSegredo());
        assertTrue(ApiClienteService.gerarClientId().matches("cli_[0-9a-f]{20}"));
    }
}
