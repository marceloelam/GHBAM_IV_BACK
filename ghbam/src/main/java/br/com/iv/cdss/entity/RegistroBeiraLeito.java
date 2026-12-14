package br.com.iv.cdss.entity;

import java.io.Serializable;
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

// Registro a beira do leito (V285): cuidado executado, transfusao ou contencao.
// As etapas de uma mesma transfusao/contencao/cuidado compartilham "grupo".
@Data
@Entity
@Table(name = "registro_beira_leito")
public class RegistroBeiraLeito extends PanacheEntityBase implements Serializable {
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 20, nullable = false)
    private String tipo;

    @Column(length = 80, nullable = false)
    private String grupo;

    @Column(length = 20, nullable = false)
    private String etapa;

    @Column(length = 25, nullable = false)
    private String unidade;

    @Column(nullable = false)
    private Integer idbam;

    private Integer idpaciente;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String dados;

    @Column(name = "registrado_por", length = 120, nullable = false)
    private String registradoPor;

    @Column(name = "registrado_por_matricula", length = 40, nullable = false)
    private String registradoPorMatricula;

    @Column(name = "registrado_em", nullable = false)
    private LocalDateTime registradoEm;

    @PrePersist
    public void prePersist() {
        if (registradoEm == null) {
            registradoEm = LocalDateTime.now();
        }
    }
}
