package br.com.iv.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnore;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/** Lote de guias TISS gerado para uma operadora (V268). O XML fica guardado como saiu. */
@Data
@Entity
@Table(name = "tiss_lote")
public class TissLote extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idtisslote;

    @Column(nullable = false, length = 80)
    private String unidade;

    @Column(nullable = false, length = 6)
    private String registroans;

    @Column(name = "numero_lote", nullable = false, length = 12)
    private String numeroLote;

    @Column(name = "data_geracao", nullable = false)
    private LocalDateTime dataGeracao = LocalDateTime.now();

    @Column(name = "quantidade_guias", nullable = false)
    private int quantidadeGuias;

    @Column(name = "valor_total", nullable = false, precision = 14, scale = 2)
    private BigDecimal valorTotal = BigDecimal.ZERO;

    @Column(length = 32)
    private String hash;

    /** GERADO, ENVIADO (protocolo informado) ou RETORNADO (demonstrativo importado). */
    @Column(nullable = false, length = 20)
    private String status = "GERADO";

    @Column(length = 40)
    private String protocolo;

    @Column(length = 80)
    private String usuario;

    /** CONSULTA ou SPSADT (V281); nulo = lote antigo, SP/SADT. */
    @Column(name = "tipo_guia", length = 10)
    private String tipoGuia;

    // Fora da listagem: so sai pelo endpoint de download.
    @JsonIgnore
    @Column(columnDefinition = "text")
    private String xml;
}
