package br.com.iv.util;

public class ExameRequest {
    private String arquivoPDF;
    /** Lido do PDF no navegador (laboratorioResultadoInfeccioso.js); null = nao lido, mantem o que havia. */
    private java.util.List<java.util.Map<String, String>> resultadosInfecciosos;

    public java.util.List<java.util.Map<String, String>> getResultadosInfecciosos() {
        return resultadosInfecciosos;
    }

    public void setResultadosInfecciosos(java.util.List<java.util.Map<String, String>> resultadosInfecciosos) {
        this.resultadosInfecciosos = resultadosInfecciosos;
    }

    /** Exames lidos do PDF no navegador (laboratorioLoinc.js); null = nao lido, mantem os itens atuais. */
    private java.util.List<br.com.iv.dto.PedidoResultadoLaboratorioItemDto> itens;

    public java.util.List<br.com.iv.dto.PedidoResultadoLaboratorioItemDto> getItens() {
        return itens;
    }

    public void setItens(java.util.List<br.com.iv.dto.PedidoResultadoLaboratorioItemDto> itens) {
        this.itens = itens;
    }

    public String getArquivoPDF() {
        return arquivoPDF;
    }

    public void setArquivoPDF(String arquivoPDF) {
        this.arquivoPDF = arquivoPDF;
    }
}