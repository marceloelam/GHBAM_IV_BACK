package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** O que o produto do fornecedor e no nosso estoque; aprendido na primeira nota importada. */
@Entity
@Table(name = "almox_fornecedor_item")
public class AlmoxFornecedorItem extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idfornecedoritem")
    public Long idfornecedoritem;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "cnpj", nullable = false, length = 20)
    public String cnpj;

    @Column(name = "codigo", nullable = false, length = 60)
    public String codigo;

    @Column(name = "iditem", nullable = false)
    public Long iditem;

    @Column(name = "fator", nullable = false, precision = 14, scale = 3)
    public BigDecimal fator;
}
