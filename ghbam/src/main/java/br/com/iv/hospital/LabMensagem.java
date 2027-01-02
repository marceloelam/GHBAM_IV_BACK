package br.com.iv.hospital;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Leitura das mensagens dos analisadores: HL7 v2 (ORU/OUL) e ASTM E1394. */
public final class LabMensagem {

    public record Resultado(String amostra, String exame, String valor, String unidade, String referencia, String sinal) {
    }

    private LabMensagem() {
    }

    public static List<Resultado> ler(String protocolo, String bruto) {
        return "HL7".equals(protocolo) ? hl7(bruto) : astm(bruto);
    }

    private static String campo(String[] campos, int i) {
        return i < campos.length ? campos[i].trim() : "";
    }

    private static String[] partes(String texto, String separador) {
        return texto.split(Pattern.quote(separador), -1);
    }

    private static List<String> linhas(String bruto) {
        // Tira os caracteres de quadro (VT, FS, STX, ETX, EOT, ENQ) que sobrem do transporte.
        List<String> saida = new ArrayList<>();
        for (String l : bruto.replaceAll("[\\x02\\x03\\x04\\x05\\x0B\\x17\\x1C]", "").split("[\\r\\n]+")) {
            if (!l.isBlank()) saida.add(l.strip());
        }
        return saida;
    }

    private static List<Resultado> hl7(String bruto) {
        List<String> linhas = linhas(bruto);
        if (linhas.isEmpty() || !linhas.get(0).startsWith("MSH") || linhas.get(0).length() < 8) {
            throw new IllegalArgumentException("Mensagem HL7 sem o segmento MSH.");
        }
        String sep = linhas.get(0).substring(3, 4);
        String comp = linhas.get(0).substring(4, 5);
        List<Resultado> saida = new ArrayList<>();
        String amostra = "";
        boolean doSpm = false;
        for (String linha : linhas) {
            String[] c = partes(linha, sep);
            switch (c[0]) {
                case "PID" -> {
                    amostra = "";
                    doSpm = false;
                }
                case "SPM" -> {
                    amostra = partes(partes(campo(c, 2), comp)[0], "&")[0];
                    doSpm = !amostra.isBlank();
                }
                case "OBR" -> {
                    // OBR-3 (numero do laboratorio) e, na falta, OBR-2; SPM anterior (OUL) prevalece.
                    if (doSpm) continue;
                    String doObr = partes(campo(c, 3), comp)[0];
                    if (doObr.isBlank()) doObr = partes(campo(c, 2), comp)[0];
                    if (!doObr.isBlank()) amostra = doObr;
                }
                case "OBX" -> {
                    String[] id = partes(campo(c, 3), comp);
                    String valor = partes(campo(c, 5), comp)[0].trim();
                    String tipo = campo(c, 2);
                    // ED/RP sao graficos e imagens embutidos (histogramas): nao sao resultado.
                    if (!id[0].isBlank() && !valor.isBlank() && !"ED".equals(tipo) && !"RP".equals(tipo)) {
                        saida.add(new Resultado(amostra, id[0], valor, partes(campo(c, 6), comp)[0], campo(c, 7), campo(c, 8)));
                    }
                }
                default -> { }
            }
        }
        return saida;
    }

    private static List<Resultado> astm(String bruto) {
        List<Resultado> saida = new ArrayList<>();
        String sep = "|";
        String comp = "^";
        String amostra = "";
        boolean cabecalho = false;
        for (String original : linhas(bruto)) {
            // Numero do quadro (0-7) antes do tipo do registro, quando o transporte nao o retirou.
            String linha = original.matches("^[0-7][HPOQRCML].*") ? original.substring(1) : original;
            if (linha.startsWith("H") && linha.length() > 4) {
                sep = linha.substring(1, 2);
                comp = linha.substring(3, 4).equals(sep) ? "^" : linha.substring(3, 4);
                cabecalho = true;
                continue;
            }
            String[] c = partes(linha, sep);
            if ("P".equals(c[0])) amostra = "";
            if ("O".equals(c[0])) {
                String id = partes(campo(c, 2), comp)[0];
                amostra = id.isBlank() ? partes(campo(c, 3), comp)[0] : id;
            }
            if ("R".equals(c[0])) {
                String exame = "";
                for (String parte : partes(campo(c, 2), comp)) {
                    if (!parte.isBlank()) {
                        exame = parte.trim();
                        break;
                    }
                }
                String valor = partes(campo(c, 3), comp)[0].trim();
                if (!exame.isBlank() && !valor.isBlank()) {
                    saida.add(new Resultado(amostra, exame, valor, partes(campo(c, 4), comp)[0], campo(c, 5), campo(c, 6)));
                }
            }
        }
        if (!cabecalho) throw new IllegalArgumentException("Mensagem ASTM sem o registro H.");
        return saida;
    }

    /** Confirmacao HL7 (ACK) para o aparelho; AA aceita, AE erro. */
    public static String ack(String bruto, boolean aceita, String texto) {
        List<String> linhas = linhas(bruto == null ? "" : bruto);
        String msh = linhas.isEmpty() ? "" : linhas.get(0);
        String[] c = msh.startsWith("MSH") && msh.length() > 8 ? partes(msh, msh.substring(3, 4)) : new String[0];
        String agora = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String versao = campo(c, 11).isBlank() ? "2.3.1" : campo(c, 11);
        return "MSH|^~\\&|GHBAM|LAB|" + campo(c, 2) + "|" + campo(c, 3) + "|" + agora + "||ACK^R01|" + agora + "|P|" + versao + "\r"
                + "MSA|" + (aceita ? "AA" : "AE") + "|" + campo(c, 9) + "|" + (texto == null ? "" : texto.replaceAll("[|^~\\\\&\\r\\n]", " ")) + "\r";
    }
}
