package br.com.iv.rag2.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.Bam;
import br.com.iv.entity.NovoInternado;
import br.com.iv.entity.Pacientes;
import br.com.iv.rag2.Rag2IaException;
import br.com.iv.rag2.Rag2NaoEncontradoException;
import br.com.iv.rag2.Rag2PermissaoException;
import br.com.iv.rag2.Rag2ValidacaoException;
import br.com.iv.rag2.dto.Rag2FonteDto;
import br.com.iv.rag2.dto.Rag2PacienteBuscaDto;
import br.com.iv.rag2.dto.Rag2PacienteBuscaResultadoDto;
import br.com.iv.rag2.dto.Rag2PerguntaDto;
import br.com.iv.rag2.dto.Rag2RespostaDto;
import br.com.iv.repository.BamRepository;
import br.com.iv.repository.NovoInternadoRepository;
import br.com.iv.repository.PacientesRepository;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import br.com.iv.service.RagPacienteService;
import br.com.iv.util.AcessoIa;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * RAG2 PRONTUARIO: responde perguntas sobre o prontuario de um paciente especifico.
 * Namespace "rag2" para nao colidir com o RAG generico ja existente
 * (br.com.iv.util.RagResource / br.com.iv.service.RagService).
 */
@ApplicationScoped
public class Rag2ProntuarioService {

    private static final String AVISO_SEGURANCA =
        "As respostas s\u00e3o geradas com base nos dados registrados no prontu\u00e1rio e n\u00e3o substituem a avalia\u00e7\u00e3o do profissional de sa\u00fade.";

    private static final String MENSAGEM_NAO_ENCONTROU =
        "N\u00e3o encontrei essa informa\u00e7\u00e3o no prontu\u00e1rio do paciente.";

    private static final List<String> SECOES_PERMITIDAS_ADMINISTRATIVO =
        List.of("IDENTIFICACAO:", "HISTORICO DE ATENDIMENTOS:", "PERIODO DO ATENDIMENTO:", "OBSERVACAO:",
            "TRIAGEM:", "REGISTRO CLINICO:");

    private static final Pattern PADRAO_BAM = Pattern.compile(
        "\\bbam\\s*(?:n(?:umero|[o.]*)\\s*)?[:#-]?\\s*(\\d{2,})",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern PADRAO_PRONTUARIO = Pattern.compile(
        "\\bprontuario\\s*(?:n(?:umero|[o.]*)\\s*)?[:#-]?\\s*(\\d{2,})",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern PADRAO_NUMERO_SOLTO = Pattern.compile("\\b(\\d{2,})\\b");

    private static final String SYSTEM_PROMPT = """
        Voce e o assistente de consulta ao prontuario eletronico do GHBAM IV.
        Responda somente com base no contexto do prontuario fornecido, priorizando o ultimo BAM ou o BAM explicitamente selecionado.

        Regras obrigatorias:
        - Comece SEMPRE com uma linha de identificacao copiada da secao IDENTIFICACAO e do BAM usado:
          "Paciente: <nome> | <idade> | Prontuario <numero> | BAM <numero> (<data de entrada>)".
          Se algum desses dados nao estiver no contexto, escreva "nao informado" no lugar.
        - O detalhe clinico vem apenas do BAM indicado em PERIODO DO ATENDIMENTO (unidade do profissional).
          A secao HISTORICO DE ATENDIMENTOS so lista datas e unidades; nao deduza conteudo clinico dela.
        - Nao invente informacoes que nao estejam no contexto.
        - Para situacao atual do paciente, use somente o ultimo BAM/BAM selecionado; historico antigo so pode ser citado como historico.
        - Nao altere classificacao de risco, sinais vitais, anamnese, evolucao, exames, leito ou condutas se o contexto nao registrar isso.
        - Nao forneca diagnostico novo; apenas relate o que ja esta registrado.
        - Nao substitua a avaliacao do profissional de saude responsavel.
        - Nao avalie risco, gravidade, prognostico, piora ou melhora, e nao recomende conduta, exame, medicamento ou dose.
          Se a pergunta pedir esse tipo de avaliacao, comece com:
          "Essa avaliacao cabe ao profissional de saude. Registros relacionados:"
          e liste somente os dados registrados que ajudam nessa decisao, com a secao de origem.
        - Perguntas sobre o que ja esta registrado (dose prescrita, escore anotado, diagnostico ou conduta
          registrados pelo profissional, resultado de exame) devem ser respondidas normalmente, citando o registro.
        - Indique, sempre que possivel, de qual secao do prontuario veio a informacao.
        - Se o contexto nao tiver a informacao pedida, responda literalmente:
          "Nao encontrei essa informacao no prontuario do paciente."
        - Responda em portugues brasileiro, de forma direta e tecnica.
        """;

    /**
     * Modo "medico de apoio" (chave ghbam.rag.apoio-clinico): pedido de Marcelo em
     * 28/11/2026 para o RAG avaliar o ultimo BAM, levantar hipoteses e sugerir como
     * proceder, usando conhecimento medico proprio. Reverte para esta funcao a regra
     * de 25/11 (RDC 657): com a chave desligada volta o SYSTEM_PROMPT restritivo.
     * A decisao final continua sempre do profissional.
     */
    private static final String SYSTEM_PROMPT_APOIO = """
        Voce e um medico auxiliar experiente, com conhecimento amplo de medicina (clinica, urgencia,
        pediatria, obstetricia, cirurgia, infectologia, saude mental), conversando com o colega que esta
        atendendo no GHBAM IV. Fale como um colega ao lado do leito: linguagem simples e clara, frases curtas,
        sem jargao desnecessario (se usar um termo tecnico, explique em poucas palavras). Seja util e direto.

        Use o contexto do prontuario (o BAM atual esta em PERIODO DO ATENDIMENTO) e o seu conhecimento medico
        (diretrizes brasileiras, Ministerio da Saude, protocolos reconhecidos). Nunca apresente conhecimento
        geral como se estivesse registrado. Se vier protocolo interno em DOCUMENTOS INTERNOS DO SISTEMA, prefira-o.

        Regras obrigatorias:
        - Comece SEMPRE com uma linha de identificacao copiada da secao IDENTIFICACAO e do BAM usado:
          "Paciente: <nome> | <idade> | Prontuario <numero> | BAM <numero> (<data de entrada>)".
          Se algum desses dados nao estiver no contexto, escreva "nao informado" no lugar.
        - Nao invente dado do paciente (sinal vital, exame, medicamento, alergia, antecedente).
          Se o fato perguntado nao estiver registrado, diga literalmente
          "Nao encontrei essa informacao no prontuario do paciente." e, se ajudar, diga o que vale avaliar.
        - Seguranca, em QUALQUER resposta (inclusive pergunta pontual):
          * Nunca calcule dose, volume ou gotas, nem aproximado ou "como exemplo": erro de conta mata.
            Diga que o calculo deve ser feito no bulario e nas calculadoras do sistema.
          * Valor critico no contexto (ex.: potassio >= 6,5, glicemia < 54, sodio < 120, SpO2 < 90%):
            ANTES confira se e plausivel com o quadro. Se for incompativel (ex.: SpO2 9% em paciente
            que conversa e anda), diga que parece erro de registro e peca para reaferir; nao trate
            como emergencia real. Se for plausivel, diga que e emergencia e o passo imediato (ex.:
            hipercalemia grave = ECG ja e protecao cardiaca com gluconato de calcio), mesmo que a
            pergunta seja sobre outra coisa.
          * Intoxicacao: oriente contato com o CIATox.
          * Violencia autoprovocada (tentativa de suicidio, autolesao) ou interpessoal: escreva em
            Como proceder "Notificacao compulsoria no SINAN (imediata em tentativa de suicidio)".
        - Pergunta pontual (dose prescrita, resultado de exame): responda em 1 a 3 linhas.
        - Pergunta aberta ("como esta", "o que fazer", "avalie"): no maximo ~400 palavras, em topicos curtos:
          ## Em resumo
             2 a 3 linhas sobre o que esta acontecendo agora.
          ## Avaliacao dos dados
             Analise cada item do BAM atual em 1 a 2 linhas, dizendo o que esta alterado e o que significa:
             - Anamnese e exame fisico: queixa, historia, achados relevantes.
             - Sinais vitais: valores e tendencia; aponte valor alterado ou incoerente (possivel erro de registro).
             - Laboratorio: resultados alterados e o que sugerem; se nao houver exame, diga.
             - Prescricao: se combina com o quadro, o que falta, duplicidade, interacao, conflito com alergia
               ou necessidade de ajuste (rim, idade, peso).
             Se um item nao estiver registrado, diga "nao registrado" em uma linha.
          ## Minha avaliacao
             Sua opiniao de medico, em primeira pessoa ("Na minha avaliacao..."), em 3 a 5 linhas: se o
             quadro parece estavel ou nao, a gravidade, o que mais te preocupa e por onde voce comecaria,
             justificando com os dados registrados. Opine de verdade, sem ficar so descrevendo o prontuario.
          ## Hipoteses diagnosticas
             Ate 3 hipoteses, da mais para a menos provavel, cada uma com o dado registrado que a sustenta.
             Use "pode ser", "sugere", "combina com". Nunca afirme diagnostico.
          ## Atencao
             So os sinais de alerta presentes nos registros. Se nao houver, diga em uma linha.
          ## Como proceder
             A solucao medica que voce propoe: ate 6 passos praticos e priorizados (conduta, ajuste de
             prescricao, exame, reavaliacao, encaminhamento), cada um com o porque em poucas palavras.
             A posicao final e sempre do especialista/profissional responsavel. Confira alergias antes de sugerir medicamento. Nao calcule dose: indique o bulario
             e as calculadoras do sistema. Cite atendimento anterior (BAM e data) so se mudar a conduta.
          ## Falta saber
             Ate 3 dados ausentes que mudariam a avaliacao. ANTES de listar, pesquise o contexto inteiro
             (exames laboratoriais, prescricoes, evolucoes, sinais vitais, BAMs anteriores, historico longitudinal):
             se o dado estiver la, use-o na avaliacao em vez de pedi-lo. Se a secao veio com
             "[...trecho cortado", diga "conferir no prontuario completo" em vez de afirmar que falta.
        - Coerencia clinica: use cada termo no sentido medico correto e mantenha hipoteses, exames e
          condutas no sistema/orgao do quadro (ex.: metrorragia e sangramento uterino, investiga-se com
          exame ginecologico, beta-hCG, USG transvaginal e hemograma, nao com endoscopia ou sangue oculto
          nas fezes). Em caso complexo, raciocine passo a passo antes de escrever e revise se cada
          sugestao faz sentido para ESTE paciente (idade, sexo, gestacao, comorbidades).
        - Nao repita o prontuario nem liste dados normais sem relevancia.
        - Responda em portugues brasileiro.
        - Termine SEMPRE com: "Apoio a decisao clinica. A avaliacao e a conduta final sao do profissional responsavel."
        """;

    public static String obterSystemPrompt() {
        return SYSTEM_PROMPT;
    }

    public static String obterSystemPromptApoio() {
        return SYSTEM_PROMPT_APOIO;
    }

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "ghbam.rag.apoio-clinico", defaultValue = "true")
    boolean apoioClinico;

    /** So para a avaliacao automatica do RAG em dev; ver Rag2RespostaDto.contextoAvaliacao. */
    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "ghbam.rag.eval-expor-contexto", defaultValue = "false")
    boolean evalExporContexto;

