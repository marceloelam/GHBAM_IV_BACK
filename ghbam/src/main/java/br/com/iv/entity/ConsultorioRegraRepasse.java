package br.com.iv.entity;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/** Regra de repasse do consultório (V288). Campo vazio = vale para todos; a regra mais específica vence. */
@Data
@Entity
@Table(name = "consultorioregrarepasse")
public class ConsultorioRegraRepasse extends PanacheEntityBase implements Serializable {
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idconsultorioregrarepasse")
    private int idconsultorioregrarepasse;

    @Column(name = "unidade", length = 25)
    private String unidade;

    @Column(name = "profissional", length = 120)
    private String profissional;

    @Column(name = "convenio", length = 80)
    private String convenio;

    @Column(name = "idprocedimentoconsultorio")
    private Integer idprocedimentoConsultorio;

    /** PERCENTUAL ou FIXO */
    @Column(name = "tipo", length = 12)
    private String tipo;

    @Column(name = "valor", precision = 12, scale = 2)
    private BigDecimal valor;

    @Column(name = "vigenciainicio")
    private LocalDate vigenciaInicio;

    @Column(name = "vigenciafim")
    private LocalDate vigenciaFim;

    @Column(name = "ativo", length = 1)
    private String ativo;

    @Column(name = "observacao", length = 255)
    private String observacao;

    @Column(name = "criadoem")
    private LocalDateTime criadoEm;

    @Column(name = "criadopor", length = 80)
    private String criadoPor;

    @Column(name = "atualizadoem")
    private LocalDateTime atualizadoEm;

    @Column(name = "atualizadopor", length = 80)
    private String atualizadoPor;
}
