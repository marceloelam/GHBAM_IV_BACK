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

/** Cultura lançada pela CCIH (V320). Anulada com motivo, nunca apagada. */
@Entity
@Table(name = "ccih_cultura")
public class CcihCultura extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 25)
    public String unidade;

    @Column(nullable = false)
    public Integer idbam;

    @Column(nullable = false)
    public Integer idpaciente;

    @Column(length = 120)
    public String setor;

    @Column(name = "data_coleta", nullable = false)
    public LocalDate dataColeta;

    @Column(name = "data_resultado")
    public LocalDate dataResultado;

    @Column(nullable = false, length = 30)
    public String material;

    @Column(nullable = false, length = 20)
    public String resultado;

    @Column(length = 120)
    public String microrganismo;

    @Column(nullable = false)
    public boolean contaminante;

    @Column(length = 20)
    public String perfil;

    @Column(length = 20)
    public String aquisicao;

    @Column(length = 120)
    public String laboratorio;

    @Column(length = 500)
    public String observacao;

    @Column(name = "criado_em", nullable = false)
    public LocalDateTime criadoEm;

    @Column(name = "criado_por", nullable = false, length = 120)
    public String criadoPor;

    @Column(name = "criado_por_matricula", nullable = false, length = 40)
    public String criadoPorMatricula;

    @Column(name = "anulado_em")
    public LocalDateTime anuladoEm;

    @Column(name = "anulado_por", length = 120)
    public String anuladoPor;

    @Column(name = "anulado_por_matricula", length = 40)
    public String anuladoPorMatricula;

    @Column(name = "motivo_anulacao", length = 500)
    public String motivoAnulacao;
}
