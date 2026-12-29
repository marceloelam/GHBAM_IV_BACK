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

/** Paciente vinculado a uma investigacao de surto (V318). Removido fica marcado, nunca apagado. */
@Entity
@Table(name = "ccih_surto_caso")
public class CcihSurtoCaso extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "surto_id", nullable = false)
    public Long surtoId;

    @Column(nullable = false)
    public Integer idbam;

    public Integer idpaciente;

    @Column(nullable = false, length = 20)
    public String tipo;

    @Column(nullable = false, length = 20)
    public String classificacao;

    @Column(name = "data_caso", nullable = false)
    public LocalDate dataCaso;

    @Column(length = 120)
    public String setor;

    @Column(length = 120)
    public String microrganismo;

    @Column(length = 120)
    public String material;

    @Column(name = "ccih_caso_id")
    public Long ccihCasoId;

    @Column(name = "ccih_colonizacao_id")
    public Long ccihColonizacaoId;

    @Column(name = "vinculado_em", nullable = false)
    public LocalDateTime vinculadoEm;

    @Column(name = "vinculado_por", nullable = false, length = 120)
    public String vinculadoPor;

    @Column(name = "vinculado_por_matricula", nullable = false, length = 40)
    public String vinculadoPorMatricula;

    @Column(name = "removido_em")
    public LocalDateTime removidoEm;

    @Column(name = "removido_por_matricula", length = 40)
    public String removidoPorMatricula;

    @Column(name = "motivo_remocao", length = 500)
    public String motivoRemocao;
}
