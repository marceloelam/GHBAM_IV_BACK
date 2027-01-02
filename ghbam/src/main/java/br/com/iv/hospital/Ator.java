package br.com.iv.hospital;

import br.com.iv.security.AuthenticatedUser;
import java.util.List;

/** Quem esta agindo e em qual unidade; sempre da sessao, nunca do corpo da requisicao. */
public record Ator(String matricula, String nome, String unidade, AuthenticatedUser usuario) {

    /** Assinatura gravada nos registros: "Nome (matricula)". */
    public String assinatura() {
        String texto = (nome == null || nome.isBlank() ? "Servidor" : nome.trim()) + " (" + matricula + ")";
        return texto.length() > 160 ? texto.substring(0, 160) : texto;
    }

    public boolean tem(String... permissoes) {
        return usuario != null && usuario.hasAnyPermission(List.of(permissoes));
    }

    public void exigir(String mensagem, String... permissoes) {
        if (!tem(permissoes)) throw HospErro.proibido(mensagem);
    }
}
