package br.com.iv.dto;

import java.math.BigDecimal;

import lombok.Data;

/** Formulario da Guia de Consulta TISS 4.03.00; o numero do campo ANS esta ao lado. */
@Data
public class TissGuiaConsultaDto {
    /** Preenchido para editar uma guia que ainda nao saiu em lote. */
    private Integer idtissconta;

    private String registroans;            // 1
    private Integer idtissplano;
    private String numeroGuiaOperadora;    // 3
    private int bam;
    private int idpaciente;
    private String numerocarteira;         // 4
    private String validadeCarteira;       // 5 (dd/MM/aaaa)
    private Boolean atendimentoRn;         // 6
    private String nomeSocial;             // 26
    private String nomepaciente;           // 7
    private String cnes;                   // 11 (vazio = CNES da unidade)
    private String executante;             // 12
    private String conselho;               // 13 (sigla)
    private String numeroConselho;         // 14
    private String ufConselho;             // 15
    private String cbo;                    // 16
    private String indicacaoAcidente;      // 17
    private String coberturaEspecial;      // 27
    private String regimeAtendimento;      // 28
    private String saudeOcupacional;       // 29
    private String dataConsulta;           // 18 (aaaa-MM-dd)
    private String tipoConsulta;           // 19
    private String tabela;                 // 20
    private String codigoProcedimento;     // 21
    private String descricaoProcedimento;
    private BigDecimal valor;              // 22
    private String observacao;             // 23
}
