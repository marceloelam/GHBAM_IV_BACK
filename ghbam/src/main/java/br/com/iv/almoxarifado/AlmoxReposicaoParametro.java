package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/** Como a unidade calcula o minimo e o maximo a partir do consumo. */
@Entity
@Table(name = "almox_reposicao_parametro")
public class AlmoxReposicaoParametro extends PanacheEntityBase {

    @Id
    @Column(name = "unidade", length = 20)
    public String unidade;

    /** Periodo usado para medir o consumo. */
    @Column(name = "janeladias", nullable = false)
    public Integer janelaDias = 90;

    /** Do pedido de compra ate o material chegar. */
    @Column(name = "prazodias", nullable = false)
    public Integer prazoDias = 30;

    /** Folga para atraso ou consumo maior. */
    @Column(name = "segurancadias", nullable = false)
    public Integer segurancaDias = 15;

    /** Para quantos dias cada compra deve durar. */
    @Column(name = "coberturadias", nullable = false)
    public Integer coberturaDias = 60;

    @Column(name = "atualizadopor", length = 80)
    public String atualizadoPor;

    @Column(name = "atualizadoem")
    public LocalDateTime atualizadoEm;
}
