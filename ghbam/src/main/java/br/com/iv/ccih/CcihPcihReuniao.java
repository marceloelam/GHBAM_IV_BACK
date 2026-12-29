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

/** Reuniao da CCIH com ata (V319): so recebe INSERT. */
@Entity
@Table(name = "ccih_pcih_reuniao")
public class CcihPcihReuniao extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 25)
    public String unidade;

    @Column(nullable = false)
    public LocalDate data;

    @Column(nullable = false, length = 20)
    public String tipo;

    @Column(nullable = false, length = 1000)
    public String participantes;

    @Column(nullable = false, length = 2000)
    public String pauta;

    @Column(nullable = false, length = 4000)
    public String deliberacoes;

    @Column(name = "criado_em", nullable = false)
    public LocalDateTime criadoEm;

    @Column(name = "criado_por", nullable = false, length = 120)
    public String criadoPor;

    @Column(name = "criado_por_matricula", nullable = false, length = 40)
    public String criadoPorMatricula;
}
