package br.com.iv.ccih;

import java.time.LocalDate;
import java.util.Set;

/**
 * Triagem eletronica de IRAS: o sistema sugere casos suspeitos para a CCIH avaliar, cruzando febre,
 * cultura pedida e antimicrobiano novo a partir do D3 da internacao (criterio temporal da ANVISA) com
 * dispositivo invasivo em uso ha mais de 2 dias. So sugere; quem notifica e a CCIH.
 */
final class CcihTriagemRules {

    private CcihTriagemRules() {
    }

    /** Febre pelo criterio da ANVISA para IRAS. */
    static final double FEBRE = 38.0;
    /** Janela dos gatilhos: ultimas 72 horas. */
    static final int JANELA_HORAS = 72;
    /** Dispositivo conta a partir do 3o dia de uso (mais de 2 dias, D1 = insercao). */
    static final int DIAS_DISPOSITIVO = 3;

    static final String ALTA = "ALTA";
    static final String MEDIA = "MEDIA";

    /** Evento a partir do D3 da internacao (D1 = dia da admissao). */
    static boolean aPartirDoD3(LocalDate admissao, LocalDate evento) {
        return admissao == null || evento == null || !evento.isBefore(admissao.plusDays(2));
    }

    /**
     * ALTA: febre, cultura e antimicrobiano novo juntos, ou dois deles com dispositivo. MEDIA: dois deles,
     * ou antimicrobiano novo com dispositivo. Null: nao sugere.
     */
    static String nivel(boolean febre, boolean cultura, boolean atbNovo, boolean dispositivo) {
        int n = (febre ? 1 : 0) + (cultura ? 1 : 0) + (atbNovo ? 1 : 0);
        if (n == 3 || (n == 2 && dispositivo)) return ALTA;
        if (n == 2 || (atbNovo && dispositivo)) return MEDIA;
        return null;
    }

    /** Material da cultura pelo texto do pedido: SANGUE, URINA, RESPIRATORIO, OUTRA; null se nao e cultura. */
    static String tipoCultura(String pedido) {
        String p = CcihRules.normalizar(pedido);
        if (!p.contains("CULTURA")) return null;
        if (p.contains("HEMOCULT") || p.contains("SANGUE") || p.contains("PONTA DE CATETER")) return "SANGUE";
        if (p.contains("UROCULT") || p.contains("URINOCULT") || p.contains("URINA")) return "URINA";
        if (p.contains("TRAQUE") || p.contains("ASPIRADO") || p.contains("BRONCO") || p.contains("ESCARRO")
                || p.contains("RESPIRAT")) return "RESPIRATORIO";
        return "OUTRA";
    }

    /** Sitio provavel (codigo de CcihRules.SITIOS) pelo dispositivo com mais de 2 dias e pelo material da cultura. */
    static String sitio(Set<String> dispositivos, Set<String> culturas) {
        boolean cvc = dispositivos.contains("CVC") || dispositivos.contains("PICC");
        boolean svd = dispositivos.contains("SVD");
        boolean vm = dispositivos.contains("TOT") || dispositivos.contains("TQT");
        if (culturas.contains("SANGUE") && cvc) return "IPCSL";
        if (culturas.contains("URINA") && svd) return "ITU_AC";
        if (culturas.contains("RESPIRATORIO") && vm) return "PAV";
        if (culturas.contains("URINA")) return "ITU";
        if (culturas.contains("RESPIRATORIO")) return "PNEUMONIA";
        if (vm) return "PAV";
        if (cvc) return "IPCSC";
        if (svd) return "ITU_AC";
        return null;
    }
}
