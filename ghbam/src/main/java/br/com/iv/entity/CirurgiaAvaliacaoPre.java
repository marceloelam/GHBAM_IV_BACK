package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Avaliação pré-anestésica. Assinada, só muda se for reaberta com motivo. */
@Entity
@Table(name = "cirurgia_avaliacao_pre")
public class CirurgiaAvaliacaoPre extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idavaliacao")
    public Long idavaliacao;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "asa")
    public String asa;

    @Column(name = "conclusao")
    public String conclusao;

    @Column(name = "dados_json", columnDefinition = "TEXT")
    public String dadosJson;

    @Column(name = "assinado")
    public boolean assinado;

    @Column(name = "assinado_em")
    public LocalDateTime assinadoEm;

    @Column(name = "assinado_por")
    public String assinadoPor;

    @Column(name = "matricula")
    public String matricula;

    @Column(name = "conselho")
    public String conselho;

    @Column(name = "atualizado_em")
    public LocalDateTime atualizadoEm;
}
