package br.com.iv.protocolo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Execucoes de protocolos em fluxograma (V245). SQL nativo de proposito: sem @Entity, a
 * validacao de schema do Hibernate nao depende desta tabela para o sistema subir.
 * Encerrada a execucao, ela nao muda mais: refazer gera uma execucao nova.
 */
@ApplicationScoped
public class ProtocoloExecucaoService {

    static final Set<String> STATUS_FINAIS = Set.of("CONCLUIDO", "CRITERIO_MEDICO", "SAIDA");
    static final int PASSOS_MAX_BYTES = 200_000;
    static final int TEXTO_MAX = 20_000;

    @Inject
    EntityManager em;

    @Inject
    ObjectMapper mapper;

    @ConfigProperty(name = "ghbam.protocolos.gravar", defaultValue = "false")
    boolean gravacaoAtiva;

    @Inject
    br.com.iv.service.LogService logService;

    private static final java.time.format.DateTimeFormatter HORA = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * Log do sistema: qual protocolo, qual passo e para qual paciente. Quem fez (nome/matricula)
     * o LogService anexa da sessao; o nome e o prontuario do paciente saem do idpaciente
     * (AuditPacienteResolver). Falha no log nunca derruba o registro clinico.
     */
    void registrarLog(String unidade, String titulo, String versao, String idpaciente, String bam, String papel, String texto) {
        try {
            br.com.iv.dto.LogDto dto = new br.com.iv.dto.LogDto();
            dto.setData(java.time.LocalDate.now());
            dto.setHora(java.time.LocalTime.now().format(HORA));
            dto.setEvento(limitar("PROTOCOLO: " + titulo + (versao == null ? "" : " (v" + versao + ")") + " — " + texto
                    + (bam == null || bam.isBlank() ? "" : " | BAM " + bam)
                    + (papel == null ? "" : " | funcao=" + papel), 900));
            dto.setUnidade(unidade == null ? null : unidade.length() > 20 ? unidade.substring(0, 20) : unidade);
            if (idpaciente != null && !idpaciente.isBlank()) {
                dto.setPacienteTipo(br.com.iv.security.AuditPacienteResolver.TIPO_ID_PACIENTE);
                dto.setPacienteValor(idpaciente);
            }
            logService.salvarLogAsync(dto);
        } catch (Exception e) {
            // o log nunca impede a gravacao do protocolo
        }
    }

    public boolean gravacaoAtiva() {
        return gravacaoAtiva;
    }

    /**
     * Trava de governanca (02/12/2026): so protocolo cuja decisao mais recente da Comissao,
     * para aquela versao exata, e APROVADO pode abrir registro no paciente. Rascunho fica
     * so em consulta. Desligavel por ghbam.protocolos.gravar-somente-aprovados=false.
     */
    @ConfigProperty(name = "ghbam.protocolos.gravar-somente-aprovados", defaultValue = "true")
    boolean somenteAprovados;

    public boolean podeRegistrar(String protocoloId, String versao) {
        if (!somenteAprovados) return true;
        List<?> d = em.createNativeQuery(
                "SELECT decisao FROM protocolo_fluxo_aprovacao WHERE protocolo_id = :p AND protocolo_versao = :v "
                        + "ORDER BY decidido_em DESC, id DESC LIMIT 1")
                .setParameter("p", protocoloId)
                .setParameter("v", versao)
                .getResultList();
        return !d.isEmpty() && "APROVADO".equalsIgnoreCase(String.valueOf(d.get(0)));
    }

    /** "CRM 1234" ou "COREN 5678" do usuario autenticado; null se nao houver. */
    static String registroProfissional(br.com.iv.security.AuthenticatedUser user) {
        if (user == null) return null;
        String crm = limitar(user.crm(), 40);
        if (crm != null) return "CRM " + crm;
        String coren = limitar(user.corem(), 40);
        return coren != null ? "COREN " + coren : null;
    }

