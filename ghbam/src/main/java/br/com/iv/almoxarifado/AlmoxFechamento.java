package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Mes fechado do almoxarifado; competencia e o dia 1 do mes. */
@Entity
@Table(name = "almox_fechamento")
public class AlmoxFechamento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idfechamento")
    public Long idfechamento;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "competencia", nullable = false)
    public LocalDate competencia;

    @Column(name = "datafechamento")
    public LocalDateTime dataFechamento;

    @Column(name = "usuariofechamento", length = 80)
    public String usuarioFechamento;

    @PrePersist
    public void prePersist() {
        if (dataFechamento == null) dataFechamento = LocalDateTime.now();
    }
}
