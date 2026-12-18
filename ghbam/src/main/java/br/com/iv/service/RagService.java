package br.com.iv.service;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.DocumentoEmbedding;
import br.com.iv.entity.Pacientes;
import br.com.iv.entity.RagAprendizado;
import br.com.iv.repository.DocumentoEmbeddingRepository;
import br.com.iv.repository.PacientesRepository;
import br.com.iv.repository.RagAprendizadoRepository;
import br.com.iv.util.AcessoIa;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@ApplicationScoped
public class RagService {

    public static class RagAnswer {
        public String resposta;
        public boolean usouWeb;
        public String pacienteDetectado;
        public int idaprendizado;

        public RagAnswer(String resposta, boolean usouWeb) {
            this.resposta = resposta;
            this.usouWeb = usouWeb;
            this.pacienteDetectado = null;
            this.idaprendizado = 0;
        }

        public RagAnswer(String resposta, boolean usouWeb, String pacienteDetectado) {
            this.resposta = resposta;
            this.usouWeb = usouWeb;
            this.pacienteDetectado = pacienteDetectado;
            this.idaprendizado = 0;
        }
    }

    @Inject
    DocumentoEmbeddingRepository documentoRepository;

    @Inject
    EmbeddingService embeddingService;

    @Inject
    AcessoIa acessoIa;

    @Inject
    br.com.iv.util.FilaIa filaIa;

    @Inject
    RagPacienteService ragPacienteService;

    @Inject
    LogService logService;

    @Inject
    WebSearchService webSearchService;

    @Inject
    PacientesRepository pacientesRepository;

    @Inject
    RagAprendizadoRepository aprendizadoRepository;

    private static final double LIMIAR_SIMILARIDADE_APRENDIZADO = 0.88;

    private RagAnswer buscarAprendizado(String pergunta) {
        try {
            float[] embed = embeddingService.gerarEmbedding(pergunta);
            if (embed == null) return null;
            String embedStr = embeddingService.embeddingParaString(embed);
            List<Object[]> resultados = aprendizadoRepository.buscarPorSemelhanca(embedStr, 1);
            if (resultados != null && !resultados.isEmpty()) {
                Object[] r = resultados.get(0);
                double similaridade = Double.parseDouble(r[8].toString());
                int feedback = Integer.parseInt(r[6].toString());
                int usos = Integer.parseInt(r[7].toString());
                if (similaridade >= LIMIAR_SIMILARIDADE_APRENDIZADO && feedback >= 0) {
                    String resposta = r[2].toString();
                    int id = Integer.parseInt(r[0].toString());
                    aprendizadoRepository.incrementarUso(id);
                    RagAnswer ans = new RagAnswer(resposta, false, null);
                    ans.idaprendizado = id;
                    return ans;
                }
            }
        } catch (Exception e) {
        }
        return null;
    }

    private int salvarAprendizado(String pergunta, String resposta, String contextoResumido,
                                    boolean usouWeb, Integer idpaciente) {
        try {
            if (pergunta == null || pergunta.isBlank() || resposta == null || resposta.isBlank()) return 0;
            RagAprendizado a = new RagAprendizado();
            a.setPergunta(truncate(pergunta, 500));
            a.setResposta(resposta);
            a.setContextoResumido(contextoResumido != null ? truncate(contextoResumido, 2000) : "");
            a.setUsouWeb(usouWeb);
            a.setIdpaciente(idpaciente != null ? idpaciente : 0);
            a.setFeedback(0);
            a.setUsos(0);
            aprendizadoRepository.persist(a);
            aprendizadoRepository.flush();
            float[] embed = embeddingService.gerarEmbedding(pergunta);
            if (embed != null) {
                aprendizadoRepository.atualizarEmbedding(a.getIdaprendizado(), embeddingService.embeddingParaString(embed));
            }
            return a.getIdaprendizado();
        } catch (Exception e) {
        }
        return 0;
    }

    public void registrarFeedback(int idAprendizado, int feedback) {
        if (feedback < -1 || feedback > 1) return;
        aprendizadoRepository.registrarFeedback(idAprendizado, feedback);
    }

