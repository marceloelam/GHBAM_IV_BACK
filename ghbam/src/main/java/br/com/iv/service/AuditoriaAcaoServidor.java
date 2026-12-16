package br.com.iv.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuditPacienteResolver;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Efeitos que o servidor faz sozinho dentro de uma acao do usuario (ex.: gerar o pedido do setor ao salvar a
 * prescricao estruturada). O AuditRequestFilter ja registra a requisicao; isto registra a consequencia, no
 * mesmo formato AUDITORIA_LGPD da auditoria clinica do frontend. O LogService anexa o usuario da requisicao.
 */
@ApplicationScoped
public class AuditoriaAcaoServidor {

    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm");

    @Inject
    LogService logService;

    public void registrar(String acao, String modulo, String recurso, int idbam, Object iddocumento, String detalhes, String unidade) {
        try {
            LogDto dto = new LogDto();
            dto.setData(LocalDate.now());
            dto.setHora(LocalTime.now().format(HORA));
            dto.setEvento(String.join(" ",
                    "AUDITORIA_LGPD", "tipo=CLINICO", "acao=" + acao, "modulo=" + modulo, "recurso=" + recurso,
                    "resultado=SUCESSO", "origem=SERVIDOR",
                    idbam > 0 ? "idbam=" + idbam : "",
                    iddocumento != null ? "iddocumento=" + iddocumento : "",
                    detalhes == null || detalhes.isBlank() ? "" : "detalhes=" + limitar(detalhes, 320)).trim().replaceAll("\\s+", " "));
            dto.setUnidade(unidade == null ? null : limitar(unidade, 20));
            if (idbam > 0) {
                dto.setPacienteTipo(AuditPacienteResolver.TIPO_BAM);
                dto.setPacienteValor(String.valueOf(idbam));
            }
            logService.salvarLogAsync(dto);
        } catch (RuntimeException e) {
            // Falha de log nao pode desfazer a acao clinica ja feita.
        }
    }

    /**
     * Alteracao do cadastro do paciente (recepcao de qualquer unidade pode editar). Grava so os NOMES dos
     * campos alterados, nunca os valores (LGPD), e a unidade da sessao de quem alterou.
     */
    public void registrarCadastroPaciente(int idpaciente, java.util.List<String> campos, String unidade) {
        if (idpaciente <= 0 || campos == null || campos.isEmpty()) return;
        try {
            LogDto dto = new LogDto();
            dto.setData(LocalDate.now());
            dto.setHora(LocalTime.now().format(HORA));
            dto.setEvento(limitar(String.join(" ",
                    "AUDITORIA_LGPD", "tipo=CADASTRO", "acao=ALTERAR_CADASTRO_PACIENTE", "modulo=RECEPCAO",
                    "recurso=pacientes", "resultado=SUCESSO", "origem=SERVIDOR", "idpaciente=" + idpaciente,
                    "unidade_alteracao=" + (unidade == null || unidade.isBlank() ? "-" : unidade.trim()),
                    "campos=" + String.join(",", campos)), 600));
            dto.setUnidade(unidade == null ? null : limitar(unidade, 20));
            dto.setPacienteTipo(AuditPacienteResolver.TIPO_ID_PACIENTE);
            dto.setPacienteValor(String.valueOf(idpaciente));
            logService.salvarLogAsync(dto);
        } catch (RuntimeException e) {
            // Falha de log nao pode desfazer a alteracao do cadastro.
        }
    }

    // ---- Auditoria do cadastro de usuarios (servidores): QUEM fez, PARA QUEM e O QUE mudou ----

    // Valor destes campos nunca vai para o log: so se informa que mudaram.
    private static final java.util.Set<String> CAMPOS_SENSIVEIS = java.util.Set.of(
            "pwd", "senha", "certificadoPfxBase64", "certificadoPfxSenha", "certificadoTitular",
            "certificadoEmissor", "certificadoValidade", "biometria", "fir", "biometriaSourceafis", "foto");
    private static final java.util.Set<String> CAMPOS_TECNICOS = java.util.Set.of("idservidor", "tokenFacial");

    @Inject
    com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Inject
    br.com.iv.security.SecurityPermissionService securityPermissionService;

    /** Retrato do cadastro ANTES da alteracao, para comparar depois. Nunca lanca excecao. */
    public java.util.Map<String, Object> instantaneoServidor(br.com.iv.entity.Servidor servidor) {
        try {
            if (servidor == null) return java.util.Map.of();
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> mapa = objectMapper.convertValue(servidor, java.util.Map.class);
            return new java.util.LinkedHashMap<>(mapa);
        } catch (RuntimeException e) {
            return java.util.Map.of();
        }
    }

