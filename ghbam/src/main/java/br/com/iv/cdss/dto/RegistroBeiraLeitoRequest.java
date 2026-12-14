package br.com.iv.cdss.dto;

import java.util.Map;

import lombok.Data;

/** Autor, unidade e horario vem da sessao e do servidor. */
@Data
public class RegistroBeiraLeitoRequest {
    private Integer idbam;
    /** CUIDADO, TRANSFUSAO ou CONTENCAO. */
    private String tipo;
    private String etapa;
    /** CUIDADO: uuid do item da SAE. Vazio para iniciar transfusao/contencao. */
    private String grupo;
    private Map<String, String> dados;
}
