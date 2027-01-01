package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Um lote enviado na transferencia. */
@Entity
@Table(name = "almox_transferencia_item")
public class AlmoxTransferenciaItem extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idtransferenciaitem")
    public Long idtransferenciaitem;

    @Column(name = "idtransferencia", nullable = false)
    public Long idtransferencia;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    @Column(name = "iditemdestino")
    public Long iditemDestino;

    @Column(name = "idlote", nullable = false)
    public Long idlote;

    @Column(name = "lote", length = 60)
    public String lote;

    @Column(name = "validade")
    public LocalDate validade;

    @Column(name = "quantidade", nullable = false, precision = 14, scale = 3)
    public BigDecimal quantidade;

    @Column(name = "quantidaderecebida", precision = 14, scale = 3)
    public BigDecimal quantidadeRecebida;

    @Column(name = "custounitario", nullable = false, precision = 14, scale = 4)
    public BigDecimal custoUnitario;
}
