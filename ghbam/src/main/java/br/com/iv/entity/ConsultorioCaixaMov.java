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

/** Movimento do caixa do consultório (V291): RECEBIMENTO, ESTORNO, SANGRIA ou SUPRIMENTO. */
@Data
@Entity
@Table(name = "consultoriocaixamov")
public class ConsultorioCaixaMov extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idconsultoriocaixamov;

    @Column(length = 25)
    private String unidade;

    private LocalDate data;

    @Column(name = "idfinanceiroconsultorio")
    private Integer idfinanceiroConsultorio;

    @Column(length = 100)
    private String paciente;

    @Column(length = 15)
    private String tipo;

    @Column(name = "formapagamento", length = 20)
    private String formaPagamento;

    @Column(precision = 12, scale = 2)
    private BigDecimal valor;

    @Column(length = 80)
    private String usuario;

    @Column(name = "criadoem")
    private LocalDateTime criadoEm;

    @Column(length = 200)
    private String observacao;
}
