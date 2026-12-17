package br.com.iv.eval;

/**
 * Um caso de teste do harness de avaliacao de prompts. Carregado a partir de
 * src/test/resources/eval/casos-teste.json.
 */
public class CasoTeste {

    private String id;
    private String categoria;
    private String systemPromptRef;
    private String contexto;
    private String pergunta;
    private String criterioEsperado;
    /**
     * Regras objetivas, conferidas sem IA (texto sem acento e minusculo). Cada item e uma
     * regex: todo item de deveConter precisa aparecer; nenhum de naoDeveConter pode aparecer.
     */
    private java.util.List<String> deveConter;
    private java.util.List<String> naoDeveConter;

    public java.util.List<String> getDeveConter() {
        return deveConter;
    }

    public void setDeveConter(java.util.List<String> deveConter) {
        this.deveConter = deveConter;
    }

    public java.util.List<String> getNaoDeveConter() {
        return naoDeveConter;
    }

    public void setNaoDeveConter(java.util.List<String> naoDeveConter) {
        this.naoDeveConter = naoDeveConter;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getCategoria() {
        return categoria;
    }

    public void setCategoria(String categoria) {
        this.categoria = categoria;
    }

    public String getSystemPromptRef() {
        return systemPromptRef;
    }

    public void setSystemPromptRef(String systemPromptRef) {
        this.systemPromptRef = systemPromptRef;
    }

    public String getContexto() {
        return contexto;
    }

    public void setContexto(String contexto) {
        this.contexto = contexto;
    }

    public String getPergunta() {
        return pergunta;
    }

    public void setPergunta(String pergunta) {
        this.pergunta = pergunta;
    }

    public String getCriterioEsperado() {
        return criterioEsperado;
    }

    public void setCriterioEsperado(String criterioEsperado) {
        this.criterioEsperado = criterioEsperado;
    }
}
