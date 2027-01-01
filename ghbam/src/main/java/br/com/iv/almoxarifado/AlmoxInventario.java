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

/** Inventario do almoxarifado: CONTAGEM, FECHADO ou CANCELADO. */
@Entity
@Table(name = "almox_inventario")
public class AlmoxInventario extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idinventario")
    public Long idinventario;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "tipo", nullable = false, length = 20)
    public String tipo;

    @Column(name = "grupo", length = 30)
    public String grupo;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "comissao", columnDefinition = "text")
    public String comissao;

    @Column(name = "observacao", columnDefinition = "text")
    public String observacao;

    @Column(name = "justificativa", columnDefinition = "text")
    public String justificativa;

    @Column(name = "itenscontados")
    public Integer itensContados;

    @Column(name = "itenscorretos")
    public Integer itensCorretos;

    @Column(name = "valordiferenca", precision = 18, scale = 2)
    public BigDecimal valorDiferenca;

    @Column(name = "dataabertura")
    public LocalDateTime dataAbertura;

    @Column(name = "usuarioabertura", length = 80)
    public String usuarioAbertura;

    @Column(name = "dataencerramento")
    public LocalDateTime dataEncerramento;

    @Column(name = "usuarioencerramento", length = 80)
    public String usuarioEncerramento;

    @PrePersist
    public void prePersist() {
        if (dataAbertura == null) dataAbertura = LocalDateTime.now();
    }
}
