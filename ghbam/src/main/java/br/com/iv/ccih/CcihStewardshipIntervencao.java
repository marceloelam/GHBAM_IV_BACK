package br.com.iv.ccih;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Parecer de stewardship da CCIH sobre um antimicrobiano do BAM (V317). Nao se apaga: so o desfecho muda. */
@Entity
@Table(name = "ccih_stewardship_intervencao")
public class CcihStewardshipIntervencao extends PanacheEntityBase {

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

    @Column(name = "antimicrobiano", nullable = false, length = 40)
    public String antimicrobiano;

    @Column(name = "dia_terapia")
    public Integer diaTerapia;

    @Column(name = "tipo", nullable = false, length = 30)
    public String tipo;

    @Column(name = "recomendacao", length = 1000)
    public String recomendacao;

    @Column(name = "registrado_em", nullable = false)
    public LocalDateTime registradoEm;

    @Column(name = "registrado_por", nullable = false, length = 120)
    public String registradoPor;

    @Column(name = "registrado_por_matricula", nullable = false, length = 40)
    public String registradoPorMatricula;

    @Column(name = "desfecho", nullable = false, length = 20)
    public String desfecho;

    @Column(name = "desfecho_em")
    public LocalDateTime desfechoEm;

    @Column(name = "desfecho_por", length = 120)
    public String desfechoPor;

    @Column(name = "desfecho_por_matricula", length = 40)
    public String desfechoPorMatricula;

    @Column(name = "desfecho_obs", length = 500)
    public String desfechoObs;
}
