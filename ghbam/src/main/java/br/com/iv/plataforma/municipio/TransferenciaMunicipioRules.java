package br.com.iv.plataforma.municipio;

import java.util.List;

/** Regras puras da transferencia de paciente entre bancos municipais (sem banco, testaveis). */
final class TransferenciaMunicipioRules {

    static final int LIMITE_ANAMNESE = 8000;
    static final int LIMITE_TEXTO = 6500;
    private static final String AVISO_CORTE = "\n(lista cortada: consulte o BAM de origem)";

    private TransferenciaMunicipioRules() {
    }

    /** Identifica no destino o BAM criado a partir de um BAM de origem: repetir o pedido nao duplica. */
    static String controle(String codibgeOrigem, int idbamOrigem) {
        return "TRM" + codibgeOrigem + "-" + idbamOrigem;
    }

    /**
     * A fila do medico so mostra avaliado=1 em setor com triagem e avaliado=0 em setor sem triagem.
     * Quem nao foi triado na origem passa pela triagem do destino quando o setor exige.
     */
    static int avaliadoNoDestino(boolean setorComTriagem, int avaliadoNaOrigem) {
        return setorComTriagem && avaliadoNaOrigem == 1 ? 1 : 0;
    }

    static String limitar(String valor, int max) {
        if (valor == null) {
            return "";
        }
        return valor.length() > max ? valor.substring(0, max) : valor;
    }

    /** Texto que o medico de destino le: de onde veio, a anamnese e o que ficou pendente na origem. */
    static String anamneseDestino(String cabecalho, String texto, List<String> pendentes) {
        StringBuilder sb = new StringBuilder(limitar(cabecalho, 600)).append("\n\n")
                .append(limitar(texto, LIMITE_TEXTO).trim());
        if (pendentes != null && !pendentes.isEmpty()) {
            sb.append("\n\nPENDENTE NA ORIGEM (não veio como pedido; prescreva de novo se necessário):");
            for (String p : pendentes) {
                String linha = "\n- " + p.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
                if (sb.length() + linha.length() + AVISO_CORTE.length() > LIMITE_ANAMNESE) {
                    sb.append(AVISO_CORTE);
                    break;
                }
                sb.append(linha);
            }
        }
        return limitar(sb.toString(), LIMITE_ANAMNESE);
    }
}
