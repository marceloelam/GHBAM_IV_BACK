package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Termo de consentimento cirúrgico ou anestésico. Nunca é apagado: é cancelado com motivo. */
@Entity
@Table(name = "cirurgia_consentimento")
public class CirurgiaConsentimento extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idconsentimento")
    public Long idconsentimento;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "tipo")
    public String tipo;

    @Column(name = "situacao")
    public String situacao;

    @Column(name = "texto", columnDefinition = "TEXT")
    public String texto;

    @Column(name = "assinante")
    public String assinante;

    @Column(name = "documento")
    public String documento;

    @Column(name = "parentesco")
    public String parentesco;

    @Column(name = "medico")
    public String medico;

    @Column(name = "testemunha")
    public String testemunha;

    @Column(name = "assinatura", columnDefinition = "TEXT")
    public String assinatura;

    @Column(name = "motivo", columnDefinition = "TEXT")
    public String motivo;

    @Column(name = "registrado_em")
    public LocalDateTime registradoEm;

    @Column(name = "matricula")
    public String matricula;

    @Column(name = "profissional")
    public String profissional;

    @Column(name = "cancelado_em")
    public LocalDateTime canceladoEm;

    @Column(name = "cancelado_por")
    public String canceladoPor;

    @Column(name = "cancelado_motivo", columnDefinition = "TEXT")
    public String canceladoMotivo;
}