    /** "campo: antes -> depois"; campos sensiveis aparecem so como "alterado". */
    public String diferencasServidor(java.util.Map<String, Object> antes, java.util.Map<String, Object> depois,
            boolean senhaRedefinida) {
        StringBuilder sb = new StringBuilder();
        if (antes != null && depois != null) {
            for (java.util.Map.Entry<String, Object> e : depois.entrySet()) {
                String campo = e.getKey();
                if (CAMPOS_TECNICOS.contains(campo)) continue;
                String a = textoDoCampo(antes.get(campo));
                String d = textoDoCampo(e.getValue());
                if (a.equals(d)) continue;
                // vazio -> false nao e mudanca real (padrao de campo booleano nunca preenchido)
                if (a.isEmpty() && d.equals("false")) continue;
                if (sb.length() > 0) sb.append("; ");
                if (CAMPOS_SENSIVEIS.contains(campo)) {
                    sb.append(campo).append(": alterado");
                } else {
                    sb.append(campo).append(": ").append(a.isEmpty() ? "(vazio)" : limitar(a, 60))
                      .append(" -> ").append(d.isEmpty() ? "(vazio)" : limitar(d, 60));
                }
            }
        }
        if (senhaRedefinida) {
            if (sb.length() > 0) sb.append("; ");
            sb.append("senha: redefinida");
        }
        return sb.length() == 0 ? "nenhum campo diferente do cadastro anterior" : sb.toString();
    }

    /**
     * Uma linha no log com autor (usuario autenticado), alvo (nome, matricula e id do usuario afetado) e o que foi feito.
     * O LogService ja anexa o autor da requisicao; aqui ele tambem vai explicito para o texto nao depender disso.
     */
    public void registrarUsuario(jakarta.ws.rs.container.ContainerRequestContext contexto, String acao,
            br.com.iv.entity.Servidor alvo, String detalhes) {
        try {
            br.com.iv.security.AuthenticatedUser ator = contexto == null ? null
                    : (br.com.iv.security.AuthenticatedUser) contexto.getProperty("ghbam.user");
            if (ator == null && contexto != null) ator = securityPermissionService.resolve(contexto);
            String nomeAtor = ator == null || ator.nome() == null || ator.nome().isBlank() ? "nao identificado" : ator.nome().trim();
            String matriculaAtor = ator == null || ator.matricula() == null ? "" : ator.matricula().trim();
            // Mesmo formato da auditoria clinica (AUDITORIA_LGPD): a tela de logs agrupa por "usuario=" (quem fez)
            // e classifica como alteracao; "alvo=" e o usuario afetado.
            StringBuilder sb = new StringBuilder("AUDITORIA_LGPD | tipo=CADASTRO | acao=").append(acao)
                    .append(" | modulo=USUARIOS | recurso=servidor | resultado=SUCESSO");
            sb.append(" | usuario=").append(limitar(nomeAtor, 80)).append(" | matricula=").append(matriculaAtor);
            sb.append(" | alvo=").append(alvo == null || alvo.getNome() == null ? "?" : limitar(alvo.getNome(), 80));
            sb.append(" (matricula ").append(alvo == null ? "?" : String.valueOf(alvo.getMatricula()));
            if (alvo != null) sb.append(", id ").append(alvo.getIdservidor());
            sb.append(")");
            if (detalhes != null && !detalhes.isBlank()) sb.append(" | detalhes=").append(limitar(detalhes, 1700));

            LogDto dto = new LogDto();
            dto.setData(LocalDate.now());
            dto.setHora(LocalTime.now().format(HORA));
            dto.setEvento(limitar(sb.toString(), 2400));
            String unidade = contexto == null ? "" : securityPermissionService.unidadeDaSessao(contexto);
            if ((unidade == null || unidade.isBlank()) && ator != null && ator.unidade() != null) unidade = ator.unidade();
            if (unidade != null && !unidade.isBlank()) dto.setUnidade(limitar(unidade, 20));
            logService.salvarLogAsync(dto);
        } catch (RuntimeException e) {
            // Falha de log nao pode desfazer a acao ja feita.
        }
    }

    private static String textoDoCampo(Object o) {
        // "|" separa os campos do log: nao pode aparecer dentro de um valor.
        return o == null ? "" : String.valueOf(o).replace('|', '/').trim();
    }

    private static String limitar(String valor, int max) {
        String v = valor == null ? "" : valor.replaceAll("[\\r\\n]+", " ").trim();
        return v.length() > max ? v.substring(0, max) : v;
    }
}
