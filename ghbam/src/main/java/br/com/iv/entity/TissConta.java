package br.com.iv.entity;

import java.io.Serializable;
import java.math.BigDecimal;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

@Data
@Entity
@Table(name = "tiss_conta")
public class TissConta extends PanacheEntityBase implements Serializable {
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int idtissconta;

    @Column(columnDefinition = "integer default 0")
    private int bam;

    @Column(columnDefinition = "integer default 0")
    private int idpaciente;

    @Column(length = 120)
    private String nomepaciente;

    @Column(length = 25)
    private String unidade;

    @Column(length = 20)
    private String competencia;

    @Column(length = 20)
    private String tipo;

    @Column(length = 20)
    private String status;

    @Column(length = 120)
    private String operadora;

    @Column(length = 15)
    private String cnesprestador;

    @Column(length = 20)
    private String registroans;

    @Column(length = 120)
    private String plano;

    @Column(length = 40)
    private String numerocarteira;

    @Column(length = 40)
    private String numeroautorizacao;

    @Column(length = 20)
    private String dataabertura;

    @Column(length = 20)
    private String datafechamento;

    @Column(length = 80)
    private String criadoPor;

    @Column(length = 80)
    private String atualizadoPor;

    @Column(length = 30)
    private String origem;

    @Column(length = 700)
    private String observacao;

    @Column(precision = 14, scale = 2)
    private BigDecimal valorTotal;

    // V268: lote em que a guia saiu e o que a operadora devolveu no demonstrativo.
    private Integer idtisslote;

    @Column(length = 20)
    private String numeroguiaoperadora;

    @Column(precision = 14, scale = 2)
    private BigDecimal valorglosado;

    @Column(precision = 14, scale = 2)
    private BigDecimal valorliberado;

    // V281: guia de consulta. Nulo/SPSADT = guia SP/SADT (contas antigas).
    // Nome da coluna explicito: aqui o Hibernate usa o nome do campo (sem snake_case).
    @Column(name = "tipo_guia", length = 10)
    private String tipoGuia;

    @Column(name = "validade_carteira", length = 10)
    private String validadeCarteira;

    @Column(name = "atendimento_rn")
    private Boolean atendimentoRn;

    @Column(name = "nome_social", length = 70)
    private String nomeSocial;

    @Column(name = "indicacao_acidente", length = 1)
    private String indicacaoAcidente;

    @Column(name = "tipo_consulta", length = 1)
    private String tipoConsulta;

    @Column(name = "cobertura_especial", length = 2)
    private String coberturaEspecial;

    @Column(name = "regime_atendimento", length = 2)
    private String regimeAtendimento;

    @Column(name = "saude_ocupacional", length = 2)
    private String saudeOcupacional;

    // V282: numeracao propria da operadora e plano do cadastro.
    @Column(name = "numero_guia_prestador", length = 20)
    private String numeroGuiaPrestador;

    private Integer idtissplano;

    public static final String GUIA_CONSULTA = "CONSULTA";
    public static final String GUIA_SPSADT = "SPSADT";

    public boolean isGuiaConsulta() {
        return GUIA_CONSULTA.equalsIgnoreCase(tipoGuia);
    }
}
