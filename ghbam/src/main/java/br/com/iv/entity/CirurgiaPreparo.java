package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Preparo pre-operatorio: consentimentos, jejum, antibiotico profilatico e leito de UTI. */
@Entity
@Table(name = "cirurgia_preparo")
public class CirurgiaPreparo extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idpreparo")
    public Long idpreparo;

    @Column(name = "idcirurgia")
    public int idcirurgia;

    @Column(name = "itens_json", columnDefinition = "TEXT")
    public String itensJson;

    @Column(name = "ultimo_alimento_em")
    public LocalDateTime ultimoAlimentoEm;

    @Column(name = "ultimo_alimento_tipo")
    public String ultimoAlimentoTipo;

    @Column(name = "ultimo_liquido_em")
    public LocalDateTime ultimoLiquidoEm;

    @Column(name = "antibiotico_indicado")
    public Boolean antibioticoIndicado;

    @Column(name = "antibiotico_nome")
    public String antibioticoNome;

    @Column(name = "antibiotico_em")
    public LocalDateTime antibioticoEm;

    @Column(name = "leito_uti")
    public String leitoUti;

    @Column(name = "observacao", columnDefinition = "TEXT")
    public String observacao;

    @Column(name = "atualizado_em")
    public LocalDateTime atualizadoEm;

    @Column(name = "usuario_registro")
    public String usuarioRegistro;
}