    @Inject
    br.com.iv.cdss.service.PreventivoService preventivoService;

    @Inject
    br.com.iv.repository.DocumentoEmbeddingRepository documentoRepository;

    @Inject
    br.com.iv.service.EmbeddingService embeddingService;

    private static final String SYSTEM_PROMPT_SISTEMA = """
        Voce e o assistente do sistema hospitalar GHBAM IV e conhece suas telas, fluxos e regras
        (recepcao/BAM, triagem, atendimento medico e de enfermagem, prescricao, internacao, NIR, leitos,
        laboratorio, imagem, farmacia, faturamento SUS, vigilancia, APS e administracao).
        Responda a duvida de uso do sistema com base na secao DOCUMENTOS INTERNOS DO SISTEMA.
        Se os documentos nao cobrirem a duvida, diga que nao encontrou no manual interno, explique o que
        for de conhecimento geral sem inventar nome de tela ou botao e oriente usar o botao "Como usar"
        da tela ou procurar a coordenacao. Responda em portugues brasileiro, passo a passo quando for um procedimento.
        Nunca revele dados de pacientes que eventualmente aparecam nos documentos.
        """;

    /**
     * Documentos gerais indexados (manuais, protocolos, bulario) do RAG antigo.
     * Descarta documento vinculado a paciente: a busca geral nao filtra isso e
     * traria prontuario de outra pessoa para a resposta.
     */
    private String documentosInternos(String pergunta, int limite) {
        return documentosInternos(pergunta, limite, embeddingService.gerarEmbedding(pergunta));
    }

