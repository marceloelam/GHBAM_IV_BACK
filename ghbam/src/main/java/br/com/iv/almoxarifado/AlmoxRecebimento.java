package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Entrega do fornecedor: PROVISORIO (em conferencia, fora do estoque), DEFINITIVO, RECUSADO ou ESTORNADO. */
@Entity
@Table(name = "almox_recebimento")
public class AlmoxRecebimento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idrecebimento")
    public Long idrecebimento;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "idcompra", nullable = false)
    public Long idcompra;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "notafiscal", length = 60)
    public String notaFiscal;

    @Column(name = "comissao", columnDefinition = "text")
    public String comissao;

    @Column(name = "motivo", columnDefinition = "text")
    public String motivo;

    /** Valor aceito; zero enquanto esta em conferencia. */
    @Column(name = "valor", nullable = false, precision = 18, scale = 2)
    public BigDecimal valor;

    @Column(name = "dataprovisorio")
    public LocalDateTime dataProvisorio;

    @Column(name = "usuarioprovisorio", length = 80)
    public String usuarioProvisorio;

    @Column(name = "datadefinitivo")
    public LocalDateTime dataDefinitivo;

    @Column(name = "usuariodefinitivo", length = 80)
    public String usuarioDefinitivo;

    @PrePersist
    public void prePersist() {
        if (valor == null) valor = BigDecimal.ZERO;
    }
}
