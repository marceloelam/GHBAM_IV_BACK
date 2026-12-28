package br.com.iv.ccih;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Precaucao/isolamento de um paciente internado (V307). Encerrar so preenche encerrado_*. */
@Entity
@Table(name = "ccih_isolamento")
public class CcihIsolamento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    public Long id;

    @Column(name = "unidade", nullable = false, length = 25)
    public String unidade;

    @Column(name = "idbam", nullable = false)
    public Integer idbam;

    @Column(name = "idpaciente")
    public Integer idpaciente;

    @Column(name = "setor", length = 120)
    public String setor;

    @Column(name = "leito", length = 80)
    public String leito;

    @Column(name = "tipo", nullable = false, length = 30)
    public String tipo;

    @Column(name = "motivo", nullable = false, length = 500)
    public String motivo;

    @Column(name = "microrganismo", length = 120)
    public String microrganismo;

    @Column(name = "iniciado_em", nullable = false)
    public LocalDateTime iniciadoEm;

    @Column(name = "iniciado_por", nullable = false, length = 120)
    public String iniciadoPor;

    @Column(name = "iniciado_por_matricula", nullable = false, length = 40)
    public String iniciadoPorMatricula;

    @Column(name = "encerrado_em")
    public LocalDateTime encerradoEm;

    @Column(name = "encerrado_por", length = 120)
    public String encerradoPor;

    @Column(name = "encerrado_por_matricula", length = 40)
    public String encerradoPorMatricula;

    @Column(name = "motivo_encerramento", length = 500)
    public String motivoEncerramento;
}
