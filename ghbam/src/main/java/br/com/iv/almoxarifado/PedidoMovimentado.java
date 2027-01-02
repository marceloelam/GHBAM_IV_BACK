package br.com.iv.almoxarifado;

/** Evento na mesma transacao: um pedido de setor teve entrega ou devolucao. Quem fez o pedido atualiza o seu lado. */
public record PedidoMovimentado(String unidade, Long idrequisicao, String usuario) {
}
