package br.com.iv.entity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/** Conta a pagar do consultório (V292). Alimenta o fluxo de caixa projetado. */
@Data
@Entity
@Table(name = "consultoriodespesa")
public class ConsultorioDespesa extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idconsultoriodespesa;

    @Column(length = 25)
    private String unidade;

    @Column(length = 150)
    private String descricao;

    @Column(length = 20)
    private String categoria;

    @Column(length = 120)
    private String fornecedor;

    @Column(precision = 12, scale = 2)
    private BigDecimal valor;

    @Column(name = "datavencimento")
    private LocalDate dataVencimento;

    @Column(name = "datapagamento")
    private LocalDate dataPagamento;

    @Column(length = 15)
    private String status;

    @Column(name = "formapagamento", length = 20)
    private String formaPagamento;

    private Boolean recorrente;

    @Column(length = 300)
    private String observacao;

    @Column(name = "criadopor", length = 80)
    private String criadoPor;

    @Column(name = "criadoem")
    private LocalDateTime criadoEm;

    @Column(name = "atualizadopor", length = 80)
    private String atualizadoPor;

    @Column(name = "atualizadoem")
    private LocalDateTime atualizadoEm;
}
