package br.com.iv.hospital;

import java.util.List;

/** Erro de regra dos servicos hospitalares, traduzido em HTTP por {@link HospErroMapper}. */
public class HospErro extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public final int status;
    /** Alertas que o profissional pode assumir com justificativa (avisar sem travar). */
    public final List<String> avisos;

    private HospErro(int status, String mensagem, List<String> avisos) {
        super(mensagem);
        this.status = status;
        this.avisos = avisos;
    }

    public static HospErro invalido(String mensagem) {
        return new HospErro(400, mensagem, List.of());
    }

    public static HospErro proibido(String mensagem) {
        return new HospErro(403, mensagem, List.of());
    }

    public static HospErro naoEncontrado(String mensagem) {
        return new HospErro(404, mensagem, List.of());
    }

    public static HospErro conflito(String mensagem) {
        return new HospErro(409, mensagem, List.of());
    }

    public static HospErro demais(String mensagem) {
        return new HospErro(429, mensagem, List.of());
    }

    public static HospErro avisos(List<String> avisos) {
        return new HospErro(409, "Confira os alertas e justifique para continuar.", List.copyOf(avisos));
    }
}
