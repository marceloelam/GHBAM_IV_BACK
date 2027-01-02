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

/** Saldo de um item em um lote/validade. Lote e validade vazios = material sem identificacao. */
@Entity
@Table(name = "almox_lote")
public class AlmoxLote extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idlote")
    public Long idlote;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    @Column(name = "lote", length = 60)
    public String lote;

    @Column(name = "validade")
    public LocalDate validade;

    @Column(name = "saldo", nullable = false, precision = 14, scale = 3)
    public BigDecimal saldo;

    /** Veio do saldo antigo por estimativa: conferir na prateleira. */
    @Column(name = "conferir", nullable = false)
    public Boolean conferir;

    /** Motivo do bloqueio; vazio = liberado. Bloqueado continua no saldo, mas nao sai para uso. */
    @Column(name = "bloqueio", length = 300)
    public String bloqueio;

    @Column(name = "bloqueadoem")
    public LocalDateTime bloqueadoEm;

    @Column(name = "bloqueadopor", length = 80)
    public String bloqueadoPor;

    @Column(name = "dataregistro")
    public LocalDateTime dataRegistro;

    @PrePersist
    public void prePersist() {
        if (dataRegistro == null) dataRegistro = LocalDateTime.now();
        if (saldo == null) saldo = BigDecimal.ZERO;
        if (conferir == null) conferir = Boolean.FALSE;
    }

    /** "lote A12, validade 2027-03-01" para log e mensagens. */
    public String rotulo() {
        return (lote == null ? "sem lote" : "lote " + lote) + (validade == null ? "" : ", validade " + validade);
    }
}
