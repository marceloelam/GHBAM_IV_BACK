package br.com.iv.util;

/** A fila global da IA esta cheia: a pergunta nao foi enviada ao provedor. */
public class IaOcupadaException extends RuntimeException {
    private final int segundos;

    public IaOcupadaException(int segundos) {
        super("A IA está atendendo outras consultas agora. Tente novamente em cerca de "
            + segundos + " segundos.");
        this.segundos = segundos;
    }

    public int getSegundos() {
        return segundos;
    }
}
