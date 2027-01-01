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

/** Um lote (ou item sem saldo) a contar no inventario. */
@Entity
@Table(name = "almox_inventario_linha")
public class AlmoxInventarioLinha extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idlinha")
    public Long idlinha;

    @Column(name = "idinventario", nullable = false)
    public Long idinventario;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    /** Nulo: o item nao tinha saldo na abertura. */
    @Column(name = "idlote")
    public Long idlote;

    @Column(name = "saldoabertura", nullable = false, precision = 14, scale = 3)
    public BigDecimal saldoAbertura;

    /** Saldo do sistema quando a contagem foi lancada; a diferenca e medida contra ele. */
    @Column(name = "saldocontagem", precision = 14, scale = 3)
    public BigDecimal saldoContagem;

    @Column(name = "contado", precision = 14, scale = 3)
    public BigDecimal contado;

    @Column(name = "contagemanterior", precision = 14, scale = 3)
    public BigDecimal contagemAnterior;

    @Column(name = "recontado", nullable = false)
    public Boolean recontado;

    @Column(name = "valordiferenca", precision = 18, scale = 2)
    public BigDecimal valorDiferenca;

    @Column(name = "usuariocontagem", length = 80)
    public String usuarioContagem;

    @Column(name = "datacontagem")
    public LocalDateTime dataContagem;

    @PrePersist
    public void prePersist() {
        if (recontado == null) recontado = Boolean.FALSE;
        if (saldoAbertura == null) saldoAbertura = BigDecimal.ZERO;
    }
}
