package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Permanencia do paciente na sala de recuperacao pos-anestesica. */
@Entity
@Table(name = "cirurgia_srpa")
public class CirurgiaSrpa extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idsrpa")
    public Long idsrpa;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "unidade")
    public String unidade;

    @Column(name = "leito")
    public String leito;

    @Column(name = "entrada_em")
    public LocalDateTime entradaEm;

    @Column(name = "saida_em")
    public LocalDateTime saidaEm;

    @Column(name = "destino")
    public String destino;

    @Column(name = "alta_por")
    public String altaPor;

    @Column(name = "alta_matricula")
    public String altaMatricula;

    @Column(name = "alta_conselho")
    public String altaConselho;

    @Column(name = "justificativa", columnDefinition = "TEXT")
    public String justificativa;

    @Column(name = "orientacoes", columnDefinition = "TEXT")
    public String orientacoes;

    @Column(name = "usuario_registro")
    public String usuarioRegistro;
}
