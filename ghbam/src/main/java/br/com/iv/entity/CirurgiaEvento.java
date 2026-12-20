package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Trilha da cirurgia: quem fez, para qual paciente, o que fez e o que mudou. So recebe inclusao. */
@Entity
@Table(name = "cirurgia_evento")
public class CirurgiaEvento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idevento")
    public Long idevento;

    @Column(name = "idcirurgia")
    public Integer idcirurgia;

    @Column(name = "idespera")
    public Integer idespera;

    @Column(name = "idpaciente")
    public Integer idpaciente;

    @Column(name = "nomepaciente")
    public String nomepaciente;

    @Column(name = "unidade")
    public String unidade;

    @Column(name = "acao")
    public String acao;

    @Column(name = "detalhes", columnDefinition = "TEXT")
    public String detalhes;

    @Column(name = "justificativa", columnDefinition = "TEXT")
    public String justificativa;

    @Column(name = "matricula")
    public String matricula;

    @Column(name = "profissional")
    public String profissional;

    @Column(name = "cargo")
    public String cargo;

    @Column(name = "registrado_em")
    public LocalDateTime registradoEm;
}