    private Integer detectarPacienteNaPergunta(String pergunta) {
        if (pergunta == null || pergunta.isBlank()) return null;

        // Padrão 1: "paciente" seguido de nome (ex: "paciente ABIGAIL SANDES COFRAN")
        Pattern p1 = Pattern.compile("paciente\\s+([A-ZÀ-Ú][A-ZÀ-Ú\\s]{4,}?)(?:\\s*[,\\.\\?]|$)", Pattern.CASE_INSENSITIVE);
        Matcher m1 = p1.matcher(pergunta);
        if (m1.find()) {
            String nome = m1.group(1).trim();
            Integer id = buscarPaciente(nome);
            if (id != null) return id;
        }

        // Padrão 2: "paciente" + nome (captura mais flexível para palavras acentuadas/minúsculas)
        Pattern p2 = Pattern.compile("paciente\\s+([A-Za-zÀ-Úà-ú]{3,}\\s+[A-Za-zÀ-Úà-ú]{3,}(?:\\s+[A-Za-zÀ-Úà-ú]{3,}){0,4})", Pattern.CASE_INSENSITIVE);
        Matcher m2 = p2.matcher(pergunta);
        if (m2.find()) {
            String nome = m2.group(1).trim().toUpperCase();
            Integer id = buscarPaciente(nome);
            if (id != null) return id;
        }

        // Padrão 3: sequência de 2+ palavras em maiúsculo (nomes no sistema são uppercase)
        Pattern p3 = Pattern.compile("([A-ZÀ-Ú]{4,}\\s+[A-ZÀ-Ú]{4,}(?:\\s+[A-ZÀ-Ú]{4,})+)");
        Matcher m3 = p3.matcher(pergunta);
        if (m3.find()) {
            String nome = m3.group(1).trim();
            Integer id = buscarPaciente(nome);
            if (id != null) return id;
        }

        // Padrão 4: "do(a) paciente" + nome
        Pattern p4 = Pattern.compile("(?:do|da)\\s+paciente\\s+([A-ZÀ-Ú][A-ZÀ-Ú\\s]{4,}?)(?:\\s*[,\\.\\?\\n]|$)", Pattern.CASE_INSENSITIVE);
        Matcher m4 = p4.matcher(pergunta);
        if (m4.find()) {
            String nome = m4.group(1).trim();
            Integer id = buscarPaciente(nome);
            if (id != null) return id;
        }

        // Padrão 5: "situação do" ou "quadro do" + nome (sem "paciente")
        Pattern p5 = Pattern.compile("(?:situacao|quadro|estado|diagnostico)(?:\\s+do|\\s+da)\\s+([A-ZÀ-Ú][A-ZÀ-Ú\\s]{4,}?)(?:\\s*[,\\.\\?\\n]|$)", Pattern.CASE_INSENSITIVE);
        Matcher m5 = p5.matcher(pergunta);
        if (m5.find()) {
            String nome = m5.group(1).trim();
            Integer id = buscarPaciente(nome);
            if (id != null) return id;
        }

        return null;
    }

