package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** Carteirinha de convenio do paciente (V282). Liga pelo registro ANS, vale em qualquer unidade. */
@Data
@EqualsAndHashCode(callSuper = false)
@Entity
@Table(name = "paciente_convenio")
public class PacienteConvenio extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idpacienteconvenio;

    @Column(nullable = false)
    private Integer idpaciente;

    @Column(nullable = false, length = 6)
    private String registroans;

    @Column(length = 120)
    private String operadora;

    @Column(length = 120)
    private String plano;

    @Column(name = "numero_carteira", nullable = false, length = 40)
    private String numeroCarteira;

    /** dd/MM/aaaa */
    @Column(length = 10)
    private String validade;

    /** aaaa-MM-dd; base da carencia. */
    @Column(name = "data_adesao", length = 10)
    private String dataAdesao;

    @Column(nullable = false)
    private boolean ativo = true;

    @Column(name = "criado_em", nullable = false)
    private LocalDateTime criadoEm = LocalDateTime.now();

    @Column(name = "atualizado_por", length = 80)
    private String atualizadoPor;
}
