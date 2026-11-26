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

    public String getArquivoPDF() {
        return arquivoPDF;
    }

    public void setArquivoPDF(String arquivoPDF) {
        this.arquivoPDF = arquivoPDF;
    }
}