package br.com.iv.ccih;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regras puras da notificacao mensal a ANVISA (NT GVIMS/GGTES/DIRE3/ANVISA 01/2026 e 02/2026):
 * reconhecer o antimicrobiano prioritario, a via, as gramas por apresentacao, a DDD e as
 * checagens de consistencia que a ANVISA considera erro de notificacao.
 */
public final class CcihDddRules {

    private CcihDddRules() {
    }

    /** Tipos de UTI do formulario de 2026 (UTI adulto separada por tipo). */
    public static final Map<String, String> TIPOS_UTI = new LinkedHashMap<>();
    static {
        TIPOS_UTI.put("UTI_ADULTO_GERAL", "UTI adulto geral");
        TIPOS_UTI.put("UTI_ADULTO_CIRURGICA", "UTI adulto cirurgica");
        TIPOS_UTI.put("UTI_ADULTO_CARDIOLOGICA", "UTI adulto cardiologica");
        TIPOS_UTI.put("UTI_PEDIATRICA", "UTI pediatrica");
        TIPOS_UTI.put("UTI_NEONATAL", "UTI neonatal");
    }

    public static boolean utiAdulto(String tipo) {
        return tipo != null && tipo.startsWith("UTI_ADULTO");
    }

    /** Sugestao do tipo pelo nome do setor (a CCIH confirma). Null quando nao parece UTI. */
    public static String sugerirTipo(String setor) {
        String s = CcihRules.normalizar(setor);
        boolean uti = s.matches(".*\\b(UTI|CTI|UCI|TERAPIA INTENSIVA)\\b.*");
        if (!uti) return null;
        if (s.contains("NEO")) return "UTI_NEONATAL";
        if (s.contains("PED") || s.contains("INFANT")) return "UTI_PEDIATRICA";
        if (s.contains("CARD") || s.contains("CORONAR")) return "UTI_ADULTO_CARDIOLOGICA";
        if (s.contains("CIRURG")) return "UTI_ADULTO_CIRURGICA";
        return "UTI_ADULTO_GERAL";
    }

    /** "O" (oral) ou "P" (parenteral), pela forma farmaceutica e pela via cadastradas. */
    public static String via(String formaFarmaceutica, String viaAdministracao) {
        String t = CcihRules.normalizar((formaFarmaceutica == null ? "" : formaFarmaceutica) + " "
                + (viaAdministracao == null ? "" : viaAdministracao));
        if (t.matches(".*\\b(ORAL|VO|COMPRIMIDO|COMP|CP|CAPSULA|CAPS|DRAGEA|XAROPE)\\b.*")) {
            return "O";
        }
        return "P";
    }

    /**
     * Codigo do antimicrobiano prioritario (ex.: MEROPENEM_P) pelo nome generico/principio ativo e
     * pela via. Null quando nao esta na lista da ANVISA (ex.: ceftazidima-avibactam).
     */
    public static String codigo(String nome, String via) {
        String n = CcihRules.normalizar(nome);
        if (n.isEmpty()) return null;
        String base = null;
        if (n.contains("AMPICILINA") && n.contains("SULBACTAM")) base = "AMPICILINA_SULBACTAM";
        else if (n.contains("ANFOTERICINA")) base = n.contains("LIPOSS") || n.contains("LIPOSOM") ? "ANFOTERICINA_B_LIPOSSOMAL" : "ANFOTERICINA_B";
        else if (n.contains("ANIDULAFUNGIN")) base = "ANIDULAFUNGINA";
        else if (n.contains("CASPOFUNGIN")) base = "CASPOFUNGINA";
        else if (n.contains("MICAFUNGIN")) base = "MICAFUNGINA";
        else if (n.contains("CEFEPIM")) base = "CEFEPIMA";
        else if (n.contains("CEFOTAXIM")) base = "CEFOTAXIMA";
        else if (n.contains("CEFTAZIDIM") && !n.contains("AVIBACTAM")) base = "CEFTAZIDIMA";
        else if (n.contains("CEFTRIAX")) base = "CEFTRIAXONA";
        else if (n.contains("CIPROFLOXAC")) base = "CIPROFLOXACINO";
        else if (n.contains("LEVOFLOXAC")) base = "LEVOFLOXACINO";
        else if (n.contains("MOXIFLOXAC")) base = "MOXIFLOXACINO";
        else if (n.contains("DAPTOMICIN")) base = "DAPTOMICINA";
        else if (n.contains("ERTAPENEM")) base = "ERTAPENEM";
        else if (n.contains("IMIPENEM")) base = "IMIPENEM";
        else if (n.contains("MEROPENEM")) base = "MEROPENEM";
        else if (n.contains("FLUCONAZOL")) base = "FLUCONAZOL";
        else if (n.contains("VORICONAZOL")) base = "VORICONAZOL";
        else if (n.contains("LINEZOLID")) base = "LINEZOLIDA";
        else if (n.contains("PIPERACILIN")) base = "PIPERACILINA_TAZOBACTAM";
        else if (n.contains("COLISTI") || n.matches(".*POLIMIXINA E\\b.*")) base = "POLIMIXINA_E";
        else if (n.contains("POLIMIXINA")) base = "POLIMIXINA_B";
        else if (n.contains("TEICOPLANIN")) base = "TEICOPLANINA";
        else if (n.contains("TIGECICLIN")) base = "TIGECICLINA";
        else if (n.contains("VANCOMICIN")) base = "VANCOMICINA";
        if (base == null) return null;
        return base + "_" + ("O".equals(via) ? "O" : "P");
    }

