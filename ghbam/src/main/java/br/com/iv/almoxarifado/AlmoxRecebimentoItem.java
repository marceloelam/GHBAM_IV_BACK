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

/** O que veio de cada item do pedido nesta entrega. */
@Entity
@Table(name = "almox_recebimento_item")
public class AlmoxRecebimentoItem extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idrecebimentoitem")
    public Long idrecebimentoitem;

    @Column(name = "idrecebimento", nullable = false)
    public Long idrecebimento;

    @Column(name = "idcompraitem", nullable = false)
    public Long idcompraitem;

    @Column(name = "quantidade", nullable = false, precision = 14, scale = 3)
    public BigDecimal quantidade;

    @Column(name = "quantidadeaceita", precision = 14, scale = 3)
    public BigDecimal quantidadeAceita;

    @Column(name = "quantidadeestornada", precision = 14, scale = 3)
    public BigDecimal quantidadeEstornada;

    @Column(name = "custounitario", precision = 14, scale = 4)
    public BigDecimal custoUnitario;

    @Column(name = "lote", length = 60)
    public String lote;

    @Column(name = "validade")
    public LocalDate validade;
}
