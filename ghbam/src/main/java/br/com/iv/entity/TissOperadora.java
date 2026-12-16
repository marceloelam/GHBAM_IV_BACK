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

/** Operadora conveniada de uma unidade, com os padroes do contrato para a guia TISS (V268). */
@Data
@Entity
@Table(name = "tiss_operadora")
public class TissOperadora extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer idtissoperadora;

    @Column(nullable = false, length = 80)
    private String unidade;

    @Column(nullable = false, length = 6)
    private String registroans;

    @Column(nullable = false, length = 120)
    private String nome;

    /** Codigo que a operadora deu ao prestador no contrato (origem do cabecalho TISS). */
    @Column(name = "codigo_prestador", nullable = false, length = 20)
    private String codigoPrestador;

    @Column(name = "cnpj_prestador", length = 14)
    private String cnpjPrestador;

    @Column(name = "nome_prestador", length = 120)
    private String nomePrestador;

    @Column(name = "versao_tiss", nullable = false, length = 10)
    private String versaoTiss = "4.01.00";

    /** Tabela de dominio 87 (22 = TUSS procedimentos). */
    @Column(name = "tabela_padrao", nullable = false, length = 2)
    private String tabelaPadrao = "22";

    /** Tabela 23: 1 eletivo, 2 urgencia/emergencia. */
    @Column(name = "carater_padrao", nullable = false, length = 1)
    private String caraterPadrao = "2";

    /** Tabela 50 (tipo de atendimento). */
    @Column(name = "tipo_atendimento_padrao", nullable = false, length = 2)
    private String tipoAtendimentoPadrao = "11";

    /** Tabela 76 (regime de atendimento). */
    @Column(name = "regime_atendimento_padrao", nullable = false, length = 2)
    private String regimeAtendimentoPadrao = "01";

    /** V282: CODIGO (codigo na operadora) ou CNPJ, no cabecalho e no contratado do XML. */
    @Column(name = "identificacao_prestador", nullable = false, length = 6)
    private String identificacaoPrestador = "CODIGO";

    /** V282: proxima guia (campo 2). Nulo = numero da guia e o id da conta. */
    @Column(name = "proxima_guia")
    private Integer proximaGuia;

    @Column(name = "carencia_dias", nullable = false)
    private int carenciaDias;

    @Column(name = "sequencial_lote", nullable = false)
    private int sequencialLote;

    /** V289: dias entre o envio da conta e o pagamento (contrato); null = não informado. */
    @Column(name = "prazo_pagamento_dias")
    private Integer prazoPagamentoDias;

    /** V289: dias para recorrer de uma glosa a partir do demonstrativo; null = não informado. */
    @Column(name = "prazo_recurso_glosa_dias")
    private Integer prazoRecursoGlosaDias;

    /** V289: contato na operadora (nome, telefone, e-mail do setor de credenciamento). */
    @Column(length = 200)
    private String contato;

    @Column(nullable = false)
    private boolean ativo = true;

    @Column(name = "criado_em", nullable = false)
    private LocalDateTime criadoEm = LocalDateTime.now();

    @Column(name = "atualizado_por", length = 80)
    private String atualizadoPor;
}
