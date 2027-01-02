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

/** Codigo de barras de um item; fator = quanto do estoque vem em cada leitura (caixa com 100 = 100). */
@Entity
@Table(name = "almox_item_codigo")
public class AlmoxItemCodigo extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idcodigo")
    public Long idcodigo;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    @Column(name = "codigo", nullable = false, length = 60)
    public String codigo;

    @Column(name = "fator", nullable = false, precision = 14, scale = 3)
    public BigDecimal fator;

    @Column(name = "dataregistro")
    public LocalDateTime dataRegistro;

    @Column(name = "usuarioregistro", length = 80)
    public String usuarioRegistro;

    @PrePersist
    public void prePersist() {
        if (dataRegistro == null) dataRegistro = LocalDateTime.now();
    }
}
