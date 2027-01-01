package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** Retrato do item no mes fechado (nao muda se o cadastro mudar depois). */
@Entity
@Table(name = "almox_fechamento_item")
public class AlmoxFechamentoItem extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idfechamentoitem")
    public Long idfechamentoitem;

    @Column(name = "idfechamento", nullable = false)
    public Long idfechamento;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    @Column(name = "descricao", nullable = false, length = 160)
    public String descricao;

    @Column(name = "unidademedida", nullable = false, length = 20)
    public String unidadeMedida;

    @Column(name = "grupo", nullable = false, length = 30)
    public String grupo;

    @Column(name = "qtdinicial", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdInicial;

    @Column(name = "qtdentradas", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdEntradas;

    @Column(name = "qtdsaidas", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdSaidas;

    @Column(name = "qtdperdas", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdPerdas;

    /** Recebido de outras unidades menos enviado a elas. */
    @Column(name = "qtdtransferencias", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdTransferencias;

    @Column(name = "valortransferencias", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorTransferencias;

    @Column(name = "qtdajustes", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdAjustes;

    @Column(name = "qtdfinal", nullable = false, precision = 14, scale = 3)
    public BigDecimal qtdFinal;

    @Column(name = "valorinicial", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorInicial;

    @Column(name = "valorentradas", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorEntradas;

    @Column(name = "valorsaidas", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorSaidas;

    @Column(name = "valorperdas", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorPerdas;

    @Column(name = "valorajustes", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorAjustes;

    @Column(name = "valorfinal", nullable = false, precision = 18, scale = 2)
    public BigDecimal valorFinal;
}
