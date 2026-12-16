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

/** Caixa do dia do consultório (V291): um por unidade e data. */
@Data
@Entity
@Table(name = "consultoriocaixa")
public class ConsultorioCaixa extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idconsultoriocaixa;

    @Column(length = 25)
    private String unidade;

    private LocalDate data;

    @Column(length = 10)
    private String status;

    @Column(name = "trocoinicial", precision = 12, scale = 2)
    private BigDecimal trocoInicial;

    @Column(name = "abertopor", length = 80)
    private String abertoPor;

    @Column(name = "abertoem")
    private LocalDateTime abertoEm;

    @Column(name = "fechadopor", length = 80)
    private String fechadoPor;

    @Column(name = "fechadoem")
    private LocalDateTime fechadoEm;

    @Column(name = "totalsistema", precision = 12, scale = 2)
    private BigDecimal totalSistema;

    @Column(name = "dinheiroesperado", precision = 12, scale = 2)
    private BigDecimal dinheiroEsperado;

    @Column(name = "dinheirocontado", precision = 12, scale = 2)
    private BigDecimal dinheiroContado;

    @Column(precision = 12, scale = 2)
    private BigDecimal diferenca;

    @Column(length = 500)
    private String observacao;
}
