package br.com.iv.security;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Quem entra em cada sala do chat. Mesma regra da tela (chatService.js: getChatUserGroup e
 * canAccessChatRoom); aqui ela vale de verdade, na leitura, no envio e no tempo real.
 */
public final class ChatSalas {
    public static final String GERAL = "geral";
    private static final List<String> SALAS =
            List.of(GERAL, "administrativo", "enfermagem", "farmacia", "faturamento", "medico", "nir");
    private static final List<String> ACESSO_A_TODAS = List.of("kadm", "ksubadm", "subadm", "kconsultorio_admin",
            "pservidores", "pcadusuarios", "pconfiguracoes");

    private ChatSalas() { }

    public static boolean podeAcessar(AuthenticatedUser user, String sala) {
        String s = sala == null || sala.isBlank() ? GERAL : sala.trim();
        if (GERAL.equals(s)) return true;
        if (user == null) return false;
        String grupo = grupoDoCargo(user.cargo());
        return "administrativo".equals(grupo) || grupo.equals(s) || user.hasAnyPermission(ACESSO_A_TODAS);
    }

    public static Set<String> permitidas(AuthenticatedUser user) {
        return SALAS.stream().filter(sala -> podeAcessar(user, sala)).collect(Collectors.toUnmodifiableSet());
    }

    static String grupoDoCargo(String cargo) {
        String c = cargo == null ? "" : Normalizer.normalize(cargo, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        if (contem(c, "fatur", "conta", "glosa", "auditor")) return "faturamento";
        if (contem(c, "administr", "recepc", "secret", "atendente", "cadastro", "marcacao")) return "administrativo";
        if (contem(c, "enferm")) return "enfermagem";
        if (contem(c, "medic", "crm")) return "medico";
        if (contem(c, "farm")) return "farmacia";
        if (contem(c, "nir", "regulacao")) return "nir";
        return GERAL;
    }

    private static boolean contem(String cargo, String... partes) {
        for (String parte : partes) if (cargo.contains(parte)) return true;
        return false;
    }
}
