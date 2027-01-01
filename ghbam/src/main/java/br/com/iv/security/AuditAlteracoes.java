package br.com.iv.security;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.hibernate.Hibernate;
import org.hibernate.Interceptor;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.type.Type;
import org.jboss.resteasy.reactive.server.core.CurrentRequestManager;
import org.jboss.resteasy.reactive.server.core.ResteasyReactiveRequestContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.quarkus.hibernate.orm.PersistenceUnitExtension;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * "O que foi realmente feito" para o log de auditoria, de todos os modulos num lugar so: cada registro criado,
 * alterado (antes → depois) ou excluido pelo Hibernate durante uma gravacao fica na requisicao, e o
 * AuditRequestFilter escreve na linha do log junto de quem fez e para quem.
 *
 * SQL direto e update/delete em massa nao passam por aqui: para eles vale o resumo do que a tela enviou
 * ({@link #resumirCorpo}).
 *
 * Senha, biometria, certificado, documento e contato do paciente aparecem so como "alterado" (LGPD);
 * texto longo aparece so com o tamanho - o conteudo continua no proprio registro.
 */
@PersistenceUnitExtension
@ApplicationScoped
public class AuditAlteracoes implements Interceptor {

    public static final String PROPRIEDADE = "audit.alteracoes";
    public static final String PROPRIEDADE_CORPO = "audit.corpoResumo";

    static final int LIMITE_REGISTROS = 12;
    static final int LIMITE_TEXTO = 80;
    static final int LIMITE_RESUMO = 1200;

    private static final Set<String> SEGREDOS = Set.of("senha", "pwd", "password", "token", "secret", "pfx",
            "certificado", "biometria", "foto", "imagem", "base64", "assinatura", "apikey",
            // avaliacao multiprofissional: pode conter o registro sigiloso da Psicologia
            "dadosespecificos", "registrosigiloso");
    // Contem: identificacao e contato. Exatos: nomes curtos que dariam falso positivo por "contem".
    private static final Set<String> PESSOAIS = Set.of("cpf", "cns", "telefone", "celular", "email", "endereco",
            "logradouro", "nomemae", "nomepai", "nomedamae", "nomedopai");
    private static final Set<String> PESSOAIS_EXATOS = Set.of("rg", "fir", "mae", "pai");
    // Tabelas de registro do proprio sistema: nao sao acao do usuario.
    private static final Set<String> ENTIDADES_IGNORADAS = Set.of("auditoria", "conectado", "presenca",
            "heartbeat", "token", "sessao");
    private static final String[] ROTULOS = { "getNome", "getDescricao", "getLocal", "getSetor", "getTitulo" };

    @Override
    public boolean onPersist(Object entity, Object id, Object[] state, String[] nomes, Type[] tipos) {
        registrar("criou", entity, id, state, null, nomes);
        return false;
    }

    @Override
    public boolean onFlushDirty(Object entity, Object id, Object[] atual, Object[] anterior, String[] nomes, Type[] tipos) {
        registrar("alterou", entity, id, atual, anterior, nomes);
        return false;
    }

    @Override
    public void onRemove(Object entity, Object id, Object[] state, String[] nomes, Type[] tipos) {
        registrar("excluiu", entity, id, state, null, nomes);
    }

    @SuppressWarnings("unchecked")
    private void registrar(String acao, Object entity, Object id, Object[] atual, Object[] anterior, String[] nomes) {
        try {
            ContainerRequestContext requisicao = requisicaoDeGravacao();
            if (requisicao == null || ignorada(entity.getClass().getSimpleName())) return;
            String descricao = descrever(acao, entity.getClass().getSimpleName(), id, rotulo(entity), atual, anterior, nomes);
            if (descricao == null) return;
            List<String> lista = (List<String>) requisicao.getProperty(PROPRIEDADE);
            if (lista == null) {
                lista = new ArrayList<>();
                requisicao.setProperty(PROPRIEDADE, lista);
            }
            lista.add(descricao);
        } catch (RuntimeException ignorado) {
            // auditoria nunca atrapalha a gravacao
        }
    }

    private static ContainerRequestContext requisicaoDeGravacao() {
        ResteasyReactiveRequestContext atual = CurrentRequestManager.get();
        if (atual == null) return null;
        ContainerRequestContext c = atual.getContainerRequestContext();
        String metodo = c.getMethod().toUpperCase(Locale.ROOT);
        String caminho = c.getUriInfo().getPath().replaceAll("^/+", "").toLowerCase(Locale.ROOT);
        if (caminho.startsWith("log")) return null;
        return "GET".equals(metodo) && !AuditRequestFilter.isLegacyGetWrite(caminho) ? null : c;
    }

    static boolean ignorada(String entidade) {
        String e = entidade.toLowerCase(Locale.ROOT);
        return e.equals("log") || ENTIDADES_IGNORADAS.stream().anyMatch(e::contains);
    }

    /** "alterou LocalCenso #5 "UTI 01" [disponivel: sim → não]"; null quando nada mudou de fato. */
    static String descrever(String acao, String entidade, Object id, String rotulo, Object[] atual, Object[] anterior,
            String[] nomes) {
        List<String> campos = new ArrayList<>();
        for (int i = 0; i < nomes.length; i++) {
            Object novo = atual == null ? null : atual[i];
            if (novo instanceof Collection<?> || (anterior != null && anterior[i] instanceof Collection<?>)) continue;
            if (anterior != null) {
                String antes = texto(anterior[i]);
                String depois = texto(novo);
                if (antes.equals(depois)) continue;
                if (antes.isEmpty() && depois.equals("não")) continue;
                if (sigiloso(nomes[i]) || conversa(entidade, nomes[i])) campos.add(nomes[i] + ": alterado");
                else campos.add(nomes[i] + ": " + exibir(antes) + " → " + exibir(depois));
            } else if (!"excluiu".equals(acao)) {
                String valor = texto(novo);
                if (valor.isEmpty() || valor.equals("não") || valor.equals("0")) continue;
                campos.add(nomes[i] + (sigiloso(nomes[i]) || conversa(entidade, nomes[i]) ? ": informado" : ": " + exibir(valor)));
            }
        }
        if (anterior != null && campos.isEmpty()) return null;
        StringBuilder sb = new StringBuilder(acao).append(' ').append(entidade);
        if (id != null) sb.append(" #").append(id);
        if (rotulo != null && !rotulo.isBlank()) sb.append(" \"").append(limpar(rotulo)).append('"');
        if (!campos.isEmpty()) sb.append(" [").append(String.join(", ", campos)).append(']');
        return sb.toString();
    }

    /** Junta os registros para uma linha de log, avisando quantos ficaram de fora. */
    static String juntar(List<?> registros) {
        StringBuilder sb = new StringBuilder();
        int usados = 0;
        for (Object r : registros) {
            String item = String.valueOf(r);
            if (usados == LIMITE_REGISTROS || (usados > 0 && sb.length() + item.length() > LIMITE_RESUMO)) break;
            if (usados++ > 0) sb.append("; ");
            sb.append(item.length() > LIMITE_RESUMO ? item.substring(0, LIMITE_RESUMO) + "…" : item);
        }
        if (usados < registros.size()) sb.append("; e mais ").append(registros.size() - usados).append(" registro(s)");
        return sb.toString();
    }

    /** "campo: valor, ..." do JSON enviado pela tela, com os mesmos sigilos. Vazio se nao der para ler. */
    static String resumirCorpo(ObjectMapper mapper, byte[] corpo) {
        try {
            JsonNode raiz = mapper.readTree(corpo);
            if (raiz == null) return "";
            if (raiz.isArray()) return raiz.size() + " item(ns)" + (raiz.size() > 0 && raiz.get(0).isObject()
                    ? "; primeiro: " + resumirObjeto(raiz.get(0), 0) : "");
            return raiz.isObject() ? resumirObjeto(raiz, 0) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String resumirObjeto(JsonNode objeto, int nivel) {
        List<String> campos = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : objeto.properties()) {
            String nome = limpar(e.getKey());
            JsonNode v = e.getValue();
            if (v.isNull() || (v.isTextual() && v.asText().isBlank())) continue;
            if (sigiloso(nome)) campos.add(nome + ": informado");
            else if (v.isArray()) campos.add(nome + ": " + v.size() + " item(ns)");
            else if (v.isObject()) {
                if (nivel < 1) campos.add(nome + " {" + resumirObjeto(v, nivel + 1) + "}");
            } else campos.add(nome + ": " + exibir(v.isBoolean() ? (v.asBoolean() ? "sim" : "não") : limpar(v.asText())));
        }
        String resumo = String.join(", ", campos);
        return resumo.length() <= LIMITE_RESUMO ? resumo : resumo.substring(0, LIMITE_RESUMO) + "…";
    }

    /** O texto do chat fica só no chat: o log guarda quem enviou, para quem e quando. */
    private static boolean conversa(String entidade, String campo) {
        return "ChatMensagem".equals(entidade) && "mensagem".equals(campo);
    }

    static boolean sigiloso(String campo) {
        String c = Normalizer.normalize(campo, Normalizer.Form.NFD).replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        return PESSOAIS_EXATOS.contains(c) || SEGREDOS.stream().anyMatch(c::contains)
                || PESSOAIS.stream().anyMatch(c::contains);
    }

    private static String exibir(String valor) {
        if (valor.isEmpty()) return "(vazio)";
        return valor.length() <= LIMITE_TEXTO ? valor : "(texto, " + valor.length() + " caracteres)";
    }

    /** "|" separa os campos da linha do log e nao pode aparecer dentro de um valor. */
    private static String limpar(String valor) {
        return valor.replace('|', '/').replaceAll("\\s+", " ").trim();
    }

    private static String texto(Object valor) {
        if (valor == null) return "";
        if (valor instanceof Boolean b) return b ? "sim" : "não";
        if (valor instanceof BigDecimal d) return d.stripTrailingZeros().toPlainString();
        if (valor instanceof CharSequence || valor instanceof Number || valor instanceof Enum<?>
                || valor instanceof Temporal || valor instanceof Character) return limpar(valor.toString());
        if (valor instanceof java.util.Date) return valor.toString();
        if (valor instanceof byte[] b) return b.length + " bytes";
        // Associacao: basta o id. Nunca inicializa proxy (consultaria o banco no meio do flush).
        if (valor instanceof HibernateProxy proxy) {
            return "#" + proxy.getHibernateLazyInitializer().getIdentifier();
        }
        Object id = invocar(valor, "getId" + valor.getClass().getSimpleName());
        if (id == null) id = invocar(valor, "getId");
        return id != null ? "#" + id : "(" + valor.getClass().getSimpleName() + ")";
    }

    private static String rotulo(Object entity) {
        if (!Hibernate.isInitialized(entity)) return "";
        for (String nome : ROTULOS) {
            if (invocar(entity, nome) instanceof String s && !s.isBlank()) {
                return s.length() <= LIMITE_TEXTO ? s : s.substring(0, LIMITE_TEXTO);
            }
        }
        return "";
    }

    // Sem diferenciar maiusculas: o Lombok gera getIdsetorcenso para a classe SetorCenso.
    private static Object invocar(Object alvo, String metodo) {
        for (Method m : alvo.getClass().getMethods()) {
            if (m.getParameterCount() == 0 && m.getName().equalsIgnoreCase(metodo)) {
                try {
                    return m.invoke(alvo);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }
}