    static String limitar(String valor, int max) {
        if (valor == null) return null;
        String v = valor.trim();
        if (v.isEmpty()) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    /** Passos chegam como JSON; so aceita lista e com tamanho limitado. */
    String passosValidos(Object passos) {
        String json;
        JsonNode no;
        try {
            json = mapper.writeValueAsString(passos == null ? List.of() : passos);
            no = mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("Percurso inválido.");
        }
        if (!no.isArray()) throw new IllegalArgumentException("Percurso inválido.");
        if (json.length() > PASSOS_MAX_BYTES) throw new IllegalArgumentException("Percurso grande demais.");
        return json;
    }

    static String statusValido(String status, String justificativa) {
        String s = status == null || status.isBlank() ? "EM_ANDAMENTO" : status.trim().toUpperCase();
        if (!"EM_ANDAMENTO".equals(s) && !STATUS_FINAIS.contains(s)) {
            throw new IllegalArgumentException("Status inválido.");
        }
        if (("CRITERIO_MEDICO".equals(s) || "SAIDA".equals(s)) && limitar(justificativa, TEXTO_MAX) == null) {
            throw new IllegalArgumentException("Justificativa obrigatória para sair do protocolo.");
        }
        return s;
    }

    @Transactional
    public long iniciar(String protocoloId, String versao, String titulo, String idpaciente, String bam,
                        String unidade, String matricula, String profissional, String registro) {
        Number id = (Number) em.createNativeQuery(
                "INSERT INTO protocolo_fluxo_execucao (protocolo_id, protocolo_versao, protocolo_titulo, idpaciente, bam, unidade, matricula, profissional, registro) "
                        + "VALUES (:p, :v, :t, :pac, CAST(:bam AS VARCHAR), :u, :m, CAST(:prof AS VARCHAR), CAST(:reg AS VARCHAR)) RETURNING id")
                .setParameter("reg", limitar(registro, 60))
                .setParameter("p", limitar(protocoloId, 80))
                .setParameter("v", limitar(versao, 20))
                .setParameter("t", limitar(titulo, 200))
                .setParameter("pac", limitar(idpaciente, 40))
                .setParameter("bam", limitar(bam, 40))
                .setParameter("u", unidade)
                .setParameter("m", matricula)
                .setParameter("prof", limitar(profissional, 200))
                .getSingleResult();
        registrarLog(unidade, limitar(titulo, 200), limitar(versao, 20), limitar(idpaciente, 40), limitar(bam, 40), null,
                "iniciou o protocolo (registro " + id.longValue() + ")");
        return id.longValue();
    }

    /** Quem esta gravando, sempre da sessao (nunca do cliente). papel: MEDICO | ENFERMAGEM | OUTRO. */
    public record Autor(String matricula, String nome, String registro, String papel, boolean medico) {}

    private static String txt(JsonNode n, String campo) {
        JsonNode v = n == null ? null : n.get(campo);
        return v == null || v.isNull() ? "" : v.asText("");
    }

    /** Mesmo passo = mesmo no, mesma resposta e mesmo horario. */
    private static boolean mesmoPasso(JsonNode a, JsonNode b) {
        return txt(a, "noId").equals(txt(b, "noId")) && txt(a, "resposta").equals(txt(b, "resposta"))
                && txt(a, "em").equals(txt(b, "em"));
    }

    /**
     * Junta o percurso gravado com o enviado. Passos ja gravados mantem o autor do servidor; so
     * quem gravou um passo pode desfaze-lo. Passos novos ganham autor/funcao/registro da sessao.
     * Passo de decisao medica (exigeMedico) vindo de quem nao e medico e recusado.
     * Limite conhecido: o catalogo mora no frontend, entao "exigeMedico" e declarado pelo cliente;
     * o carimbo de funcao em cada passo deixa qualquer burla rastreavel.
     */
    /** Percurso mesclado + texto dos passos novos ("Titulo: resposta"), para o log. */
    record Mescla(String json, List<String> novos) {}

    Mescla mesclarPassos(String gravadoJson, String donoExecucao, String enviadoJson, Autor autor) {
        try {
            JsonNode gravado = mapper.readTree(gravadoJson == null || gravadoJson.isBlank() ? "[]" : gravadoJson);
            JsonNode enviado = mapper.readTree(enviadoJson);
            if (!gravado.isArray()) gravado = mapper.createArrayNode();
            int comum = 0;
            while (comum < gravado.size() && comum < enviado.size() && mesmoPasso(gravado.get(comum), enviado.get(comum))) comum++;
            for (int i = comum; i < gravado.size(); i++) {
                String dono = txt(gravado.get(i), "matricula");
                if (dono.isEmpty()) dono = donoExecucao == null ? "" : donoExecucao;
                if (!dono.equals(autor.matricula())) {
                    throw new IllegalStateException("Não é possível desfazer passo registrado por outro profissional.");
                }
            }
            com.fasterxml.jackson.databind.node.ArrayNode saida = mapper.createArrayNode();
            List<String> novos = new ArrayList<>();
            for (int i = 0; i < comum; i++) saida.add(gravado.get(i));
            String agora = java.time.LocalDateTime.now().withNano(0).toString();
            String por = (autor.nome() == null ? "" : autor.nome().trim())
                    + (autor.registro() != null ? " (" + autor.registro() + ")" : "");
            for (int i = comum; i < enviado.size(); i++) {
                JsonNode p = enviado.get(i);
                if (!p.isObject()) throw new IllegalArgumentException("Percurso inválido.");
                if (p.path("exigeMedico").asBoolean(false) && !autor.medico()) {
                    throw new SecurityException("Este passo é decisão médica e só pode ser registrado por médico.");
                }
                com.fasterxml.jackson.databind.node.ObjectNode n = ((com.fasterxml.jackson.databind.node.ObjectNode) p).deepCopy();
                n.put("matricula", autor.matricula());
                String porLimitado = limitar(por, 200);
                n.put("por", porLimitado == null ? autor.matricula() : porLimitado);
                n.put("papel", autor.papel());
                n.put("registradoEm", agora);
                saida.add(n);
                novos.add(limitar(txt(n, "titulo"), 150) + ": " + limitar(txt(n, "resposta"), 200));
            }
            String json = mapper.writeValueAsString(saida);
            if (json.length() > PASSOS_MAX_BYTES) throw new IllegalArgumentException("Percurso grande demais.");
            return new Mescla(json, novos);
        } catch (IllegalStateException | IllegalArgumentException | SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Percurso inválido.");
        }
    }

    /**
     * Atualiza o percurso enquanto a execucao estiver em andamento, na mesma unidade. Qualquer
     * profissional com acesso continua (enfermagem abre, medico assume); cada passo guarda quem fez.
     * Desfecho medico e "conduta a criterio medico" so por medico. Retorna false se nada mudou.
     */
    @Transactional
    public boolean atualizar(long id, Autor autor, String unidade, Object passos, String status,
                             String desfecho, String justificativa, String resumo, boolean desfechoExigeMedico) {
        String novoStatus = statusValido(status, justificativa);
        if (!autor.medico() && ("CRITERIO_MEDICO".equals(novoStatus) || ("CONCLUIDO".equals(novoStatus) && desfechoExigeMedico))) {
            throw new SecurityException("Desfecho e conduta a critério médico só podem ser registrados por médico.");
        }
        @SuppressWarnings("unchecked")
        List<Object[]> atual = em.createNativeQuery(
                "SELECT CAST(passos AS TEXT), matricula, protocolo_titulo, protocolo_versao, idpaciente, bam FROM protocolo_fluxo_execucao "
                        + "WHERE id = :id AND unidade = :u AND status = 'EM_ANDAMENTO' FOR UPDATE")
                .setParameter("id", id)
                .setParameter("u", unidade)
                .getResultList();
        if (atual.isEmpty()) return false;
        Object[] linha = atual.get(0);
        Mescla mescla = mesclarPassos((String) linha[0], (String) linha[1], passosValidos(passos), autor);
        String mesclado = mescla.json();
        String encerramento = STATUS_FINAIS.contains(novoStatus) ? "LOCALTIMESTAMP" : "NULL";
        int linhas = em.createNativeQuery(
                "UPDATE protocolo_fluxo_execucao SET passos = CAST(:passos AS jsonb), status = :s, desfecho = CAST(:d AS VARCHAR), "
                        + "justificativa = CAST(:j AS TEXT), resumo = CAST(:r AS TEXT), atualizado_em = LOCALTIMESTAMP, "
                        + "encerrado_em = " + encerramento + " "
                        + "WHERE id = :id AND unidade = :u AND status = 'EM_ANDAMENTO'")
                .setParameter("passos", mesclado)
                .setParameter("s", novoStatus)
                .setParameter("d", limitar(desfecho, 300))
                .setParameter("j", limitar(justificativa, TEXTO_MAX))
                .setParameter("r", limitar(resumo, TEXTO_MAX))
                .setParameter("id", id)
                .setParameter("u", unidade)
                .executeUpdate();
        if (linhas > 0) {
            String titulo = linha[2] == null ? "" : String.valueOf(linha[2]);
            String versao = linha[3] == null ? null : String.valueOf(linha[3]);
            String pac = linha[4] == null ? null : String.valueOf(linha[4]);
            String bam = linha[5] == null ? null : String.valueOf(linha[5]);
            for (String passo : mescla.novos()) {
                registrarLog(unidade, titulo, versao, pac, bam, autor.papel(), "passo " + passo);
            }
            if (STATUS_FINAIS.contains(novoStatus)) {
                String fim = switch (novoStatus) {
                    case "CONCLUIDO" -> "concluiu com desfecho: " + (limitar(desfecho, 300) == null ? "-" : limitar(desfecho, 300));
                    case "CRITERIO_MEDICO" -> "encerrou a critério médico: " + limitar(justificativa, 300);
                    default -> "saiu do protocolo: " + limitar(justificativa, 300);
                };
                registrarLog(unidade, titulo, versao, pac, bam, autor.papel(), fim + " (registro " + id + ")");
            }
        }
        return linhas > 0;
    }

    /**
     * Hora como esta gravada na coluna (timestamp sem fuso, hora local). Com jdbc.timezone=UTC o
     * driver entrega esse valor como se fosse UTC; ler em UTC devolve a mesma hora do banco, sem
     * depender do fuso da maquina.
     */
    private static Object horaGravada(Object valor) {
        if (valor instanceof Timestamp t) {
            return t.toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDateTime().toString();
        }
        if (valor instanceof java.time.LocalDateTime ldt) {
            // Hibernate ja converteu "UTC" para o fuso da JVM: desfaz para voltar a hora gravada.
            return ldt.atZone(java.time.ZoneId.systemDefault()).withZoneSameInstant(java.time.ZoneOffset.UTC)
                    .toLocalDateTime().toString();
        }
        return valor;
    }

    /** Execucoes do paciente (ou do BAM) na unidade da sessao, mais recentes primeiro. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listar(String idpaciente, String bam, String unidade) {
        String pac = limitar(idpaciente, 40);
        String b = limitar(bam, 40);
        if (pac == null && b == null) return List.of();
        String filtro = pac != null ? "idpaciente = :chave" : "bam = :chave";
        Query q = em.createNativeQuery(
                "SELECT id, protocolo_id, protocolo_versao, protocolo_titulo, idpaciente, bam, profissional, status, "
                        + "desfecho, justificativa, resumo, iniciado_em, encerrado_em, registro, "
                        + "CASE WHEN status = 'EM_ANDAMENTO' THEN CAST(passos AS TEXT) END FROM protocolo_fluxo_execucao "
                        + "WHERE unidade = :u AND " + filtro + " ORDER BY iniciado_em DESC LIMIT 50")
                .setParameter("u", unidade)
                .setParameter("chave", pac != null ? pac : b);
        List<Map<String, Object>> saida = new ArrayList<>();
        for (Object[] l : (List<Object[]>) q.getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) l[0]).longValue());
            m.put("protocoloId", l[1]);
            m.put("versao", l[2]);
            m.put("titulo", l[3]);
            m.put("idpaciente", l[4]);
            m.put("bam", l[5]);
            m.put("profissional", l[6]);
            m.put("status", l[7]);
            m.put("desfecho", l[8]);
            m.put("justificativa", l[9]);
            m.put("resumo", l[10]);
            m.put("iniciadoEm", horaGravada(l[11]));
            m.put("encerradoEm", horaGravada(l[12]));
            m.put("registro", l[13]);
            // Percurso so das em andamento: a tela continua de onde parou (enfermagem -> medico).
            if (l[14] != null) {
                try {
                    m.put("passos", mapper.readTree(String.valueOf(l[14])));
                } catch (Exception e) {
                    m.put("passos", List.of());
                }
            }
            saida.add(m);
        }
        return saida;
    }
}
