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

/** Caso de IRAS notificado a CCIH (V307). Descarte so muda o status: nada e apagado. */
@Entity
@Table(name = "ccih_caso")
public class CcihCaso extends PanacheEntityBase {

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

    @Column(name = "sitio", nullable = false, length = 30)
    public String sitio;

    @Column(name = "criterio", nullable = false, length = 20)
    public String criterio;

    @Column(name = "data_diagnostico", nullable = false)
    public LocalDate dataDiagnostico;

    @Column(name = "microrganismo", length = 120)
    public String microrganismo;

    @Column(name = "perfil_resistencia", length = 40)
    public String perfilResistencia;

    @Column(name = "material", length = 80)
    public String material;

    @Column(name = "descricao", length = 2000)
    public String descricao;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "notificado_por", nullable = false, length = 120)
    public String notificadoPor;

    @Column(name = "notificado_por_matricula", nullable = false, length = 40)
    public String notificadoPorMatricula;

    @Column(name = "notificado_em", nullable = false)
    public LocalDateTime notificadoEm;

    @Column(name = "avaliado_por", length = 120)
    public String avaliadoPor;

    @Column(name = "avaliado_por_matricula", length = 40)
    public String avaliadoPorMatricula;

    @Column(name = "avaliado_em")
    public LocalDateTime avaliadoEm;

    @Column(name = "motivo_descarte", length = 500)
    public String motivoDescarte;
}
