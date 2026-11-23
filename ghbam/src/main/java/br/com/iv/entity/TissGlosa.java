package br.com.iv.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/** Glosa lida do demonstrativo de analise de conta da operadora (V268). */
@Data
@Entity
@Table(name = "tiss_glosa")
public class TissGlosa extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idtissglosa;

    private Integer idtisslote;
    private Integer idtissconta;
    private Integer idtisscontaitem;

    @Column(name = "codigo_procedimento", length = 20)
    private String codigoProcedimento;

    /** Tabela de dominio 38 (motivos de glosa). */
    @Column(name = "codigo_glosa", length = 10)
    private String codigoGlosa;

    @Column(name = "descricao_glosa", length = 255)
    private String descricaoGlosa;

    @Column(name = "valor_informado", precision = 14, scale = 2)
    private BigDecimal valorInformado;

    @Column(name = "valor_glosado", precision = 14, scale = 2)
    private BigDecimal valorGlosado;

    @Column(name = "valor_liberado", precision = 14, scale = 2)
    private BigDecimal valorLiberado;

    @Column(name = "data_importacao", nullable = false)
    private LocalDateTime dataImportacao = LocalDateTime.now();

    @Column(length = 80)
    private String usuario;
}
