package br.com.iv.hospital;

import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import java.util.List;
import java.util.Locale;

/** Base dos controllers: confere a permissao de novo (alem do filtro global) e fixa a unidade da sessao. */
public abstract class HospControle {

    @Context
    ContainerRequestContext contexto;

    @Inject
    SecurityPermissionService seguranca;

    protected Ator ator(List<String> permissoes) {
        if (!(contexto.getProperty("ghbam.user") instanceof AuthenticatedUser u) || !u.hasAnyPermission(permissoes)) {
            throw HospErro.proibido("Você não tem acesso a esta função.");
        }
        return daSessao(u);
    }

    /** Qualquer pessoa com login, sem permissao especial. */
    protected Ator atorLogado() {
        if (!(contexto.getProperty("ghbam.user") instanceof AuthenticatedUser u) || u.matricula() == null || u.matricula().isBlank()) {
            throw HospErro.proibido("Entre no sistema para usar esta função.");
        }
        return daSessao(u);
    }

    private Ator daSessao(AuthenticatedUser u) {
        String daSessao = seguranca.unidadeDaSessao(contexto);
        String unidade = daSessao == null || daSessao.isBlank() ? u.unidade() : daSessao;
        unidade = unidade == null ? "" : unidade.split("[:,]", 2)[0].trim().toUpperCase(Locale.ROOT);
        if (unidade.isEmpty() || "TODAS".equals(unidade) || "GERAL".equals(unidade)) {
            throw HospErro.invalido("Entre em uma unidade para usar esta função.");
        }
        return new Ator(u.matricula(), u.nome(), unidade, u);
    }
}
