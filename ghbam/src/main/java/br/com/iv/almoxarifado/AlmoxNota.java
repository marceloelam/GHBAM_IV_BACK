package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Nota fiscal eletronica importada, com o XML original guardado. */
@Entity
@Table(name = "almox_nota")
public class AlmoxNota extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idnota")
    public Long idnota;

    @Column(name = "unidade", nullable = false, length = 20)
    public String unidade;

    @Column(name = "chave", nullable = false, length = 44)
    public String chave;

    @Column(name = "numero", nullable = false, length = 20)
    public String numero;

    @Column(name = "serie", length = 10)
    public String serie;

    @Column(name = "cnpj", length = 20)
    public String cnpj;

    @Column(name = "emitente", length = 160)
    public String emitente;

    @Column(name = "dataemissao")
    public LocalDate dataEmissao;

    @Column(name = "valor", precision = 18, scale = 2)
    public BigDecimal valor;

    @Column(name = "idrecebimento")
    public Long idrecebimento;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "arquivo", nullable = false)
    public byte[] arquivo;

    @Column(name = "dataregistro")
    public LocalDateTime dataRegistro;

    @Column(name = "usuarioregistro", length = 80)
    public String usuarioRegistro;

    @PrePersist
    public void prePersist() {
        if (dataRegistro == null) dataRegistro = LocalDateTime.now();
        if (status == null) status = AlmoxRules.NOTA_ATIVA;
    }

    /** O recebimento foi recusado ou estornado por inteiro: a mesma nota pode ser lancada de novo. */
    static void liberar(Long idrecebimento, String status) {
        AlmoxNota.<AlmoxNota>find("idrecebimento = ?1", idrecebimento).list().forEach(n -> n.status = status);
    }
}
