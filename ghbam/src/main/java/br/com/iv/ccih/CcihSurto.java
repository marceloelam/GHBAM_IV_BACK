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

/** Investigacao de surto da CCIH (V318). Nao se apaga: descartar e encerrar ficam no historico. */
@Entity
@Table(name = "ccih_surto")
public class CcihSurto extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 25)
    public String unidade;

    @Column(nullable = false, length = 160)
    public String titulo;

    @Column(nullable = false, length = 120)
    public String agente;

    @Column(length = 20)
    public String perfil;

    @Column(length = 300)
    public String setores;

    @Column(name = "definicao_caso", nullable = false, length = 1000)
    public String definicaoCaso;

    @Column(nullable = false, length = 20)
    public String origem;

    @Column(nullable = false, length = 20)
    public String status;

    @Column(name = "aberto_em", nullable = false)
    public LocalDateTime abertoEm;

    @Column(name = "aberto_por", nullable = false, length = 120)
    public String abertoPor;

    @Column(name = "aberto_por_matricula", nullable = false, length = 40)
    public String abertoPorMatricula;

    @Column(name = "concluido_em")
    public LocalDateTime concluidoEm;

    @Column(length = 1000)
    public String conclusao;

    @Column(name = "notificado_em")
    public LocalDate notificadoEm;

    @Column(name = "notificado_orgao", length = 120)
    public String notificadoOrgao;

    @Column(name = "notificado_protocolo", length = 80)
    public String notificadoProtocolo;
}
