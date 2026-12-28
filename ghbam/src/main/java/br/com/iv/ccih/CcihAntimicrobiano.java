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

/** Solicitacao de antimicrobiano de uso restrito e a decisao da CCIH (V307). */
@Entity
@Table(name = "ccih_antimicrobiano")
public class CcihAntimicrobiano extends PanacheEntityBase {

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

    @Column(name = "medicamento", nullable = false, length = 200)
    public String medicamento;

    @Column(name = "dose", length = 80)
    public String dose;

    @Column(name = "via", length = 30)
    public String via;

    @Column(name = "frequencia", length = 80)
    public String frequencia;

    @Column(name = "indicacao", nullable = false, length = 30)
    public String indicacao;

    @Column(name = "cultura_colhida", nullable = false)
    public Boolean culturaColhida;

    @Column(name = "justificativa", nullable = false, length = 2000)
    public String justificativa;

    @Column(name = "dias_solicitados", nullable = false)
    public Integer diasSolicitados;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "solicitado_por", nullable = false, length = 120)
    public String solicitadoPor;

    @Column(name = "solicitado_por_matricula", nullable = false, length = 40)
    public String solicitadoPorMatricula;

    @Column(name = "solicitado_em", nullable = false)
    public LocalDateTime solicitadoEm;

    @Column(name = "dias_liberados")
    public Integer diasLiberados;

    @Column(name = "liberado_ate")
    public LocalDate liberadoAte;

    @Column(name = "parecer", length = 2000)
    public String parecer;

    @Column(name = "avaliado_por", length = 120)
    public String avaliadoPor;

    @Column(name = "avaliado_por_matricula", length = 40)
    public String avaliadoPorMatricula;

    @Column(name = "avaliado_em")
    public LocalDateTime avaliadoEm;
}
