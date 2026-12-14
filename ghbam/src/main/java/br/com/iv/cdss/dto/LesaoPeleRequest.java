package br.com.iv.cdss.dto;

import java.math.BigDecimal;

import lombok.Data;

/**
 * Avaliacao de ferida num leito. Autor e unidade vem da sessao. Com "lesao"
 * preenchida e uma reavaliacao: tipo, local e admissao vem da ferida existente.
 */
@Data
public class LesaoPeleRequest {
    private Integer idbam;
    private String lesao;
    private String tipo;
    private String local;
    private boolean presenteAdmissao;
    private String estagio;
    private BigDecimal comprimento;
    private BigDecimal largura;
    private BigDecimal profundidade;
    private String cobertura;
    private String observacao;
    private boolean resolvida;
}
