package br.com.iv.security;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Classificacao de risco e privativa do enfermeiro na equipe de enfermagem
 * (Resolucao COFEN 661/2021); o medico tambem pode. Tecnico e auxiliar acolhem
 * e aferem sinais vitais, mas nao definem a prioridade do BAM.
 *
 * Regra (espelhada em triagem/classificacaoRiscoPermissao.js no frontend):
 * superusuario passa; CBO 2235xx (enfermeiro), 225xxx ou 2231xx (medico) passa;
 * outro CBO e barrado; sem CBO, barra so cargo de tecnico/auxiliar.
 * Requisicao sem usuario autenticado no contexto segue o comportamento legado.
 */
public final class ClassificacaoRiscoAutorizacao {

    public static final String MENSAGEM = "A classificacao de risco e privativa do enfermeiro ou do medico "
            + "(Resolucao COFEN 661/2021). Tecnicos e auxiliares podem acolher e aferir sinais vitais, "
            + "mas a prioridade deve ser definida por um enfermeiro.";

    private ClassificacaoRiscoAutorizacao() {
    }

    public static boolean cboPodeClassificar(String cbo) {
        String d = cbo == null ? "" : cbo.replaceAll("\\D", "");
        return d.startsWith("2235") || d.startsWith("225") || d.startsWith("2231");
    }

    public static boolean podeClassificar(AuthenticatedUser u) {
        if (u == null) {
            return true;
        }
        if (u.hasPermission("ksuperusuario") || u.hasPermission("superusuario")) {
            return true;
        }
        String cbo = u.cbo() == null ? "" : u.cbo().replaceAll("\\D", "");
        if (!cbo.isEmpty()) {
            return cboPodeClassificar(cbo);
        }
        String cargo = Normalizer.normalize(u.cargo() == null ? "" : u.cargo(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
        return !(cargo.contains("TECNIC") || cargo.contains("AUXILIAR"));
    }

    /** null quando autorizado; senao a resposta 403 pronta. */
    public static Response bloqueio(ContainerRequestContext context) {
        Object u = context == null ? null : context.getProperty("ghbam.user");
        if (!(u instanceof AuthenticatedUser usuario) || usuario.matricula() == null
                || usuario.matricula().isBlank()) {
            return null;
        }
        if (podeClassificar(usuario)) {
            return null;
        }
        return Response.status(Response.Status.FORBIDDEN)
                .type(MediaType.APPLICATION_JSON)
                .entity(Map.of("message", MENSAGEM, "codigo", "CLASSIFICACAO_RISCO_PRIVATIVA"))
                .build();
    }
}
