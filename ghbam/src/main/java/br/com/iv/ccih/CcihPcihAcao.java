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

/** Acao do plano anual do PCIH (V319). Concluida ou cancelada nao muda mais. */
@Entity
@Table(name = "ccih_pcih_acao")
public class CcihPcihAcao extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 25)
    public String unidade;

    @Column(nullable = false)
    public Integer ano;

    @Column(nullable = false, length = 20)
    public String eixo;

    @Column(nullable = false, length = 200)
    public String titulo;

    @Column(length = 500)
    public String meta;

    @Column(nullable = false, length = 160)
    public String responsavel;

    @Column(nullable = false)
    public LocalDate prazo;

    @Column(nullable = false, length = 20)
    public String status;

    @Column(length = 1000)
    public String resultado;

    @Column(name = "criado_em", nullable = false)
    public LocalDateTime criadoEm;

    @Column(name = "criado_por", nullable = false, length = 120)
    public String criadoPor;

    @Column(name = "criado_por_matricula", nullable = false, length = 40)
    public String criadoPorMatricula;

    @Column(name = "atualizado_em")
    public LocalDateTime atualizadoEm;

    @Column(name = "atualizado_por", length = 120)
    public String atualizadoPor;

    @Column(name = "atualizado_por_matricula", length = 40)
    public String atualizadoPorMatricula;
}