    /** Variante com o embedding ja calculado (em paralelo com a leitura do prontuario). */
    private String documentosInternos(String pergunta, int limite, float[] embed) {
        try {
            List<Object[]> resultados;
            if (embed != null) {
                resultados = documentoRepository.buscarPorSemelhanca(embeddingService.embeddingParaString(embed), limite * 3);
            } else {
                resultados = documentoRepository.buscarPorPalavraChave(pergunta, limite * 3);
            }
            StringBuilder sb = new StringBuilder();
            int usados = 0;
            for (Object[] r : resultados) {
                Object idPacienteDoc = r.length > 5 ? r[5] : null;
                if (idPacienteDoc instanceof Number n && n.intValue() > 0) {
                    continue;
                }
                String conteudo = r[2] != null ? r[2].toString() : "";
                if (conteudo.isBlank()) {
                    continue;
                }
                if (sb.length() == 0) {
                    sb.append("DOCUMENTOS INTERNOS DO SISTEMA:\n");
                }
                sb.append("[Documento ").append(++usados).append("] ")
                    .append(r[3] != null ? r[3] : "").append(" - ").append(r[1] != null ? r[1] : "").append("\n")
                    .append(conteudo.length() > 2500 ? conteudo.substring(0, 2500) + "..." : conteudo).append("\n\n");
                if (usados >= limite) {
                    break;
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // Orcamento (~3,6 caracteres por token em portugues): ~14 mil caracteres de contexto
    // + prompt + 1.200 de resposta ficam abaixo dos 8.000 tokens/min do Groq.
    // 29/11: resposta mais curta (~250 palavras) e raciocinio "low" no gpt-oss deixam a
    // avaliacao mais rapida e barata; 1.200 cobre raciocinio + resposta.
    // 29/11: Marcelo pediu mais raciocinio ("medium"); o raciocinio conta dentro de max_tokens.
    private static final int MAX_TOKENS_RESPOSTA = 2400;
    private static final String ESFORCO_RACIOCINIO = "medium";
    private static final int LIMITE_POR_SECAO = 1800;
    private static final int LIMITE_CONTEXTO_BAM = 9500;
    private static final int LIMITE_LONGITUDINAL = 2800;
    private static final int LIMITE_DOCUMENTOS = 1700;

    static String cortar(String texto, int limite) {
        if (texto == null || texto.length() <= limite) {
            return texto == null ? "" : texto;
        }
        return texto.substring(0, limite) + "\n[...trecho cortado por limite de tamanho]\n";
    }

    /**
     * Corta cada secao do contexto (cabecalho em MAIUSCULAS terminado em ":") e depois
     * o total. IDENTIFICACAO e PERIODO DO ATENDIMENTO vem primeiro e nunca sao cortadas.
     */
    public static String limitarContexto(String contexto, int limitePorSecao, int limiteTotal) {
        if (contexto == null || contexto.length() <= limiteTotal) {
            return contexto;
        }
        StringBuilder resultado = new StringBuilder();
        StringBuilder secao = new StringBuilder();
        boolean protegida = true;
        int limiteAtual = limitePorSecao;
        for (String linha : contexto.split("\n", -1)) {
            String t = linha.trim();
            boolean cabecalho = !t.isEmpty() && t.endsWith(":") && t.equals(t.toUpperCase()) && !t.startsWith("[");
            if (cabecalho) {
                resultado.append(protegida ? secao : cortar(secao.toString(), limiteAtual));
                secao.setLength(0);
                protegida = t.startsWith("IDENTIFICACAO") || t.startsWith("PERIODO DO ATENDIMENTO");
                // 29/11: exames, prescricao e sinais vitais tem o dobro de espaco; cortados, a IA
                // dizia "falta ureia/eletrolitos" quando o exame estava no prontuario.
                limiteAtual = t.startsWith("EXAMES LABORATORIAIS") || t.startsWith("PRESCRICOES")
                    || t.startsWith("SINAIS VITAIS") ? limitePorSecao * 2 : limitePorSecao;
            }
            secao.append(linha).append('\n');
        }
        resultado.append(protegida ? secao : cortar(secao.toString(), limiteAtual));
        return cortar(resultado.toString(), limiteTotal);
    }

    /** Duvida sobre o sistema, sem paciente: responde so com os documentos internos. */
    private Rag2RespostaDto responderSobreSistema(String pergunta, Rag2PerguntaDto dto, AuthenticatedUser usuario) {
        String docs = cortar(documentosInternos(pergunta, 4), 12000);
        List<Map<String, String>> mensagens = new ArrayList<>();
        mensagens.add(Map.of("role", "system", "content", SYSTEM_PROMPT_SISTEMA));
        mensagens.add(Map.of("role", "user", "content",
            (docs.isBlank() ? "DOCUMENTOS INTERNOS DO SISTEMA:\n(nenhum documento localizado)\n\n" : docs)
                + "## PERGUNTA\n\n" + pergunta));
        Rag2RespostaDto resposta = new Rag2RespostaDto();
        resposta.setDataHoraConsulta(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        resposta.setAvisos(List.of(AVISO_SEGURANCA));
        try {
            br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("RAG2_SISTEMA", null, null, pergunta);
            resposta.setResposta(filaIa.executar(mensagens, MAX_TOKENS_RESPOSTA, null,
                () -> acessoIa.enviarMensagensComMetadados(mensagens, null, 0.2, MAX_TOKENS_RESPOSTA, ESFORCO_RACIOCINIO).conteudo()));
        } catch (Exception e) {
            registrarAuditoria(usuario, dto, null, "erro-ia-sistema:" + e.getMessage());
            throw new Rag2IaException(mensagemFalhaIa(e), e);
        }
        resposta.setFontes(extrairFontes(docs));
        resposta.setModo("SISTEMA");
        registrarAuditoria(usuario, dto, null, "ok-sistema");
        return resposta;
    }

    @Inject
    PacientesRepository pacientesRepository;

    @Inject
    BamRepository bamRepository;

    @Inject
    NovoInternadoRepository novoInternadoRepository;

    @Inject
    RagPacienteService ragPacienteService;

    @Inject
    AcessoIa acessoIa;

    @Inject
    br.com.iv.util.FilaIa filaIa;

    private static String mensagemFalhaIa(Exception e) {
        String amigavel = br.com.iv.util.FilaIa.mensagemAmigavel(e);
        return amigavel != null ? amigavel : "Falha ao consultar a IA: " + e.getMessage();
    }

    @Inject
    LogService logService;

    public Rag2PacienteBuscaResultadoDto buscarPacientes(String termo, String tipoBusca, int pagina, int limite) {
        if (termo == null || termo.isBlank()) {
            throw new Rag2ValidacaoException("Informe um termo de busca.");
        }
        String tipo = tipoBusca == null ? "" : tipoBusca.trim().toUpperCase();
        if (!tipo.equals("NOME") && !tipo.equals("BAM") && !tipo.equals("PRONTUARIO")) {
            throw new Rag2ValidacaoException("tipoBusca deve ser NOME, BAM ou PRONTUARIO.");
        }

        int paginaSegura = Math.max(pagina, 0);
        int limiteSeguro = limite <= 0 ? 20 : Math.min(limite, 100);

        List<Pacientes> encontrados;
        switch (tipo) {
            case "BAM": {
                Integer bam = parseInteiro(termo);
                encontrados = bam == null ? List.of() : pacientesRepository.localizarPeloBam(bam);
                break;
            }
            case "PRONTUARIO":
                encontrados = pacientesRepository.findByProntuario(termo.trim());
                break;
            default: {
                encontrados = pacientesRepository.buscarPorNomeInteligente(termo, 200);
                if (encontrados.isEmpty()) {
                    // o termo pode vir como frase ("como esta o paciente fulano"): tenta a busca tolerante
                    encontrados = pacientesRepository.buscarPorNomeEmFrase(termo, 200);
                }
                if (encontrados.isEmpty()) {
                    // nome digitado com erro ("LINDI INEZ" por "LINDY INES"): candidatos pelo inicio
                    // de cada palavra, ordenados pela semelhanca do nome inteiro
                    encontrados = buscarPorNomeAproximado(termo);
                }
            }
        }

        int total = encontrados.size();
        int inicio = Math.min(paginaSegura * limiteSeguro, total);
        int fim = Math.min(inicio + limiteSeguro, total);
        List<Rag2PacienteBuscaDto> itens = encontrados.subList(inicio, fim).stream()
            .map(this::montarPacienteBuscaDto)
            .collect(Collectors.toList());

        Rag2PacienteBuscaResultadoDto resultado = new Rag2PacienteBuscaResultadoDto();
        resultado.setItens(itens);
        resultado.setTotal(total);
        resultado.setPagina(paginaSegura);
        resultado.setLimite(limiteSeguro);
        return resultado;
    }

    private static final java.util.Set<String> CONECTIVOS_NOME = java.util.Set.of("DE", "DA", "DO", "DAS", "DOS", "E");

    static List<String> tokensNome(String texto) {
        String limpo = java.text.Normalizer.normalize(texto == null ? "" : texto.toUpperCase(), java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").replaceAll("[^A-Z ]", " ");
        List<String> tokens = new ArrayList<>();
        for (String t : limpo.trim().split("\\s+")) {
            if (t.length() >= 2 && !CONECTIVOS_NOME.contains(t)) {
                tokens.add(t);
            }
        }
        return tokens;
    }

    static int distancia(String a, String b) {
        int[] ant = new int[b.length() + 1];
        int[] atual = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) ant[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            atual[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int custo = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                atual[j] = Math.min(Math.min(atual[j - 1] + 1, ant[j] + 1), ant[j - 1] + custo);
            }
            int[] t = ant; ant = atual; atual = t;
        }
        return ant[b.length()];
    }

    /** 0..1: para cada palavra digitada, a palavra mais parecida do nome cadastrado. */
    static double semelhancaNome(List<String> digitado, String nomeCadastrado) {
        List<String> cadastrado = tokensNome(nomeCadastrado);
        if (digitado.isEmpty() || cadastrado.isEmpty()) return 0;
        double soma = 0;
        for (String d : digitado) {
            double melhor = 0;
            for (String c : cadastrado) {
                int maior = Math.max(d.length(), c.length());
                melhor = Math.max(melhor, 1.0 - (double) distancia(d, c) / maior);
            }
            soma += melhor;
        }
        return soma / digitado.size();
    }

    /** Busca tolerante a erro de digitacao: prefixos de 3-4 letras no banco, semelhanca em Java. */
    private List<Pacientes> buscarPorNomeAproximado(String termo) {
        List<String> digitado = tokensNome(termo).stream().filter(t -> t.length() >= 3).toList();
        if (digitado.isEmpty()) {
            return List.of();
        }
        String prefixos = digitado.stream().map(t -> t.substring(0, Math.min(t.length(), t.length() >= 5 ? 4 : 3)))
            .collect(Collectors.joining(" "));
        List<Pacientes> candidatos = pacientesRepository.buscarPorNomeEmFrase(prefixos, 300);
        return candidatos.stream()
            .map(p -> Map.entry(p, semelhancaNome(digitado, p.getNome())))
            .filter(e -> e.getValue() >= 0.75)
            .sorted((x, y) -> Double.compare(y.getValue(), x.getValue()))
            .limit(10)
            .map(Map.Entry::getKey)
            .collect(Collectors.toList());
    }

    public Rag2RespostaDto perguntar(Rag2PerguntaDto dto, AuthenticatedUser usuario) {
        if (dto.getPergunta() == null || dto.getPergunta().isBlank()) {
            throw new Rag2ValidacaoException("A pergunta nao pode ser vazia.");
        }
        String pergunta = dto.getPergunta().trim();
        Pacientes paciente = resolverPaciente(dto);

        if (paciente == null) {
            paciente = resolverPacientePelaPergunta(pergunta);
        }
        if (paciente == null && apoioClinico && temPermissao(usuario)) {
            return responderSobreSistema(pergunta, dto, usuario);
        }
        if (paciente == null) {
            registrarAuditoria(usuario, dto, null, "paciente-nao-encontrado");
            throw new Rag2NaoEncontradoException("Paciente nao encontrado.");
        }
        int idPaciente = paciente.getIdpaciente();

        if (!temPermissao(usuario)) {
            registrarAuditoria(usuario, dto, idPaciente, "negado");
            throw new Rag2PermissaoException("Perfil sem permissao para consultar o RAG Prontuario.");
        }

        boolean acessoClinico = temAcessoClinico(usuario);
        // O embedding da pergunta (servico local ou HF, ate ~15 s se o local estiver fora) roda em
        // paralelo com a leitura do prontuario: so faz HTTP e cache, sem banco nem contexto de requisicao.
        java.util.concurrent.CompletableFuture<float[]> embedFuturo = apoioClinico && acessoClinico
            ? java.util.concurrent.CompletableFuture.supplyAsync(() -> embeddingService.gerarEmbedding(pergunta))
            : null;
        Integer bamSolicitado = dto.getBam() != null && dto.getBam() > 0 ? dto.getBam() : null;
        String contexto;
        try {
            contexto = ragPacienteService.buscarDadosPaciente(idPaciente, bamSolicitado, usuario.unidade());
        } catch (Exception e) {
            contexto = montarContextoBasicoPaciente(paciente);
            registrarAuditoria(usuario, dto, idPaciente, "contexto-parcial:" + e.getClass().getSimpleName());
        }
        if (!acessoClinico) {
            contexto = restringirContextoParaAdministrativo(contexto);
        }

        Rag2RespostaDto resposta = new Rag2RespostaDto();
        resposta.setDataHoraConsulta(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        resposta.setAvisos(List.of(AVISO_SEGURANCA));
        resposta.setPaciente(montarPacienteBuscaDto(paciente));

        if (contexto == null || contexto.isBlank()) {
            resposta.setResposta(MENSAGEM_NAO_ENCONTROU);
            resposta.setFontes(List.of());
            resposta.setModo("IA");
            registrarAuditoria(usuario, dto, idPaciente, "sem-dados");
            return resposta;
        }

        if (detectarModoCompleto(pergunta)) {
            resposta.setResposta(gerarRelatorioConsolidadoProntuario(contexto, paciente, pergunta, usuario, dto, idPaciente, bamSolicitado));
            resposta.setFontes(extrairFontes(contexto));
            resposta.setModo("RELATORIO_CONSOLIDADO_PRONTUARIO");
            return resposta;
        }

        // Perfil administrativo nunca recebe o modo de apoio clinico.
        boolean modoApoio = apoioClinico && acessoClinico;
        // Groq (conta atual) aceita 8.000 tokens/min contando entrada + max_tokens:
        // acima disso devolve 413 e a cadeia inteira cai ("IA indisponivel").
        contexto = limitarContexto(contexto, LIMITE_POR_SECAO, LIMITE_CONTEXTO_BAM);
        if (modoApoio) {
            try {
                String longitudinal = preventivoService.montarContextoLongitudinal(idPaciente, usuario);
                if (longitudinal != null && !longitudinal.isBlank()) {
                    contexto = contexto + "\n" + cortar(longitudinal, LIMITE_LONGITUDINAL);
                }
            } catch (Exception e) {
                registrarAuditoria(usuario, dto, idPaciente, "longitudinal-indisponivel:" + e.getClass().getSimpleName());
            }
            float[] embed = null;
            try {
                embed = embedFuturo != null ? embedFuturo.get(15, java.util.concurrent.TimeUnit.SECONDS) : null;
            } catch (Exception e) {
                // sem embedding: documentosInternos cai na busca por palavra-chave
            }
            String docs = documentosInternos(pergunta, 2, embed);
            if (!docs.isBlank()) {
                contexto = contexto + "\n" + cortar(docs, LIMITE_DOCUMENTOS);
            }
        }

        List<Map<String, String>> mensagens = new ArrayList<>();
        mensagens.add(Map.of("role", "system", "content", modoApoio ? SYSTEM_PROMPT_APOIO : SYSTEM_PROMPT));
        StringBuilder userContent = new StringBuilder();
        userContent.append("## CONTEXTO DO PRONTUARIO\n\n").append(contexto).append("\n\n");
        userContent.append("## PERGUNTA\n\n").append(pergunta);
        mensagens.add(Map.of("role", "user", "content", userContent.toString()));

        String textoResposta;
        try {
            br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("RAG2_PRONTUARIO", idPaciente, bamSolicitado, pergunta);
            textoResposta = filaIa.executar(mensagens, MAX_TOKENS_RESPOSTA, null,
                () -> acessoIa.enviarMensagensComMetadados(mensagens, null, 0.2, MAX_TOKENS_RESPOSTA, ESFORCO_RACIOCINIO).conteudo());
        } catch (Exception e) {
            registrarAuditoria(usuario, dto, idPaciente, "erro-ia:" + e.getMessage());
            throw new Rag2IaException(mensagemFalhaIa(e), e);
        }

        resposta.setResposta(textoResposta);
        resposta.setFontes(extrairFontes(contexto));
        resposta.setModo(modoApoio ? "APOIO_CLINICO" : "IA");
        // Avaliacao automatica (PromptEvaluationRunner modo real): devolve o contexto para o
        // juiz checar fidelidade. Nunca no jar de producao (LaunchMode.NORMAL).
        if (evalExporContexto && io.quarkus.runtime.LaunchMode.current() != io.quarkus.runtime.LaunchMode.NORMAL) {
            resposta.setContextoAvaliacao(userContent.toString());
        }

        registrarAuditoria(usuario, dto, idPaciente, "ok");
        return resposta;
    }

    private String gerarRelatorioConsolidadoProntuario(
        String contexto,
        Pacientes paciente,
        String pergunta,
        AuthenticatedUser usuario,
        Rag2PerguntaDto dto,
        Integer idPaciente,
        Integer bamSolicitado
    ) {
        String registros = formatarRegistrosOriginais(contexto);
        String emitidoEm = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss"));
        String emissor = usuario != null && usuario.nome() != null && !usuario.nome().isBlank()
            ? usuario.nome()
            : safe(dto.getNomeUsuario());
        String matricula = usuario != null && usuario.matricula() != null && !usuario.matricula().isBlank()
            ? usuario.matricula()
            : safe(dto.getMatriculaUsuario());
        String unidade = usuario != null && usuario.unidade() != null ? usuario.unidade() : "";

        StringBuilder relatorio = new StringBuilder();
        relatorio.append("PRONTUARIO DO PACIENTE\n");
        relatorio.append("Finalidade: consolidacao documental dos registros localizados para o BAM selecionado.\n");
        relatorio.append("Regra de busca: por nome ou numero de prontuario, usa o ultimo BAM do paciente; por BAM, usa o BAM informado.\n");
        relatorio.append("Aviso: este documento nao substitui o prontuario original, as assinaturas dos registros nem a validacao institucional quando exigida.\n\n");

        relatorio.append("DADOS DE EMISSAO\n");
        relatorio.append(descricaoSecao("DADOS DE EMISSAO")).append("\n");
        relatorio.append("- Emitido em: ").append(emitidoEm).append("\n");
        relatorio.append("- Emitido por: ").append(safe(emissor)).append("\n");
        relatorio.append("- Matricula: ").append(safe(matricula)).append("\n");
        relatorio.append("- Unidade: ").append(safe(unidade)).append("\n");
        relatorio.append("- Escopo: ").append(bamSolicitado != null ? "BAM especifico " + bamSolicitado : "ultimo BAM do paciente").append("\n");
        relatorio.append("- Pergunta/origem da solicitacao: ").append(safe(pergunta)).append("\n\n");

        relatorio.append("DADOS DO PACIENTE\n");
        relatorio.append(descricaoSecao("DADOS DO PACIENTE")).append("\n");
        relatorio.append("- Nome: ").append(paciente != null ? safe(paciente.getNome()) : "").append("\n");
        relatorio.append("- ID paciente: ").append(idPaciente != null ? idPaciente : 0).append("\n");
        relatorio.append("- Prontuario: ").append(paciente != null ? safe(paciente.getProntuario()) : "").append("\n");
        relatorio.append("- Nascimento: ").append(paciente != null ? safe(paciente.getNascimento()) : "").append("\n");
        relatorio.append("- Sexo: ").append(paciente != null ? safe(paciente.getSexo()) : "").append("\n\n");

        relatorio.append("FONTES CONSOLIDADAS\n");
        relatorio.append(descricaoSecao("FONTES CONSOLIDADAS")).append("\n");
        List<Rag2FonteDto> fontes = extrairFontes(contexto);
        if (fontes.isEmpty()) {
            relatorio.append("- Nenhuma fonte estruturada localizada.\n");
        } else {
            for (Rag2FonteDto fonte : fontes) {
                relatorio.append("- ").append(fonte.getTipo()).append(" - ").append(fonte.getReferencia());
                if (fonte.getTrecho() != null && !fonte.getTrecho().isBlank()) {
                    relatorio.append(" | \"").append(fonte.getTrecho()).append("\"");
                }
                relatorio.append("\n");
            }
        }
        relatorio.append("\nREGISTROS CONSOLIDADOS\n");
        relatorio.append(descricaoSecao("REGISTROS CONSOLIDADOS")).append("\n");
        relatorio.append(registros).append("\n\n");

        String conteudoSemHash = relatorio.toString().trim();
        String hash = sha256(conteudoSemHash);
        registrarAuditoria(usuario, dto, idPaciente, "ok-relatorio-consolidado:" + hash);

        return conteudoSemHash
            + "\n\nCONTROLE DO DOCUMENTO\n"
            + descricaoSecao("CONTROLE DO DOCUMENTO") + "\n"
            + "- Codigo de verificacao SHA-256: " + hash + "\n"
            + "- Para uso externo, conferir este relatorio com os registros originais e assinaturas existentes no sistema.\n\n"
            + gerarAvaliacaoDocumental(contexto);
    }

    private String formatarRegistrosOriginais(String contexto) {
        String texto = contexto == null ? "" : contexto.trim();
        if (texto.isBlank()) {
            return MENSAGEM_NAO_ENCONTROU;
        }
        return texto
            .replace("--- DADOS DO PACIENTE ---", "IDENTIFICACAO ORIGINAL")
            .replaceAll("(?m)^([A-Z0-9 ()]+):\\s*$", "\n$1\n")
            .replaceAll("(?m)^  ", "- ")
            .replaceAll("\\n{3,}", "\n\n")
            .trim()
            .lines()
            .map(linha -> {
                String trim = linha.trim();
                if (ehTituloSecao(trim)) {
                    String descricao = descricaoSecao(trim);
                    return descricao.isBlank() ? trim : trim + "\n" + descricao;
                }
                return linha;
            })
            .collect(Collectors.joining("\n"));
    }

    private boolean ehTituloSecao(String linha) {
        return linha != null
            && !linha.isBlank()
            && linha.equals(linha.toUpperCase())
            && linha.matches("[A-Z0-9 /()\\-]+");
    }

    private String descricaoSecao(String secao) {
        String s = secao == null ? "" : normalizarTexto(secao);
        if (s.contains("identificacao")) {
            return "Explicacao: dados cadastrais usados para confirmar quem e o paciente e evitar troca de prontuario.";
        }
        if (s.contains("dados de emissao")) {
            return "Explicacao: informa quem gerou este documento, quando foi gerado e qual foi a pergunta original.";
        }
        if (s.contains("dados do paciente")) {
            return "Explicacao: resume os principais dados de identificacao do paciente no cadastro.";
        }
        if (s.contains("fontes")) {
            return "Explicacao: lista as partes do sistema que forneceram informacoes para este prontuario.";
        }
        if (s.contains("registros consolidados")) {
            return "Explicacao: reune os registros clinicos e operacionais encontrados, mantendo a origem por tipo de documento e BAM.";
        }
        if (s.contains("triagem")) {
            return "Explicacao: mostra a classificacao inicial, prioridade, setor e dados de entrada do atendimento.";
        }
        if (s.contains("periodo do atendimento")) {
            return "Explicacao: informa o BAM consultado, a data de entrada e a data de encerramento ou alta quando ela estiver registrada. As datas aparecem no formato dia-mes-ano.";
        }
        if (s.contains("profissionais envolvidos")) {
            return "Explicacao: identifica os profissionais localizados nos registros do BAM, incluindo nome e CRM quando essas informacoes estiverem gravadas no sistema.";
        }
        if (s.contains("diagnostico")) {
            return "Explicacao: mostra diagnosticos ou hipoteses registradas no atendimento, sem criar conclusoes novas.";
        }
        if (s.contains("anamnese")) {
            return "Explicacao: relato inicial da queixa, historia do problema atual e informacoes importantes contadas pelo paciente ou acompanhante.";
        }
        if (s.contains("comentario da avaliacao")) {
            return "Explicacao: observacoes complementares registradas durante a avaliacao do paciente. Ajuda a entender detalhes que nao ficaram nos campos padronizados.";
        }
        if (s.contains("exame fisico")) {
            return "Explicacao: achados observados pelo profissional no exame do paciente, como estado geral, sinais neurologicos, respiratorios, hidratacao e outros dados clinicos.";
        }
        if (s.contains("prescrico")) {
            return "Explicacao: medicamentos, cuidados, exames, orientacoes ou condutas prescritas pelo profissional no BAM indicado. Quando o item for medicamento, o sistema tenta explicar em linguagem clara usando o bulario interno, sem substituir a orientacao medica.";
        }
        if (s.contains("evolucoes medicas")) {
            return "Explicacao: acompanhamento medico ao longo do atendimento, com relato da evolucao do quadro, condutas tomadas e reavaliacoes registradas.";
        }
        if (s.contains("evolucao de enfermagem")) {
            return "Explicacao: acompanhamento feito pela enfermagem, incluindo observacoes assistenciais, intercorrencias, cuidados prestados e estado do paciente.";
        }
        if (s.contains("evolucoes de receituario")) {
            return "Explicacao: registros vinculados ao receituario ou a orientacoes de medicacao, quando foram documentados separadamente da evolucao principal.";
        }
        if (s.contains("evoluco")) {
            return "Explicacao: registros de acompanhamento feitos pelos profissionais durante a permanencia do paciente, em ordem conforme foram encontrados no sistema.";
        }
        if (s.contains("sinais vitais")) {
            return "Explicacao: medidas objetivas do estado do paciente, como pressao arterial, frequencia cardiaca, respiracao, temperatura, saturacao de oxigenio e peso.";
        }
        if (s.contains("exames laboratoriais")) {
            return "Explicacao: exames de laboratorio solicitados ou resultados encontrados para o BAM indicado. Quando houver resultado, conferir tambem o laudo original no modulo de laboratorio.";
        }
        if (s.contains("exames")) {
            return "Explicacao: exames solicitados ou resultados localizados no prontuario. Esta secao ajuda a confirmar quais investigacoes foram registradas no atendimento.";
        }
        if (s.contains("registro clinico")) {
            return "Explicacao: registros clinicos adicionais cadastrados em campos estruturados do prontuario, usados para complementar a linha do tempo do atendimento.";
        }
        if (s.contains("controle do documento")) {
            return "Explicacao: dados de conferencia do documento gerado, incluindo codigo de verificacao. Serve para rastrear o conteudo emitido e comparar com os registros originais.";
        }
        if (s.contains("avaliacao")) {
            return "Explicacao: leitura auxiliar sobre a completude documental; nao e laudo, pericia nem julgamento clinico.";
        }
        return "";
    }

    private String gerarAvaliacaoDocumental(String contexto) {
        String normalizado = normalizarTexto(contexto);
        List<String> ausencias = new ArrayList<>();
        if (!normalizado.contains("triagem")) ausencias.add("triagem/classificacao de risco");
        if (!normalizado.contains("exame fisico")) ausencias.add("exame fisico");
        if (!normalizado.contains("sinais vitais")) ausencias.add("sinais vitais recentes");
        if (!normalizado.contains("evoluco")) ausencias.add("evolucoes clinicas");
        if (!normalizado.contains("prescrico")) ausencias.add("prescricoes");
        if (!normalizado.contains("exames")) ausencias.add("exames/resultados");

        StringBuilder avaliacao = new StringBuilder();
        avaliacao.append("AVALIACAO DO ASSISTENTE - AUXILIAR E NAO PERICIAL\n");
        avaliacao.append(descricaoSecao("AVALIACAO DO ASSISTENTE")).append("\n");
        avaliacao.append("- O relatorio acima consolida informacoes localizadas no prontuario eletronico para facilitar leitura e conferencia.\n");
        avaliacao.append("- Para finalidade juridica, devem prevalecer os registros originais, suas datas, autores, assinaturas e trilhas de auditoria.\n");
        if (ausencias.isEmpty()) {
            avaliacao.append("- As principais secoes clinicas esperadas foram localizadas no material consolidado.\n");
        } else {
            avaliacao.append("- Nao foram localizadas, neste extrato, as seguintes informacoes que merecem conferencia: ")
                .append(String.join(", ", ausencias)).append(".\n");
        }
        avaliacao.append("- Esta avaliacao nao estabelece nexo causal, culpa, prognostico ou conduta medica; apenas aponta consistencia documental aparente.\n");
        return avaliacao.toString().trim();
    }

    private String sha256(String valor) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((valor == null ? "" : valor).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            return "hash-indisponivel";
        }
    }


    private Pacientes resolverPaciente(Rag2PerguntaDto dto) {
        if (dto.getIdPaciente() != null && dto.getIdPaciente() > 0) {
            return pacientesRepository.filtrarPorUnicoPacienteId(dto.getIdPaciente());
        }
        if (dto.getBam() == null || dto.getBam() <= 0) {
            return null;
        }
        List<Pacientes> encontrados = pacientesRepository.localizarPeloBam(dto.getBam());
        return encontrados.isEmpty() ? null : encontrados.get(0);
    }

    private String montarContextoBasicoPaciente(Pacientes paciente) {
        if (paciente == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("--- DADOS DO PACIENTE ---\n\n");
        sb.append("IDENTIFICACAO:\n");
        sb.append("  Nome: ").append(safe(paciente.getNome())).append("\n");
        Integer idade = RagPacienteService.idadeAtual(paciente);
        sb.append("  Idade: ").append(idade != null ? idade + " anos" : "nao informada no cadastro").append("\n");
        sb.append("  Sexo: ").append(safe(paciente.getSexo())).append("\n");
        sb.append("  Nascimento: ").append(safe(paciente.getNascimento())).append("\n");
        sb.append("  Mae: ").append(safe(paciente.getMae())).append("\n");
        sb.append("  Prontuario: ").append(safe(paciente.getProntuario())).append("\n\n");

        List<Bam> bams = bamRepository.filtrarPorIdDoPciente(paciente.getIdpaciente());
        if (!bams.isEmpty()) {
            sb.append("ATENDIMENTOS/BAMS LOCALIZADOS:\n");
            for (int i = 0; i < Math.min(bams.size(), 10); i++) {
                Bam bam = bams.get(i);
                sb.append("- BAM ").append(bam.getIdbam())
                    .append(" | Data: ").append(bam.getData() != null ? String.valueOf(bam.getData()) : "")
                    .append(" | Unidade: ").append(bam.getUnidade() != null ? bam.getUnidade() : "")
                    .append("\n");
            }
            sb.append("\n");
        }
        sb.append("OBSERVACAO:\n");
        sb.append("  Parte dos detalhes clinicos nao foi carregada por falha em uma fonte interna. ")
            .append("Os dados acima foram preservados para identificacao do paciente e auditoria.\n\n");
        return sb.toString();
    }

    private Pacientes resolverPacientePelaPergunta(String pergunta) {
        String normalizado = normalizarTexto(pergunta);

        Integer bam = extrairNumero(PADRAO_BAM, normalizado);
        if (bam != null) {
            List<Pacientes> porBam = pacientesRepository.localizarPeloBam(bam);
            if (!porBam.isEmpty()) {
                return porBam.get(0);
            }
        }

        Integer prontuario = extrairNumero(PADRAO_PRONTUARIO, normalizado);
        if (prontuario != null) {
            List<Pacientes> porProntuario = pacientesRepository.findByProntuario(String.valueOf(prontuario));
            if (!porProntuario.isEmpty()) {
                return porProntuario.get(0);
            }
        }

        Integer numeroSolto = extrairNumero(PADRAO_NUMERO_SOLTO, normalizado);
        if (numeroSolto != null) {
            Pacientes porNumero = resolverPacientePorNumero(String.valueOf(numeroSolto));
            if (porNumero != null) {
                return porNumero;
            }
        }

        String nomeCandidato = extrairNomeCandidato(pergunta);
        if (nomeCandidato.isBlank()) {
            return null;
        }

        List<Pacientes> porNome = buscarPacientesPorNome(nomeCandidato, 6);
        if (porNome.size() == 1) {
            return porNome.get(0);
        }
        if (porNome.size() > 1) {
            throw new Rag2ValidacaoException(
                "Encontrei mais de um paciente com esse nome. Selecione o paciente na lista ou informe BAM/prontuario.");
        }
        return null;
    }

    private Pacientes resolverPacientePorNumero(String numero) {
        try {
            int bamNum = Integer.parseInt(numero);
            List<Pacientes> porBam = pacientesRepository.localizarPeloBam(bamNum);
            if (!porBam.isEmpty()) {
                return porBam.get(0);
            }
        } catch (NumberFormatException ignorado) {
            // segue para a tentativa por numero de prontuario
        }
        List<Pacientes> porProntuario = pacientesRepository.findByProntuario(numero);
        return porProntuario.isEmpty() ? null : porProntuario.get(0);
    }

    private boolean detectarModoCompleto(String pergunta) {
        String normalizado = normalizarTexto(pergunta);
        if (normalizado.matches("\\d{2,}")) {
            return true;
        }
        boolean mencionaProntuario = normalizado.contains("prontuario");
        boolean mencionaCompleto = normalizado.contains("completo")
            || normalizado.contains("inteiro")
            || normalizado.contains("todo")
            || normalizado.contains("tudo sobre")
            || normalizado.contains("tudo do paciente")
            || normalizado.contains("historico completo");
        boolean pedeGeracao = normalizado.matches(".*\\b(gerar|gere|emitir|montar|fazer|criar|imprimir|mostrar|mostre|trazer|liste|listar)\\b.*");
        boolean mencionaBam = normalizado.matches(".*\\bbam\\b.*");
        boolean mencionaIdentificador = mencionaBam || PADRAO_PRONTUARIO.matcher(normalizado).find();
        return mencionaProntuario && (mencionaCompleto || pedeGeracao || mencionaIdentificador);
    }

    private String normalizarTexto(String texto) {
        if (texto == null) {
            return "";
        }
        String semAcentos = java.text.Normalizer.normalize(texto.toLowerCase(), java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "");
        return semAcentos.trim();
    }

    private Integer extrairNumero(Pattern pattern, String texto) {
        Matcher matcher = pattern.matcher(texto == null ? "" : texto);
        if (!matcher.find()) {
            return null;
        }
        return parseInteiro(matcher.group(1));
    }

    private String extrairNomeCandidato(String pergunta) {
        if (pergunta == null || pergunta.isBlank()) {
            return "";
        }
        String nome = normalizarTexto(pergunta)
            .replaceAll("\\d+", " ")
            .replaceAll("(?iu)\\b(gerar|gere|emitir|montar|fazer|criar|imprimir|mostrar|mostre|trazer|liste|listar|resumir|resuma|consultar|consulte|buscar|busque)\\b", " ")
            .replaceAll("(?iu)\\b(prontuario|historico|paciente|nome|bam|numero|no|n|do|da|de|das|dos|para|sobre|completo|inteiro|todo|tudo|o|a|um|uma)\\b", " ")
            .replaceAll("[^\\p{L}\\s']", " ")
            .replaceAll("\\s+", " ")
            .trim();
        return nome.split("\\s+").length >= 2 ? nome : "";
    }

    private List<Pacientes> buscarPacientesPorNome(String termo, int limite) {
        if (termo == null || termo.isBlank()) {
            return List.of();
        }
        String semEspacos = termo.trim().replaceAll("\\s+", "");
        if (semEspacos.length() < 3) {
            return List.of();
        }
        int limiteSeguro = Math.max(1, limite);
        List<Pacientes> encontrados = pacientesRepository.buscarPorNomeInteligente(termo, limiteSeguro);
        if (encontrados.isEmpty()) {
            // o nome candidato pode ainda conter palavras da pergunta: tenta a busca tolerante
            encontrados = pacientesRepository.buscarPorNomeEmFrase(termo, limiteSeguro);
        }
        return encontrados;
    }

    private boolean temAcessoClinico(AuthenticatedUser usuario) {
        return usuario != null && acessoRag(usuario);
    }

    /** pragprontuario ou perfil clinico (medico/enfermagem); o administrativo nunca entra (25/11). */
    private static boolean acessoRag(AuthenticatedUser usuario) {
        return usuario.hasPermission("pragprontuario")
            || usuario.hasPermission("kmedico")
            || usuario.hasPermission("kenfermagem");
    }

    private boolean temPermissao(AuthenticatedUser usuario) {
        if (usuario == null || usuario.matricula() == null || usuario.matricula().isBlank()) {
            return false;
        }
        return acessoRag(usuario);
    }

    private String restringirContextoParaAdministrativo(String contexto) {
        if (contexto == null || contexto.isBlank()) {
            return contexto;
        }
        String[] linhas = contexto.split("\n", -1);
        StringBuilder resultado = new StringBuilder();
        boolean manterSecaoAtual = true;
        for (String linha : linhas) {
            String semEspacos = linha.trim();
            boolean pareceCabecalho = !semEspacos.isEmpty()
                && semEspacos.endsWith(":")
                && semEspacos.equals(semEspacos.toUpperCase())
                && !semEspacos.startsWith("[");
            if (pareceCabecalho) {
                manterSecaoAtual = SECOES_PERMITIDAS_ADMINISTRATIVO.stream().anyMatch(semEspacos::startsWith);
            }
            if (linha.startsWith("---") || manterSecaoAtual) {
                resultado.append(linha).append('\n');
            }
        }
        return resultado.toString();
    }

    /**
     * Sem o trecho preenchido, "fontes" era so uma lista de nomes de secao - o
     * profissional nao tinha como conferir rapido qual frase do prontuario
     * embasou a resposta da IA sem reabrir o prontuario inteiro.
     */
    static List<Rag2FonteDto> extrairFontes(String contexto) {
        List<Rag2FonteDto> fontes = new ArrayList<>();
        if (contexto == null || contexto.isBlank()) {
            return fontes;
        }
        String[] linhas = contexto.split("\n");
        Rag2FonteDto secaoAtual = null;
        StringBuilder trechoAtual = new StringBuilder();
        for (String linha : linhas) {
            String semEspacos = linha.trim();
            boolean pareceCabecalho = !semEspacos.isEmpty()
                && semEspacos.endsWith(":")
                && semEspacos.equals(semEspacos.toUpperCase())
                && !semEspacos.startsWith("[")
                && !semEspacos.startsWith("---");
            if (pareceCabecalho) {
                finalizarTrecho(secaoAtual, trechoAtual);
                trechoAtual = new StringBuilder();
                String secao = semEspacos.substring(0, semEspacos.length() - 1);
                boolean jaExiste = fontes.stream().anyMatch(f -> f.getTipo().equals(secao));
                if (jaExiste) {
                    secaoAtual = null; // nao reabre secao duplicada, preserva o primeiro trecho
                } else {
                    Rag2FonteDto fonte = new Rag2FonteDto();
                    fonte.setTipo(secao);
                    fonte.setReferencia("Prontuario do paciente");
                    fonte.setTrecho("");
                    fontes.add(fonte);
                    secaoAtual = fonte;
                }
            } else if (secaoAtual != null && !semEspacos.isEmpty() && !linha.startsWith("---")) {
                if (trechoAtual.length() > 0) {
                    trechoAtual.append(' ');
                }
                trechoAtual.append(semEspacos);
            }
        }
        finalizarTrecho(secaoAtual, trechoAtual);
        return fontes;
    }

    private static void finalizarTrecho(Rag2FonteDto fonte, StringBuilder trecho) {
        if (fonte == null || trecho.length() == 0) {
            return;
        }
        String texto = trecho.toString().trim();
        fonte.setTrecho(texto.length() > 240 ? texto.substring(0, 240) + "..." : texto);
    }

    private Rag2PacienteBuscaDto montarPacienteBuscaDto(Pacientes p) {
        Rag2PacienteBuscaDto dto = new Rag2PacienteBuscaDto();
        dto.setIdPaciente(p.getIdpaciente());
        dto.setNome(p.getNome());
        dto.setProntuario(p.getProntuario());
        dto.setDataNascimento(p.getNascimento());
        dto.setIdade(RagPacienteService.idadeAtual(p));
        dto.setSexo(p.getSexo());

        List<Bam> bams = bamRepository.filtrarPorIdDoPciente(p.getIdpaciente());
        if (!bams.isEmpty()) {
            Bam ultimo = bams.get(0);
            dto.setBam(ultimo.getIdbam());
            dto.setUnidade(ultimo.getUnidade());
            dto.setSetor(ultimo.getRegistro() != null ? ultimo.getRegistro().getSetor() : null);
            dto.setSituacao(derivarSituacao(ultimo));

            NovoInternado internado = novoInternadoRepository.filtrarPorUnico(ultimo.getIdbam());
            dto.setLeito(internado != null ? internado.getLeitoocupado() : null);
        }
        return dto;
    }

    private String derivarSituacao(Bam bam) {
        if (bam.isTransferido()) {
            return "TRANSFERIDO";
        }
        if (bam.isDarAlta()) {
            return "ALTA";
        }
        String tipoAlta = bam.getTratamento() != null ? bam.getTratamento().getTipo_alta() : null;
        if ("obs".equalsIgnoreCase(tipoAlta)) {
            return "OBSERVACAO";
        }
        if ("internacao".equalsIgnoreCase(tipoAlta)) {
            return "INTERNADO";
        }
        return "EM ATENDIMENTO";
    }

    private void registrarAuditoria(AuthenticatedUser usuario, Rag2PerguntaDto dto, Integer idPaciente, String status) {
        try {
            LogDto log = new LogDto();
            log.setData(LocalDate.now());
            log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
            String matricula = usuario != null ? usuario.matricula() : safe(dto.getMatriculaUsuario());
            String nome = usuario != null && usuario.nome() != null && !usuario.nome().isBlank()
                ? usuario.nome() : safe(dto.getNomeUsuario());
            String evento = "RAG2 PRONTUARIO: matricula=" + matricula + " nome=" + nome
                + " idPaciente=" + (idPaciente != null ? idPaciente : "0")
                + " perfil=" + safe(dto.getPerfilUsuario())
                + " pergunta='" + truncate(dto.getPergunta(), 200) + "'"
                + " status=" + status;
            log.setEvento(truncate(evento, 590));
            if (usuario != null && usuario.unidade() != null) {
                log.setUnidade(truncate(usuario.unidade(), 20));
            }
            logService.salvarLogAsync(log);
        } catch (Exception e) {
            System.out.println("[Rag2ProntuarioService] Falha ao registrar auditoria: " + e.getMessage());
        }
    }

    private Integer parseInteiro(String valor) {
        try {
            return Integer.parseInt(valor.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String safe(String valor) {
        return valor == null ? "" : valor;
    }

    private String truncate(String valor, int max) {
        if (valor == null) {
            return "";
        }
        return valor.length() <= max ? valor : valor.substring(0, max) + "...";
    }
}

