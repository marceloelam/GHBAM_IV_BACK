package br.com.iv.ccih;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Historico da investigacao de surto (V318): so recebe INSERT. */
@Entity
@Table(name = "ccih_surto_evento")
public class CcihSurtoEvento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "surto_id", nullable = false)
    public Long surtoId;

    @Column(nullable = false, length = 30)
    public String tipo;

    @Column(length = 30)
    public String medida;

    @Column(nullable = false, length = 2000)
    public String descricao;

    @Column(name = "criado_em", nullable = false)
    public LocalDateTime criadoEm;

    @Column(name = "criado_por", nullable = false, length = 120)
    public String criadoPor;

    @Column(name = "criado_por_matricula", nullable = false, length = 40)
    public String criadoPorMatricula;
}
