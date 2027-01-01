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

/** Reforco (valor positivo) ou anulacao (valor negativo) do empenho. */
@Entity
@Table(name = "almox_empenho_mov")
public class AlmoxEmpenhoMov extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idempenhomov")
    public Long idempenhomov;

    @Column(name = "idempenho", nullable = false)
    public Long idempenho;

    @Column(name = "tipo", nullable = false, length = 20)
    public String tipo;

    @Column(name = "valor", nullable = false, precision = 18, scale = 2)
    public BigDecimal valor;

    @Column(name = "motivo", columnDefinition = "text")
    public String motivo;

    @Column(name = "datamov")
    public LocalDateTime dataMov;

    @Column(name = "usuario", length = 80)
    public String usuario;

    @PrePersist
    public void prePersist() {
        if (dataMov == null) dataMov = LocalDateTime.now();
    }
}
