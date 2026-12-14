package br.com.iv.cdss.entity;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Data;

// Avaliacao de ferida/lesao por pressao (V284). Somente inclusao: a evolucao da
// ferida e a sequencia de linhas com o mesmo valor em "lesao".
@Data
@Entity
@Table(name = "lesao_pele_avaliacao")
public class LesaoPeleAvaliacao extends PanacheEntityBase implements Serializable {
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 36, nullable = false)
    private String lesao;

    @Column(length = 25, nullable = false)
    private String unidade;

    @Column(nullable = false)
    private Integer idbam;

    private Integer idpaciente;

    @Column(length = 30, nullable = false)
    private String tipo;

    @Column(name = "local_corpo", length = 80, nullable = false)
    private String local;

    @Column(name = "presente_admissao", nullable = false)
    private boolean presenteAdmissao;

    @Column(length = 30)
    private String estagio;

    @Column(name = "comprimento_cm", precision = 5, scale = 1)
    private BigDecimal comprimento;

    @Column(name = "largura_cm", precision = 5, scale = 1)
    private BigDecimal largura;

    @Column(name = "profundidade_cm", precision = 5, scale = 1)
    private BigDecimal profundidade;

    @Column(length = 120)
    private String cobertura;

    @Column(length = 1000)
    private String observacao;

    @Column(nullable = false)
    private boolean resolvida;

    @Column(name = "avaliado_por", length = 120, nullable = false)
    private String avaliadoPor;

    @Column(name = "avaliado_por_matricula", length = 40, nullable = false)
    private String avaliadoPorMatricula;

    @Column(name = "avaliado_em", nullable = false)
    private LocalDateTime avaliadoEm;

    @PrePersist
    public void prePersist() {
        if (avaliadoEm == null) {
            avaliadoEm = LocalDateTime.now();
        }
    }
}