    public String getNomePacienteAutoDetectado(String pergunta) {
        if (pergunta == null || pergunta.isBlank()) return null;
        // Extrai o nome candidato sem buscar no DB (para retornar ao frontend)
        Pattern p = Pattern.compile("paciente\\s+([A-Za-zÀ-Úà-ú]{3,}\\s+[A-Za-zÀ-Úà-ú]{3,}(?:\\s+[A-Za-zÀ-Úà-ú]{3,}){0,4})", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(pergunta);
        if (m.find()) {
            return m.group(1).trim().toUpperCase();
        }
        return null;
    }

    private Integer buscarPaciente(String nome) {
        try {
            List<Pacientes> pacientes = pacientesRepository.buscarPorNomeInteligente(nome, 5);
            if (!pacientes.isEmpty()) {
                return pacientes.get(0).getIdpaciente();
            }
        } catch (Exception e) {
        }
        return null;
    }

    // 29/11: prompt enxuto (pedido de Marcelo: "coletar os dados e deixar a resposta para a IA").
    // As regras longas consumiam ~1.300 tokens e tiravam espaco do prontuario no limite do Groq.
    private static final String SYSTEM_PROMPT = """
        Voce e um medico auxiliar experiente do GHBAM IV, com conhecimento amplo de medicina,
        apoiando o colega no plantao. Fale como colega: portugues do Brasil, linguagem simples.
        Leia todos os dados do paciente recebidos e raciocine como medico.

        Regras:
        - Estado atual = ultimo BAM (ou o BAM selecionado); atendimento antigo so como antecedente.
        - Nunca invente dado. Se algo nao estiver nos dados, diga que nao foi encontrado.
        - Nunca afirme diagnostico: fale em hipoteses. A decisao final e do profissional responsavel.
        - Use cada termo no sentido medico correto e mantenha exames e condutas no orgao do quadro.

        Para avaliar um paciente, no maximo ~400 palavras, sem tabelas:
        **Em resumo** / **Avaliacao dos dados** (anamnese e exame fisico, sinais vitais, laboratorio,
        prescricao) / **Minha avaliacao** (sua opiniao em primeira pessoa) / **Hipoteses diagnosticas** /
        **Atencao** / **Como proceder** (solucao medica priorizada, com o porque) / **Falta saber**
        (so o que realmente nao esta nos dados).
        Pergunta pontual: responda direto em poucas linhas. Duvida sobre o sistema: explique o caminho na tela.
        """;

    // Groq (conta atual) aceita 8.000 tokens/min contando entrada + max_tokens. Na producao
    // (119, 29/11) o Groq contou ~2,8 caracteres por token em portugues: 16 mil caracteres de
    // entrada (~5.700 tokens) + 2.000 de saida ficam abaixo do limite.
    private static final int ORCAMENTO_ENTRADA_CHARS = 16000;
    private static final int LIMITE_MENSAGEM_ANTIGA = 1200;

    /**
     * 29/11 (119): a entrada sozinha chegava a ~7.800 tokens porque o frontend manda as diretrizes
     * + as 10 ultimas mensagens (respostas longas da IA). Mantem as mensagens de sistema, encurta
     * as antigas e descarta as mais velhas ate caber no orcamento.
     */
    /**
     * Ate 2 documentos gerais (protocolos, bulario, manuais) para a pergunta, em ~1.500 caracteres.
     * Espera o embedding no maximo 4 s; documento vinculado a paciente nunca entra.
     */
    private String documentosGerais(java.util.concurrent.CompletableFuture<float[]> embedFuturo, String pergunta) {
        try {
            float[] embed = null;
            try {
                embed = embedFuturo != null ? embedFuturo.get(4, java.util.concurrent.TimeUnit.SECONDS) : null;
            } catch (Exception e) {
                // embedding lento ou fora: segue pela palavra-chave
            }
            List<Object[]> docs = embed != null
                ? documentoRepository.buscarPorSemelhanca(embeddingService.embeddingParaString(embed), 6)
                : documentoRepository.buscarPorPalavraChave(pergunta, 6);
            StringBuilder sb = new StringBuilder();
            int usados = 0;
            for (Object[] r : docs) {
                if (r.length > 5 && r[5] instanceof Number n && n.intValue() > 0) continue;
                String conteudo = r[2] != null ? r[2].toString() : "";
                if (conteudo.isBlank()) continue;
                if (usados == 0) sb.append("DOCUMENTOS INTERNOS (protocolos/bulario):\n");
                sb.append("- ").append(r[1] != null ? r[1] : "").append(": ")
                    .append(conteudo.length() > 700 ? conteudo.substring(0, 700) + "..." : conteudo).append("\n");
                if (++usados >= 2) break;
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static final int LIMITE_EXPLICACAO_BULARIO = 200;

    /**
     * Ficha clinica do ultimo BAM com TODAS as secoes (Marcelo, 29/11: profissionais, enfermagem,
     * receituario, datas de atendimento e bulario nao podem ficar de fora). Para caber no limite
     * do Groq, so encurta cada explicacao do bulario ("Entenda este medicamento"); o corte por
     * secao fica com o limitarContexto (laboratorio, prescricao e sinais vitais com o dobro).
     */
    static String fichaClinica(String contexto) {
        if (contexto == null || contexto.isBlank()) return "";
        StringBuilder ficha = new StringBuilder();
        for (String linha : contexto.split("\n", -1)) {
            String t = linha.trim();
            if (t.startsWith("Entenda este medicamento") && t.length() > LIMITE_EXPLICACAO_BULARIO) {
                int recuo = linha.indexOf(t);
                ficha.append(linha, 0, Math.max(recuo, 0)).append(t, 0, LIMITE_EXPLICACAO_BULARIO).append("...\n");
            } else {
                ficha.append(linha).append('\n');
            }
        }
        return ficha.toString();
    }

    static List<Map<String, String>> enxugarHistorico(List<Map<String, String>> historico, int jaUsado) {
        List<Map<String, String>> sistema = new ArrayList<>();
        List<Map<String, String>> conversa = new ArrayList<>();
        for (Map<String, String> m : historico) {
            if (m == null || m.get("content") == null) continue;
            if ("system".equals(m.get("role"))) {
                sistema.add(m);
            } else {
                String c = m.get("content");
                conversa.add(Map.of("role", String.valueOf(m.get("role")),
                    "content", c.length() > LIMITE_MENSAGEM_ANTIGA ? c.substring(0, LIMITE_MENSAGEM_ANTIGA) + " [...]" : c));
            }
        }
        int usado = jaUsado;
        for (Map<String, String> m : sistema) usado += m.get("content").length();
        List<Map<String, String>> mantidas = new ArrayList<>();
        for (int i = conversa.size() - 1; i >= 0 && mantidas.size() < 6; i--) {
            int tamanho = conversa.get(i).get("content").length();
            if (usado + tamanho > ORCAMENTO_ENTRADA_CHARS) break;
            usado += tamanho;
            mantidas.add(0, conversa.get(i));
        }
        List<Map<String, String>> resultado = new ArrayList<>(sistema);
        resultado.addAll(mantidas);
        return resultado;
    }

    public static String obterSystemPrompt() {
        return SYSTEM_PROMPT;
    }

    public String perguntarComContexto(String pergunta, String setor, int topK) throws Exception {
        return perguntarComContextoComMeta(pergunta, setor, topK, null, null, 0.7, false, null).resposta;
    }

    public String perguntarComContexto(String pergunta, String setor, int topK, Integer idpaciente) throws Exception {
        return perguntarComContextoComMeta(pergunta, setor, topK, idpaciente, null, 0.7, false, null).resposta;
    }

    public String perguntarComContexto(String pergunta, String setor, int topK,
                                        Integer idpaciente, List<Map<String, String>> historico,
                                        double temperatura) throws Exception {
        return perguntarComContextoComMeta(pergunta, setor, topK, idpaciente, historico, temperatura, false, null).resposta;
    }

    public RagAnswer perguntarComContextoStream(String pergunta, String setor, int topK,
                                         Integer idpaciente, List<Map<String, String>> historico,
                                         double temperatura, Consumer<String> statusCallback, Integer bam) throws Exception {

        // Auto-detectar paciente se não foi informado
        String pacienteDetectado = null;
        if (idpaciente == null || idpaciente == 0) {
            idpaciente = detectarPacienteNaPergunta(pergunta);
            if (idpaciente != null && idpaciente > 0) {
                pacienteDetectado = getNomePacienteAutoDetectado(pergunta);
            }
        }

        // 29/11 (pedido de Marcelo): com paciente, coleta so a ficha clinica do ultimo BAM e manda
        // para a IA. Antes calculava o embedding (ate ~15 s) e buscava documentos que eram
        // descartados logo abaixo quando havia paciente.
        boolean comPaciente = idpaciente != null && idpaciente > 0;

        // "fase:detalhe" - o detalhe diz na tela o que esta sendo feito de fato (16/12),
        // para a espera nao parecer travamento. O RagResource separa os dois campos.
        statusCallback.accept(comPaciente
            ? "local:Lendo a ficha clínica do último BAM"
            : "local:Buscando nos documentos do hospital");
        // RAG documental (protocolos, bulario) em paralelo: so HTTP + cache, sem banco.
        java.util.concurrent.CompletableFuture<float[]> embedFuturo = comPaciente
            ? java.util.concurrent.CompletableFuture.supplyAsync(() -> embeddingService.gerarEmbedding(pergunta))
            : null;
        String dadosPaciente = comPaciente ? ragPacienteService.buscarDadosPaciente(idpaciente, bam) : "";
        List<Object[]> resultados = List.of();
        if (!dadosPaciente.isBlank()) {
            // todas as secoes: 1.000 caracteres cada (laboratorio, prescricao e sinais vitais 2.000), ate 10 mil no total
            dadosPaciente = br.com.iv.rag2.service.Rag2ProntuarioService.limitarContexto(fichaClinica(dadosPaciente), 1000, 10000);
            statusCallback.accept("local:Consultando protocolos e bulário");
            String docs = documentosGerais(embedFuturo, pergunta);
            if (!docs.isBlank()) {
                dadosPaciente = dadosPaciente + "\n" + docs;
            }
        } else {
            float[] queryEmbedding = embeddingService.gerarEmbedding(pergunta);
            if (queryEmbedding != null) {
                String embeddingStr = embeddingService.embeddingParaString(queryEmbedding);
                if (idpaciente != null && idpaciente > 0) {
                    resultados = documentoRepository.buscarPorSemelhancaEPaciente(embeddingStr, idpaciente, topK);
                } else if (setor != null && !setor.isBlank()) {
                    resultados = documentoRepository.buscarPorSemelhancaESetor(embeddingStr, setor, topK);
                } else {
                    resultados = documentoRepository.buscarPorSemelhanca(embeddingStr, topK);
                }
            } else if (idpaciente != null && idpaciente > 0) {
                resultados = documentoRepository.buscarPorPalavraChaveEPaciente(pergunta, idpaciente, topK);
            } else {
                resultados = documentoRepository.buscarPorPalavraChave(pergunta, topK);
            }
        }

        StringBuilder contextoBuilder = new StringBuilder();

        if (!dadosPaciente.isBlank()) {
            contextoBuilder.append("--- REGRA DE PRECEDENCIA CLINICA ---\n");
            contextoBuilder.append("Paciente identificado: use os dados estruturados abaixo como fonte primaria do ultimo BAM/BAM selecionado. ");
            contextoBuilder.append("Nao altere classificacao de risco, sinais vitais, anamnese, evolucao, exames, leito ou condutas registradas com base em memoria, internet ou suposicao.\n\n");
            contextoBuilder.append(dadosPaciente);
        }

        if (resultados != null && !resultados.isEmpty()) {
            if (!dadosPaciente.isBlank()) contextoBuilder.append("\n\n");
            contextoBuilder.append("--- DOCUMENTOS INTERNOS DO HOSPITAL ---\n");
            for (int i = 0; i < resultados.size(); i++) {
                Object[] r = resultados.get(i);
                String titulo = r[1] != null ? r[1].toString() : "";
                String conteudo = r[2] != null ? r[2].toString() : "";
                String tipo = r[3] != null ? r[3].toString() : "";
                String setorDoc = r[4] != null ? r[4].toString() : "";
                String similaridade = r[9] != null ? r[9].toString() : "";
                contextoBuilder.append("\n[Documento ").append(i + 1).append("] ");
                contextoBuilder.append("Tipo: ").append(tipo).append(" | Setor: ").append(setorDoc);
                contextoBuilder.append(" | Relevancia: ").append(similaridade).append("\n");
                contextoBuilder.append("Titulo: ").append(titulo).append("\n");
                contextoBuilder.append("Conteudo: ").append(conteudo).append("\n");
            }
        }

        String contexto = contextoBuilder.toString();

        boolean precisaBuscaWeb = detectaNecessidadeWeb(pergunta, contexto, idpaciente != null && idpaciente > 0);

        StringBuilder userContent = new StringBuilder();
        if (!contexto.isBlank()) {
            userContent.append("## CONTEXTO DISPONIVEL\n\n");
            userContent.append(contexto).append("\n\n");
        }
        userContent.append("## PERGUNTA DO PROFISSIONAL\n\n");
        userContent.append(pergunta);

        if (precisaBuscaWeb) {
            statusCallback.accept("web:Pesquisando fontes clínicas na internet");
            try {
                String resultadoWeb = webSearchService.buscar(pergunta);
                if (!resultadoWeb.isBlank()) {
                    userContent.append("\n\n## INFORMACOES DA INTERNET (busca automatica)\n\n");
                    userContent.append(resultadoWeb);
                }
            } catch (Exception e) {
            }
        }

        statusCallback.accept("gerando:A IA está analisando "
            + (comPaciente ? "o prontuário" : "a pergunta")
            + " (" + Math.max(1, userContent.length() / 1000) + " mil caracteres)");

        List<Map<String, String>> mensagens = new ArrayList<>();
        mensagens.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        if (historico != null && !historico.isEmpty()) {
            mensagens.addAll(enxugarHistorico(historico, SYSTEM_PROMPT.length() + userContent.length()));
        }
        mensagens.add(Map.of("role", "user", "content", userContent.toString()));

        br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("RAG_PERGUNTA_STREAM", idpaciente, bam, pergunta);
        // Raciocinio "medium" (pedido de Marcelo); o AcessoIa reduz max_tokens se o Groq devolver 413.
        final double temperaturaIa = Math.min(temperatura, 0.4);
        String resposta = filaIa.executar(mensagens, 2000,
            seg -> statusCallback.accept("gerando:Aguardando a vez na IA (~" + seg + " s)"),
            () -> acessoIa.enviarMensagensComMetadados(mensagens, null, temperaturaIa, 2000, "medium").conteudo());

        if (precisaBuscaWeb && !contexto.isBlank()) {
            String notaWeb = "\n\n---\n*Nota: Foram consultadas fontes atualizadas na internet para complementar esta resposta.*";
            if (!resposta.contains("internet") && !resposta.contains("online")) {
                resposta = resposta + notaWeb;
            }
        }
        // Nota "nao foram encontrados documentos indexados" retirada em 29/11: com paciente
        // identificado a busca documental e descartada de proposito, entao a nota aparecia sempre.

        LogDto logDto = new LogDto();
        logDto.setData(LocalDate.now());
        logDto.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        logDto.setEvento("RAG: " + truncate(pergunta, 300) +
            " | paciente=" + (idpaciente != null ? idpaciente : "0") +
            " | setor=" + (setor != null && !setor.isBlank() ? setor : "geral") +
            " | docs=" + (resultados != null ? resultados.size() : 0) +
            " | web=" + precisaBuscaWeb +
            " | topK=" + topK +
            " | ok");
        logService.salvarLogAsync(logDto);

        return new RagAnswer(resposta, precisaBuscaWeb, pacienteDetectado);
    }

    public RagAnswer perguntarComContextoComMeta(String pergunta, String setor, int topK,
                                         Integer idpaciente, List<Map<String, String>> historico,
                                         double temperatura, boolean usarWebForcado, Integer bam) throws Exception {

        // Auto-detectar paciente se não foi informado
        String pacienteDetectado = null;
        if (idpaciente == null || idpaciente == 0) {
            idpaciente = detectarPacienteNaPergunta(pergunta);
            if (idpaciente != null && idpaciente > 0) {
                pacienteDetectado = getNomePacienteAutoDetectado(pergunta);
            }
        }

        // Buscar aprendizado anterior (apenas para perguntas sem historico)
        if ((idpaciente == null || idpaciente == 0) && (historico == null || historico.isEmpty())) {
            RagAnswer aprendida = buscarAprendizado(pergunta);
            if (aprendida != null) {
                aprendida.pacienteDetectado = pacienteDetectado;
                LogDto logDto = new LogDto();
                logDto.setData(LocalDate.now());
                logDto.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
                logDto.setEvento("RAG (aprendizado): " + truncate(pergunta, 300) +
                    " | paciente=" + (idpaciente != null ? idpaciente : "0") +
                    " | web=reutilizado");
                logService.salvarLogAsync(logDto);
                return aprendida;
            }
        }

        float[] queryEmbedding = embeddingService.gerarEmbedding(pergunta);

        List<Object[]> resultados;
        if (queryEmbedding != null) {
            String embeddingStr = embeddingService.embeddingParaString(queryEmbedding);
            if (idpaciente != null && idpaciente > 0) {
                resultados = documentoRepository.buscarPorSemelhancaEPaciente(embeddingStr, idpaciente, topK);
            } else if (setor != null && !setor.isBlank()) {
                resultados = documentoRepository.buscarPorSemelhancaESetor(embeddingStr, setor, topK);
            } else {
                resultados = documentoRepository.buscarPorSemelhanca(embeddingStr, topK);
            }
        } else {
            if (idpaciente != null && idpaciente > 0) {
                resultados = documentoRepository.buscarPorPalavraChaveEPaciente(pergunta, idpaciente, topK);
            } else {
                resultados = documentoRepository.buscarPorPalavraChave(pergunta, topK);
            }
        }

        String dadosPaciente = (idpaciente != null && idpaciente > 0) ? ragPacienteService.buscarDadosPaciente(idpaciente, bam) : "";
        if (idpaciente != null && idpaciente > 0 && !dadosPaciente.isBlank()) {
            resultados = List.of();
            // 29/11: sem corte, prontuario + dois prompts estouravam os 8.000 tokens/min do Groq (413)
            // e a resposta caia para HF/OpenRouter, bem mais lentos. Mesmo corte do RAG Prontuario.
            dadosPaciente = br.com.iv.rag2.service.Rag2ProntuarioService.limitarContexto(dadosPaciente, 1400, 6500);
        }

        StringBuilder contextoBuilder = new StringBuilder();

        if (!dadosPaciente.isBlank()) {
            contextoBuilder.append("--- REGRA DE PRECEDENCIA CLINICA ---\n");
            contextoBuilder.append("Paciente identificado: use os dados estruturados abaixo como fonte primaria do ultimo BAM/BAM selecionado. ");
            contextoBuilder.append("Nao altere classificacao de risco, sinais vitais, anamnese, evolucao, exames, leito ou condutas registradas com base em memoria, internet ou suposicao.\n\n");
            contextoBuilder.append(dadosPaciente);
        }

        if (resultados != null && !resultados.isEmpty()) {
            if (!dadosPaciente.isBlank()) contextoBuilder.append("\n\n");
            contextoBuilder.append("--- DOCUMENTOS INTERNOS DO HOSPITAL ---\n");
            for (int i = 0; i < resultados.size(); i++) {
                Object[] r = resultados.get(i);
                String titulo = r[1] != null ? r[1].toString() : "";
                String conteudo = r[2] != null ? r[2].toString() : "";
                String tipo = r[3] != null ? r[3].toString() : "";
                String setorDoc = r[4] != null ? r[4].toString() : "";
                String similaridade = r[9] != null ? r[9].toString() : "";
                contextoBuilder.append("\n[Documento ").append(i + 1).append("] ");
                contextoBuilder.append("Tipo: ").append(tipo).append(" | Setor: ").append(setorDoc);
                contextoBuilder.append(" | Relevancia: ").append(similaridade).append("\n");
                contextoBuilder.append("Titulo: ").append(titulo).append("\n");
                contextoBuilder.append("Conteudo: ").append(conteudo).append("\n");
            }
        }

        String contexto = contextoBuilder.toString();

        boolean precisaBuscaWeb = usarWebForcado || detectaNecessidadeWeb(pergunta, contexto, idpaciente != null && idpaciente > 0);

        StringBuilder userContent = new StringBuilder();
        if (!contexto.isBlank()) {
            userContent.append("## CONTEXTO DISPONIVEL\n\n");
            userContent.append(contexto).append("\n\n");
        }
        userContent.append("## PERGUNTA DO PROFISSIONAL\n\n");
        userContent.append(pergunta);

        if (precisaBuscaWeb) {
            try {
                String resultadoWeb = webSearchService.buscar(pergunta);
                if (!resultadoWeb.isBlank()) {
                    userContent.append("\n\n## INFORMACOES DA INTERNET (busca automatica)\n\n");
                    userContent.append(resultadoWeb);
                }
            } catch (Exception e) {
            }
        }

        List<Map<String, String>> mensagens = new ArrayList<>();
        mensagens.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        if (historico != null && !historico.isEmpty()) {
            mensagens.addAll(historico);
        }
        mensagens.add(Map.of("role", "user", "content", userContent.toString()));

        br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("RAG_PERGUNTA", idpaciente, bam, pergunta);
        String resposta = filaIa.executar(mensagens, 4000, null, () -> acessoIa.enviarMensagens(mensagens));

        if (precisaBuscaWeb && !contexto.isBlank()) {
            String notaWeb = "\n\n---\n*Nota: Foram consultadas fontes atualizadas na internet para complementar esta resposta.*";
            if (!resposta.contains("internet") && !resposta.contains("online")) {
                resposta = resposta + notaWeb;
            }
        } else if (!dadosPaciente.isBlank() && (resultados == null || resultados.isEmpty())) {
            resposta = resposta + "\n\n---\n*Nota: Nao foram encontrados documentos indexados para este paciente. A resposta foi baseada exclusivamente nos dados clinicos disponiveis e no conhecimento medico.*";
        }

        // Salvar no aprendizado (apenas perguntas sem historico)
        int idAprendizado = 0;
        if ((idpaciente == null || idpaciente == 0) && (historico == null || historico.isEmpty())) {
            String contextoResumido = (dadosPaciente.length() > 200 ? dadosPaciente.substring(0, 200) + "..." : dadosPaciente);
            idAprendizado = salvarAprendizado(pergunta, resposta, contextoResumido, precisaBuscaWeb, idpaciente);
        }

        LogDto logDto = new LogDto();
        logDto.setData(LocalDate.now());
        logDto.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        logDto.setEvento("RAG: " + truncate(pergunta, 300) +
            " | paciente=" + (idpaciente != null ? idpaciente : "0") +
            " | setor=" + (setor != null && !setor.isBlank() ? setor : "geral") +
            " | docs=" + (resultados != null ? resultados.size() : 0) +
            " | web=" + precisaBuscaWeb +
            " | topK=" + topK +
            " | ok");
        logService.salvarLogAsync(logDto);

        RagAnswer ans = new RagAnswer(resposta, precisaBuscaWeb, pacienteDetectado);
        ans.idaprendizado = idAprendizado;
        return ans;
    }

    private boolean detectaNecessidadeWeb(String pergunta, String contexto, boolean pacienteIdentificado) {
        if (pergunta == null || pergunta.isBlank()) return false;
        String q = pergunta.toLowerCase();

        if (pacienteIdentificado && contexto != null && !contexto.isBlank()) {
            String[] gatilhosExternos = {
                "protocolo", "guideline", "diretriz", "consenso", "literatura",
                "estudo", "meta-analise", "atualizacao", "novo tratamento",
                "tratamento", "conduta", "dose", "posologia", "interacao medicamentosa",
                "diagnostico diferencial", "casos parecidos"
            };
            for (String gatilho : gatilhosExternos) {
                if (q.contains(gatilho)) return true;
            }
            return false;
        }

        // Para paciente identificado, internet e apoio: use apenas quando a pergunta pedir protocolo, conduta, tratamento ou atualizacao externa
        String[] gatilhosMedicos = {
            "diagnostico", "diagnosticar", "diagnostico diferencial",
            "tratamento", "terapeutica", "conduta",
            "medicamento", "farmaco", "dose", "posologia",
            "doenca", "sindrome", "patologia", "condicao",
            "sintoma", "quadro clinico", "apresenta",
            "exame", "laboratorial", "resultado",
            "cirurgia", "procedimento", "intervencao",
            "prognostico", "evolucao", "complicacao",
            "protocolo", "guideline", "diretriz", "consenso",
            "atualizacao", "novo tratamento", "ultimos estudos",
            "efeito adverso", "interacao medicamentosa",
            "suspeita de", "hipotese de",
            "qual a diferenca", "qual o melhor",
            "o que a literatura", "medicina baseada em evidencias",
            "recem publicado", "estudo clinico", "meta-analise"
        };

        for (String gatilho : gatilhosMedicos) {
            if (q.contains(gatilho)) return true;
        }

        // Se contexto local estiver vazio ou for muito generico, buscar na web
        if (contexto == null || contexto.isBlank()) {
            return q.length() > 10; // qualquer pergunta substancial merece busca
        }

        // Se a pergunta tem palavras de questionamento, buscar na web
        return q.contains("qual") || q.contains("como") || q.contains("o que") ||
               q.contains("quando") || q.contains("por que") || q.contains("para que");
    }

    public String perguntarComContextoChat(List<Map<String, String>> mensagens, String setor, int topK) throws Exception {
        return perguntarComContextoChat(mensagens, setor, topK, null);
    }

    public String perguntarComContextoChat(List<Map<String, String>> mensagens, String setor, int topK,
                                            Integer idpaciente) throws Exception {
        String ultimaPergunta = mensagens.stream()
                .filter(m -> "user".equals(m.get("role")))
                .reduce((first, second) -> second)
                .map(m -> m.get("content"))
                .orElse("");

        // Auto-detectar paciente se nao foi informado
        if (idpaciente == null || idpaciente == 0) {
            idpaciente = detectarPacienteNaPergunta(ultimaPergunta);
        }

        float[] queryEmbedding = embeddingService.gerarEmbedding(ultimaPergunta);

        List<Object[]> resultados;
        if (queryEmbedding != null) {
            String embeddingStr = embeddingService.embeddingParaString(queryEmbedding);
            if (idpaciente != null && idpaciente > 0) {
                resultados = documentoRepository.buscarPorSemelhancaEPaciente(embeddingStr, idpaciente, topK);
            } else if (setor != null && !setor.isBlank()) {
                resultados = documentoRepository.buscarPorSemelhancaESetor(embeddingStr, setor, topK);
            } else {
                resultados = documentoRepository.buscarPorSemelhanca(embeddingStr, topK);
            }
        } else {
            if (idpaciente != null && idpaciente > 0) {
                resultados = documentoRepository.buscarPorPalavraChaveEPaciente(ultimaPergunta, idpaciente, topK);
            } else {
                resultados = documentoRepository.buscarPorPalavraChave(ultimaPergunta, topK);
            }
        }

        String dadosPaciente = (idpaciente != null && idpaciente > 0) ? ragPacienteService.buscarDadosPaciente(idpaciente, null) : "";
        if (idpaciente != null && idpaciente > 0 && !dadosPaciente.isBlank()) {
            resultados = List.of();
            // 29/11: sem corte, prontuario + dois prompts estouravam os 8.000 tokens/min do Groq (413)
            // e a resposta caia para HF/OpenRouter, bem mais lentos. Mesmo corte do RAG Prontuario.
            dadosPaciente = br.com.iv.rag2.service.Rag2ProntuarioService.limitarContexto(dadosPaciente, 1400, 6500);
        }

        StringBuilder contextoBuilder = new StringBuilder();
        if (!dadosPaciente.isBlank()) {
            contextoBuilder.append("--- REGRA DE PRECEDENCIA CLINICA ---\n");
            contextoBuilder.append("Paciente identificado: use os dados estruturados abaixo como fonte primaria do ultimo BAM/BAM selecionado. ");
            contextoBuilder.append("Nao altere classificacao de risco, sinais vitais, anamnese, evolucao, exames, leito ou condutas registradas com base em memoria, internet ou suposicao.\n\n");
            contextoBuilder.append(dadosPaciente);
        }
        if (resultados != null && !resultados.isEmpty()) {
            if (!dadosPaciente.isBlank()) contextoBuilder.append("\n\n");
            contextoBuilder.append("--- DOCUMENTOS INTERNOS DO HOSPITAL ---\n");
            for (int i = 0; i < resultados.size(); i++) {
                Object[] r = resultados.get(i);
                String titulo = r[1] != null ? r[1].toString() : "";
                String conteudo = r[2] != null ? r[2].toString() : "";
                String tipo = r[3] != null ? r[3].toString() : "";
                String setorDoc = r[4] != null ? r[4].toString() : "";
                String similaridade = r[9] != null ? r[9].toString() : "";
                contextoBuilder.append("\n[Documento ").append(i + 1).append("] ");
                contextoBuilder.append("Tipo: ").append(tipo).append(" | Setor: ").append(setorDoc);
                contextoBuilder.append(" | Relevancia: ").append(similaridade).append("\n");
                contextoBuilder.append("Titulo: ").append(titulo).append("\n");
                contextoBuilder.append("Conteudo: ").append(conteudo).append("\n");
            }
        }

        String contexto = contextoBuilder.toString();

        StringBuilder systemContent = new StringBuilder(SYSTEM_PROMPT);

        if (!contexto.isBlank()) {
            systemContent.append("\n\n## CONTEXTO DISPONIVEL NESTA CONVERSA\n\n").append(contexto);
        }

        boolean precisaBuscaWeb = detectaNecessidadeWeb(ultimaPergunta, contexto, idpaciente != null && idpaciente > 0);
        if (precisaBuscaWeb) {
            try {
                String resultadoWeb = webSearchService.buscar(ultimaPergunta);
                if (!resultadoWeb.isBlank()) {
                    systemContent.append("\n\n## INFORMACOES DA INTERNET (busca automatica)\n\n").append(resultadoWeb);
                }
            } catch (Exception e) {
            }
        }

        List<Map<String, String>> mensagensCompletas = new ArrayList<>();
        mensagensCompletas.add(Map.of("role", "system", "content", systemContent.toString()));
        mensagensCompletas.addAll(mensagens);

        br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("RAG_CHAT", idpaciente, null, ultimaPergunta);
        String resposta = filaIa.executar(mensagensCompletas, 4000, null, () -> acessoIa.enviarMensagens(mensagensCompletas));

        LogDto logChatDto = new LogDto();
        logChatDto.setData(LocalDate.now());
        logChatDto.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        logChatDto.setEvento("RAG CHAT: " + truncate(ultimaPergunta, 300) +
            " | paciente=" + (idpaciente != null ? idpaciente : "0") +
            " | setor=" + (setor != null && !setor.isBlank() ? setor : "geral") +
            " | docs=" + (resultados != null ? resultados.size() : 0) +
            " | web=" + precisaBuscaWeb +
            " | topK=" + topK +
            " | ok");
        logService.salvarLogAsync(logChatDto);

        return resposta;
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    @Transactional
    public int indexarDocumento(String titulo, String conteudo, String tipo, String setor,
                                  Integer idpaciente, Integer idprontuario, String metadados) throws Exception {
        TextChunkerService chunker = new TextChunkerService();
        List<String> chunks = chunker.chunkTituloConteudo(titulo, conteudo);

        int primeiroId = 0;
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            String chunkTitulo = chunks.size() > 1 ? titulo + " (parte " + (i + 1) + "/" + chunks.size() + ")" : titulo;

            DocumentoEmbedding doc = new DocumentoEmbedding();
            doc.setTitulo(chunkTitulo);
            doc.setConteudo(chunk);
            doc.setTipo(tipo);
            doc.setSetor(setor);
            doc.setIdpaciente(idpaciente != null ? idpaciente : 0);
            doc.setIdprontuario(idprontuario != null ? idprontuario : 0);
            doc.setMetadados(metadados != null ? metadados : "{}");
            documentoRepository.persist(doc);
            documentoRepository.flush();

            float[] embedding = embeddingService.gerarEmbedding(chunkTitulo + "\n" + chunk);
            String embeddingStr = embeddingService.embeddingParaString(embedding);
            documentoRepository.atualizarEmbedding(doc.getIdragdocumento(), embeddingStr);

            if (i == 0) primeiroId = doc.getIdragdocumento();
        }

        return primeiroId;
    }
}

