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

/** Folha da anestesia: sinais vitais, medicações e eventos por horário. Erro é cancelado com motivo, não apagado. */
@Entity
@Table(name = "cirurgia_monitorizacao")
public class CirurgiaMonitorizacao extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idregistro")
    public Long idregistro;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "horario")
    public LocalDateTime horario;

    @Column(name = "tipo")
    public String tipo;

    @Column(name = "pas")
    public Integer pas;

    @Column(name = "pad")
    public Integer pad;

    @Column(name = "fc")
    public Integer fc;

    @Column(name = "fr")
    public Integer fr;

    @Column(name = "spo2")
    public Integer spo2;

    @Column(name = "etco2")
    public Integer etco2;

    @Column(name = "temperatura")
    public BigDecimal temperatura;

    @Column(name = "descricao")
    public String descricao;

    @Column(name = "dose")
    public String dose;

    @Column(name = "via")
    public String via;

    @Column(name = "registrado_em")
    public LocalDateTime registradoEm;

    @Column(name = "matricula")
    public String matricula;

    @Column(name = "profissional")
    public String profissional;

    @Column(name = "cancelado_em")
    public LocalDateTime canceladoEm;

    @Column(name = "cancelado_por")
    public String canceladoPor;

    @Column(name = "cancelado_motivo", columnDefinition = "TEXT")
    public String canceladoMotivo;
}
