package br.com.iv.service;

/** Regra de seguranca que so pode ser ultrapassada com justificativa escrita (fica no log e na trilha). */
public class PendenciaJustificavelException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public PendenciaJustificavelException(String mensagem) {
        super(mensagem);
    }
}
