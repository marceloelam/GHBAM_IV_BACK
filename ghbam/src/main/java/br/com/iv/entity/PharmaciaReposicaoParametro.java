package br.com.iv.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/** Parametros do calculo de reposicao, valendo para a unidade inteira (V327). */
@Entity
@Table(name = "pharmacia_reposicao_parametro")
public class PharmaciaReposicaoParametro {
    @Id @Column(length = 20) public String unidade;
    @Column(name = "prazo_dias", nullable = false) public Integer prazoDias;
    @Column(name = "seguranca_dias", nullable = false) public Integer segurancaDias;
    @Column(name = "cobertura_dias", nullable = false) public Integer coberturaDias;
    @Column(name = "janela_dias", nullable = false) public Integer janelaDias;
    @Column(name = "atualizado_por", nullable = false, length = 40) public String atualizadoPor;
    @Column(name = "atualizado_em", nullable = false) public LocalDateTime atualizadoEm;
}
