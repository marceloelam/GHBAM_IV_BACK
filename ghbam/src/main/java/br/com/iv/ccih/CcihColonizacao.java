package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Marcacao permanente de multirresistente no paciente (V316). Encerrar so preenche encerrado_*. */
@Entity
@Table(name = "ccih_colonizacao")
public class CcihColonizacao extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "idpaciente", nullable = false)
    public Integer idpaciente;

    @Column(name = "unidade", nullable = false, length = 25)
    public String unidade;

    @Column(name = "idbam")
    public Integer idbam;

    @Column(name = "perfil", nullable = false, length = 30)
    public String perfil;

    @Column(name = "microrganismo", length = 120)
    public String microrganismo;

    @Column(name = "material", length = 120)
    public String material;

    @Column(name = "identificado_em", nullable = false)
    public LocalDate identificadoEm;

    @Column(name = "observacao", length = 500)
    public String observacao;

    @Column(name = "registrado_em", nullable = false)
    public LocalDateTime registradoEm;

    @Column(name = "registrado_por", nullable = false, length = 120)
    public String registradoPor;

    @Column(name = "registrado_por_matricula", nullable = false, length = 40)
    public String registradoPorMatricula;

    @Column(name = "encerrado_em")
    public LocalDateTime encerradoEm;

    @Column(name = "encerrado_por", length = 120)
    public String encerradoPor;

    @Column(name = "encerrado_por_matricula", length = 40)
    public String encerradoPorMatricula;

    @Column(name = "motivo_encerramento", length = 500)
    public String motivoEncerramento;
}
