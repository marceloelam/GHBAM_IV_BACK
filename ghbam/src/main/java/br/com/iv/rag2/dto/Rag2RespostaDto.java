package br.com.iv.rag2.dto;

import java.util.List;

import lombok.Data;

@Data
public class Rag2RespostaDto {
    private String resposta;
    private List<Rag2FonteDto> fontes;
    private List<String> avisos;
    private String dataHoraConsulta;
    /** "IA" (resposta gerada pelo modelo) ou "PRONTUARIO_COMPLETO" (dados brutos do prontuário, sem passar pela IA). */
    private String modo;
    private Rag2PacienteBuscaDto paciente;
    /**
     * Contexto completo enviado a IA. So preenchido para a avaliacao automatica
     * (PromptEvaluationRunner modo real): chave ghbam.rag.eval-expor-contexto=true e
     * backend fora do modo de producao. Nulo em qualquer outro caso.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String contextoAvaliacao;
}
