package br.com.iv.entity;

import java.time.LocalDateTime;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** O que cada cirurgiao usa em cada procedimento. Cirurgiao vazio = padrao da unidade. */
@Entity
@Table(name = "cirurgia_cartao_preferencia")
public class CirurgiaCartaoPreferencia extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idcartao")
    public Long idcartao;

    @Column(name = "unidade")
    public String unidade;

    @Column(name = "cirurgiao")
    public String cirurgiao;

    @Column(name = "procedimento_codigo")
    public String procedimentoCodigo;

    @Column(name = "procedimento_descricao")
    public String procedimentoDescricao;

    @Column(name = "posicao")
    public String posicao;

    @Column(name = "caixas", columnDefinition = "TEXT")
    public String caixas;

    @Column(name = "materiais", columnDefinition = "TEXT")
    public String materiais;

    @Column(name = "equipamentos", columnDefinition = "TEXT")
    public String equipamentos;

    @Column(name = "antibiotico")
    public String antibiotico;

    @Column(name = "duracao_min")
    public Integer duracaoMin;

    @Column(name = "observacao", columnDefinition = "TEXT")
    public String observacao;

    @Column(name = "ativo")
    public boolean ativo;

    @Column(name = "atualizado_em")
    public LocalDateTime atualizadoEm;

    @Column(name = "usuario_registro")
    public String usuarioRegistro;
}
