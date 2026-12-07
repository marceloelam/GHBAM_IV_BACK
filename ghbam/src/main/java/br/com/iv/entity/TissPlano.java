package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** Plano de um convenio (V282). */
@Data
@EqualsAndHashCode(callSuper = false)
@Entity
@Table(name = "tiss_plano")
public class TissPlano extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idtissplano;

    @Column(nullable = false)
    private Integer idtissoperadora;

    @Column(nullable = false, length = 120)
    private String nome;

    @Column(length = 20)
    private String codigo;

    @Column(nullable = false)
    private boolean ativo = true;

    @Column(name = "criado_em", nullable = false)
    private LocalDateTime criadoEm = LocalDateTime.now();
}
