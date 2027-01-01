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
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Nota de empenho: reserva de dinheiro para um fornecedor. ATIVO ou ENCERRADO. */
@Entity
@Table(name = "almox_empenho")
public class AlmoxEmpenho extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idempenho")
    public Long idempenho;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "numero", nullable = false, length = 40)
    public String numero;

    @Column(name = "ano", nullable = false)
    public Integer ano;

    @Column(name = "idfornecedor", nullable = false)
    public Long idfornecedor;

    @Column(name = "processo", length = 80)
    public String processo;

    /** Valor original; reforcos e anulacoes ficam em AlmoxEmpenhoMov. */
    @Column(name = "valor", nullable = false, precision = 18, scale = 2)
    public BigDecimal valor;

    @Column(name = "dataempenho", nullable = false)
    public LocalDate dataEmpenho;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "observacao", columnDefinition = "text")
    public String observacao;

    @Column(name = "dataregistro")
    public LocalDateTime dataRegistro;

    @Column(name = "usuarioregistro", length = 80)
    public String usuarioRegistro;

    @PrePersist
    public void prePersist() {
        if (dataRegistro == null) dataRegistro = LocalDateTime.now();
    }
}
