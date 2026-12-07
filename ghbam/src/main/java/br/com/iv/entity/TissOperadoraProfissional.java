package br.com.iv.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** Profissional credenciado num convenio; preenche o executor da guia (V282). */
@Data
@EqualsAndHashCode(callSuper = false)
@Entity
@Table(name = "tiss_operadora_profissional")
public class TissOperadoraProfissional extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idtissoperadoraprofissional;

    @Column(nullable = false)
    private Integer idtissoperadora;

    @Column(nullable = false, length = 80)
    private String nome;

    /** Sigla: CRM, COREN, CRO... */
    @Column(nullable = false, length = 10)
    private String conselho;

    @Column(name = "numero_conselho", nullable = false, length = 15)
    private String numeroConselho;

    @Column(name = "uf_conselho", nullable = false, length = 2)
    private String ufConselho;

    @Column(nullable = false, length = 10)
    private String cbo;

    @Column(name = "codigo_na_operadora", length = 20)
    private String codigoNaOperadora;

    @Column(nullable = false)
    private boolean ativo = true;
}
