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

/** Avaliacao seriada na SRPA (Aldrete e Kroulik, dor e sinais vitais). */
@Entity
@Table(name = "cirurgia_srpa_avaliacao")
public class CirurgiaSrpaAvaliacao extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idavaliacao")
    public Long idavaliacao;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "atividade")
    public int atividade;

    @Column(name = "respiracao")
    public int respiracao;

    @Column(name = "circulacao")
    public int circulacao;

    @Column(name = "consciencia")
    public int consciencia;

    @Column(name = "saturacao")
    public int saturacao;

    @Column(name = "aldrete")
    public int aldrete;

    @Column(name = "dor")
    public Integer dor;

    @Column(name = "pa")
    public String pa;

    @Column(name = "fc")
    public Integer fc;

    @Column(name = "fr")
    public Integer fr;

    @Column(name = "spo2")
    public Integer spo2;

    @Column(name = "temperatura")
    public BigDecimal temperatura;

    @Column(name = "nausea")
    public boolean nausea;

    @Column(name = "sangramento")
    public boolean sangramento;

    @Column(name = "observacao", columnDefinition = "TEXT")
    public String observacao;

    @Column(name = "registrado_em")
    public LocalDateTime registradoEm;

    @Column(name = "matricula")
    public String matricula;

    @Column(name = "profissional")
    public String profissional;
}
