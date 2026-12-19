package br.com.iv.util;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Assistente geral (duvidas sobre o uso do sistema e perguntas gerais).
 * Separado do RAG de prontuario: NAO recebe dado de paciente e bloqueia texto que pareca identifica-lo.
 */
@Path("/api/ia/assistente")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AssistenteGeralResource {

    private static final int MAX_MENSAGENS = 8;
    private static final int MAX_CARACTERES = 1000;

    // CPF (com ou sem pontuacao), CNS/prontuario/BAM (sequencias longas de digitos) e "prontuario|bam|cns|cpf <numero>".
    private static final Pattern CPF = Pattern.compile("\\d{3}\\.?\\d{3}\\.?\\d{3}-?\\d{2}");
    private static final Pattern DIGITOS_LONGOS = Pattern.compile("\\d{6,}");
    private static final Pattern REFERENCIA_PACIENTE =
            Pattern.compile("(?i)\\b(prontu[aá]rio|bam|cns|cpf|cart[aã]o\\s+sus)\\s*(n[ºo°.]*)?\\s*:?\\s*\\d+");

    private static final String SISTEMA =
            "Voce e o assistente do sistema hospitalar GHBAM IV. Responda em portugues do Brasil, de forma curta e didatica. "
            + "Ajude com duvidas de uso do sistema (telas, fluxos, cadastros, relatorios) e com perguntas gerais. "
            + "Nao tem acesso a dados de pacientes, prontuarios, BAM ou qualquer informacao interna: se pedirem isso, "
            + "explique que nao pode e oriente a usar a propria tela do sistema. "
            + "Nao de diagnostico, conduta clinica nem dose de medicamento; para isso, oriente consultar o profissional responsavel. "
            + "Para duvidas sobre o GHBAM, responda SOMENTE com base nos TRECHOS DO MANUAL fornecidos abaixo. "
            + "Se os trechos nao cobrirem a pergunta (ou nao houver trechos), diga que nao encontrou isso no manual e sugira a aba Manual da Ajuda ou o suporte. "
            + "Nunca invente telas, botoes, menus ou passos que nao estejam nos trechos. "
            + "Perguntas gerais que nao sejam sobre o GHBAM podem ser respondidas normalmente.";
    private static final int MAX_CONTEXTO = 6000;

    @Inject
    AcessoIa acessoIa;

    @POST
    public Response perguntar(Map<String, Object> body) {
        Object bruto = body == null ? null : body.get("mensagens");
        if (!(bruto instanceof List<?> lista) || lista.isEmpty()) {
            return erro(Response.Status.BAD_REQUEST, "Digite sua pergunta.");
        }

        List<Map<String, String>> mensagens = new ArrayList<>();
        Object ctx = body.get("contexto");
        String trechos = ctx instanceof String c ? c.trim() : "";
        if (trechos.length() > MAX_CONTEXTO) trechos = trechos.substring(0, MAX_CONTEXTO);
        mensagens.add(Map.of("role", "system", "content", SISTEMA
                + (trechos.isEmpty() ? "\n\nTRECHOS DO MANUAL: (nenhum encontrado para esta pergunta)"
                                     : "\n\nTRECHOS DO MANUAL:\n" + trechos)));
        int inicio = Math.max(0, lista.size() - MAX_MENSAGENS);
        for (Object item : lista.subList(inicio, lista.size())) {
            if (!(item instanceof Map<?, ?> m)) continue;
            String papel = "assistant".equals(m.get("role")) ? "assistant" : "user";
            String texto = m.get("content") == null ? "" : m.get("content").toString().trim();
            if (texto.isEmpty()) continue;
            if (texto.length() > MAX_CARACTERES) texto = texto.substring(0, MAX_CARACTERES);
            if ("user".equals(papel) && pareceDadoDePaciente(texto)) {
                return erro(Response.Status.BAD_REQUEST,
                        "Sua mensagem parece ter CPF, CNS, prontuário ou BAM. Por segurança, não envie dados de pacientes aqui. Reescreva sem esses números.");
            }
            mensagens.add(Map.of("role", papel, "content", texto));
        }
        if (mensagens.size() < 2 || !"user".equals(mensagens.get(mensagens.size() - 1).get("role"))) {
            return erro(Response.Status.BAD_REQUEST, "Digite sua pergunta.");
        }

        br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("IA_ASSISTENTE_GERAL", null, null, null);
        try {
            // Cadeia normal do AcessoIa (Groq primeiro, depois as reservas).
            return Response.ok(Map.of("resposta", acessoIa.enviarMensagens(mensagens))).build();
        } catch (Exception e) {
            return erro(Response.Status.SERVICE_UNAVAILABLE,
                    "O assistente está indisponível no momento. Tente novamente em instantes ou consulte a Ajuda do sistema.");
        }
    }

    static boolean pareceDadoDePaciente(String texto) {
        return CPF.matcher(texto).find()
                || DIGITOS_LONGOS.matcher(texto).find()
                || REFERENCIA_PACIENTE.matcher(texto).find();
    }

    private static Response erro(Response.Status status, String mensagem) {
        return Response.status(status).entity(Map.of("erro", mensagem)).build();
    }
}