    // Primeiro numero com unidade; "500.000 UI" usa ponto de milhar; "4 g + 0,5 g" fica com o
    // primeiro (componente a que a DDD se refere). Seguido de "/ mL" = concentracao, sem volume.
    private static final Pattern DOSE = Pattern.compile(
            "(\\d{1,3}(?:\\.\\d{3})+|\\d+(?:[.,]\\d+)?)\\s*(MG|G|MUI|MU|UI)(?![A-Z])(\\s*/\\s*\\d*[.,]?\\d*\\s*ML)?");

    /**
     * Quantidade do antimicrobiano em UMA apresentacao (frasco, ampola, comprimido), na unidade da
     * DDD ("g" ou "MU"). Null quando o texto nao permite saber com seguranca (ex.: mg/mL).
     */
    public static BigDecimal quantidadePorApresentacao(String texto, String codigo, String unidadeDdd) {
        String t = CcihRules.normalizar(texto).replace("U.I.", "UI");
        Matcher m = DOSE.matcher(t);
        if (!m.find()) return null;
        if (m.group(3) != null) return null;
        String numero = m.group(1);
        String un = m.group(2);
        BigDecimal valor;
        try {
            valor = numero.matches("\\d{1,3}(\\.\\d{3})+") ? new BigDecimal(numero.replace(".", ""))
                    : new BigDecimal(numero.replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
        if (valor.signum() <= 0) return null;
        boolean emUi = un.equals("UI");
        boolean emMu = un.equals("MU") || un.equals("MUI");
        if ("MU".equalsIgnoreCase(unidadeDdd)) {
            // colistina: DDD em milhoes de unidades
            if (emMu) return valor;
            if (emUi) return valor.divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
            return null;
        }
        if (emUi || emMu) {
            // polimixina B: 10.000 UI = 1 mg
            if (codigo != null && codigo.startsWith("POLIMIXINA_B")) {
                BigDecimal ui = emMu ? valor.multiply(BigDecimal.valueOf(1_000_000)) : valor;
                return ui.divide(BigDecimal.valueOf(10_000_000), 6, RoundingMode.HALF_UP);
            }
            return null;
        }
        return un.equals("MG") ? valor.divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP) : valor;
    }

    /** DDD por 1.000 pacientes-dia = (quantidade / DDD) / pacientes-dia x 1000. Null sem paciente-dia. */
    public static BigDecimal dddPorMilPacientesDia(BigDecimal quantidade, BigDecimal ddd, long pacientesDia) {
        if (quantidade == null || ddd == null || ddd.signum() <= 0 || pacientesDia <= 0) return null;
        return quantidade.divide(ddd, 10, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(1000))
                .divide(BigDecimal.valueOf(pacientesDia), 2, RoundingMode.HALF_UP);
    }

    /** Taxa de utilizacao de dispositivo (%), uma casa. */
    public static Double taxaUtilizacao(long dispositivoDia, long pacientesDia) {
        if (pacientesDia <= 0) return null;
        return Math.round(dispositivoDia * 1000.0 / pacientesDia) / 10.0;
    }

    /**
     * Checagens que a NT 02/2026 trata como erro de notificacao: dispositivo-dia menor que o numero
     * de infeccoes; uma especie contada mais vezes que o numero de infeccoes; menos microrganismos
     * que infeccoes (IPCSL-CC e ITU-AC exigem laboratorio).
     */
    public static List<String> consistencia(String rotulo, long infeccoes, long dispositivoDia,
            Map<String, Long> microrganismos, boolean exigeMicrorganismo) {
        List<String> erros = new ArrayList<>();
        if (dispositivoDia < infeccoes) {
            erros.add(rotulo + ": " + infeccoes + " infeccao(oes) e so " + dispositivoDia
                    + " paciente(s) com dispositivo-dia. Revise antes de notificar.");
        }
        if (microrganismos != null) {
            microrganismos.forEach((micro, n) -> {
                if (n > infeccoes) {
                    erros.add(rotulo + ": " + micro + " contado " + n + " vez(es) para " + infeccoes
                            + " infeccao(oes). Notifique so a cepa mais resistente de cada infeccao.");
                }
            });
            long total = microrganismos.values().stream().mapToLong(Long::longValue).sum();
            if (exigeMicrorganismo && total < infeccoes) {
                erros.add(rotulo + ": " + infeccoes + " infeccao(oes) e so " + total
                        + " microrganismo(s) informado(s). Complete o microrganismo dos casos.");
            }
        }
        return erros;
    }
}
