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

/** Membro da CCIH no PCIH (V319): consultor ou executor. Sai com data de desligamento, nunca apagado. */
@Entity
@Table(name = "ccih_pcih_membro")
public class CcihPcihMembro extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 25)
    public String unidade;

    @Column(nullable = false, length = 160)
    public String nome;

    @Column(length = 40)
    public String matricula;

    @Column(nullable = false, length = 20)
    public String categoria;

    @Column(nullable = false, length = 20)
    public String funcao;

    @Column(nullable = false, length = 20)
    public String papel;

    @Column(name = "carga_horaria")
    public Integer cargaHoraria;

    @Column(name = "ato_nomeacao", length = 160)
    public String atoNomeacao;

    @Column(nullable = false)
    public LocalDate inicio;

    public LocalDate fim;

    @Column(name = "motivo_fim", length = 500)
    public String motivoFim;

    @Column(name = "criado_em", nullable = false)
    public LocalDateTime criadoEm;

    @Column(name = "criado_por", nullable = false, length = 120)
    public String criadoPor;

    @Column(name = "criado_por_matricula", nullable = false, length = 40)
    public String criadoPorMatricula;
}
