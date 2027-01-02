package br.com.iv.hospital;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Le gestacoes, partos e idade gestacional do que a equipe ja escreveu (ex.: "G2P1A0, IG 39s2d", "DUM 10/03/2026").
 * So reconhece escrita inequivoca; o resultado e sugestao para conferir, nunca gravacao direta.
 */
public final class GestacaoEscrita {

    private static final String NUM = "(\\d{1,2}|(?:I{1,3}|IV|VI{0,3}|IX|X)(?![B-OQ-Z]))";
    private static final Pattern GPA = Pattern.compile("\\bG(?:ESTA(?:COES)?)?[\\s:=]*" + NUM + "[\\s,;/.()-]*P(?:ARA|ARTOS)?[\\s:=]*" + NUM
            + "(?:\\s*\\([^)]{0,25}\\))?(?:[\\s,;/.()-]*A(?:B|BORTOS?)?[\\s:=]*" + NUM + ")?(?![\\d])");
    private static final Pattern IG = Pattern.compile("(?:\\bIG\\b|\\bIDADE GESTACIONAL\\b)([^0-9]{0,30}?)(\\d{2})"
            + "(?:\\s*(?:SEMANAS?|SEM|S)\\b?\\.?\\s*(?:E|\\+|,|/)?\\s*(?:([0-6])(?!\\d)\\s*(?:DIAS?|D)?)?|\\s*[+/]\\s*([0-6])(?!\\d)|(?![\\d]|\\s*[/.-]\\s*\\d))");
    private static final String DIA = "\\b[^0-9]{0,12}(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4}|\\d{2})(?!\\d)";
    private static final Pattern DUM = Pattern.compile("\\bDUM" + DIA);
    private static final Pattern DPP = Pattern.compile("\\bDPP" + DIA);

    private static final Pattern DILATACAO = Pattern.compile("\\b(?:DILATACAO|DILATADO|DILAT|COLO|TV|TOQUE)\\b[^0-9]{0,40}(\\d{1,2})(?:[.,]\\d)?\\s*CM\\b");
    private static final Pattern FASE_ATIVA = Pattern.compile("\\bFASE ATIVA[^0-9]{0,20}(?:DESDE|AS)\\s*(\\d{1,2})\\s*[:H]\\s*(\\d{2})?");
    private static final Pattern BOLSA = Pattern.compile("\\b(?:BOLSA ROTA|AMNIORREXE|AMNIOTOMIA|ROTURA D[AE]S? (?:BOLSA|MEMBRANAS?)|RPMO)\\b[^0-9]{0,25}\\b(?:AS|DESDE)\\s*(\\d{1,2})\\s*[:H]\\s*(\\d{2})?");
    private static final Pattern INDUZIDO = Pattern.compile("(?<!SEM )(?<!NAO )(?<!PARA )\\bINDU(?:CAO (?:DO |DE )(?:TP|PARTO|TRABALHO DE PARTO)|ZID[AO])\\b");
    private static final Pattern ESPONTANEO = Pattern.compile("\\b(?:TP|TRABALHO DE PARTO)(?: ATIVO)? ESPONTANEO\\b");

    private GestacaoEscrita() {
    }

    /** `inicio` e ESPONTANEO, INDUZIDO ou nulo quando nao foi escrito. */
    public record Parto(LocalDateTime faseAtiva, LocalDateTime bolsaRota, String inicio) {
    }

    /** Horas do trabalho de parto entre `de` e `ate`. Fase ativa: a hora escrita ou o primeiro toque com 5 cm ou mais. */
    public static Parto lerParto(List<Trecho> trechos, LocalDateTime de, LocalDateTime ate) {
        LocalDateTime fase = null;
        LocalDateTime bolsa = null;
        String inicio = null;
        for (Trecho t : trechos) {
            if (t.dia() == null || t.hora() == null) continue;
            LocalDateTime escrito = t.dia().atTime(t.hora());
            if (escrito.isBefore(de) || escrito.isAfter(ate)) continue;
            String s = limpar(t.texto());
            if (fase == null) fase = horaCitada(FASE_ATIVA.matcher(s), escrito);
            Matcher m = DILATACAO.matcher(s);
            while (fase == null && m.find()) {
                int cm = Integer.parseInt(m.group(1));
                if (cm >= 5 && cm <= 10) fase = escrito;
            }
            if (bolsa == null) bolsa = horaCitada(BOLSA.matcher(s), escrito);
            if (inicio == null) inicio = INDUZIDO.matcher(s).find() ? "INDUZIDO" : ESPONTANEO.matcher(s).find() ? "ESPONTANEO" : null;
        }
        return new Parto(fase, bolsa, inicio);
    }

    /** Hora sem data: a mais recente antes do momento em que o texto foi escrito. */
    private static LocalDateTime horaCitada(Matcher m, LocalDateTime escrito) {
        while (m.find()) {
            int h = Integer.parseInt(m.group(1));
            int min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (h > 23 || min > 59) continue;
            LocalDateTime v = escrito.toLocalDate().atTime(h, min);
            return v.isAfter(escrito) ? v.minusDays(1) : v;
        }
        return null;
    }

    /** `dia` e a data do texto: a idade gestacional escrita vale para aquele dia. */
    public record Trecho(LocalDate dia, LocalTime hora, String texto) {
    }

    /** `partos` sao os anteriores ao atual. `igDias` e o total de dias de gestacao na data de referencia. */
    public record Achado(Integer gestacoes, Integer partos, Integer igDias, boolean diasExatos) {
        public boolean vazio() {
            return gestacoes == null && igDias == null;
        }
    }

    /** Trechos do mais antigo para o mais novo: o primeiro registro e o da admissao, antes do parto. */
    public static Achado ler(List<Trecho> trechos, LocalDate referencia) {
        Integer g = null;
        Integer partos = null;
        Integer ig = null;
        boolean exatos = false;
        for (Trecho t : trechos) {
            String s = limpar(t.texto());
            Matcher m = GPA.matcher(s);
            while (g == null && m.find()) {
                int gest = numero(m.group(1));
                int para = numero(m.group(2));
                int aborto = m.group(3) == null ? 0 : numero(m.group(3));
                if (gest < 1 || gest > 30) continue;
                // Depois do parto a equipe ja conta o atual (G2P2A0): desconta para ficarem os anteriores.
                int antes = para > 0 && para + aborto >= gest ? para - 1 : para;
                if (antes >= gest) continue;
                g = gest;
                partos = antes;
            }
            long passou = t.dia() == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(t.dia(), referencia));
            m = IG.matcher(s);
            while (ig == null && m.find()) {
                if (m.group(1).matches(".*(CORRIG|ANTERIOR|PARTO|NASC).*")) continue;
                String d = m.group(3) != null ? m.group(3) : m.group(4);
                int total = Integer.parseInt(m.group(2)) * 7 + (d == null ? 0 : Integer.parseInt(d)) + (int) passou;
                if (plausivel(total)) {
                    ig = total;
                    exatos = d != null;
                }
            }
            if (ig == null) {
                ig = porData(DUM.matcher(s), referencia, 0);
                if (ig == null) ig = porData(DPP.matcher(s), referencia, 280);
                exatos = ig != null;
            }
        }
        return new Achado(g, partos, ig, exatos);
    }

    private static Integer porData(Matcher m, LocalDate referencia, int recuo) {
        while (m.find()) {
            try {
                int ano = Integer.parseInt(m.group(3));
                LocalDate dum = LocalDate.of(ano < 100 ? 2000 + ano : ano, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))).minusDays(recuo);
                int total = (int) ChronoUnit.DAYS.between(dum, referencia);
                if (plausivel(total)) return total;
            } catch (java.time.DateTimeException e) {
                // Data digitada errada: segue procurando.
            }
        }
        return null;
    }

    private static boolean plausivel(int dias) {
        return dias >= 20 * 7 && dias <= 44 * 7;
    }

    private static int numero(String v) {
        if (Character.isDigit(v.charAt(0))) return Integer.parseInt(v);
        return List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X").indexOf(v) + 1;
    }

    static String limpar(String html) {
        String s = html == null ? "" : html.replaceAll("<[^>]{0,2000}>", " ").replaceAll("(?i)&nbsp;|&#160;", " ").replaceAll("(?i)&([a-z])(acute|grave|circ|tilde|cedil);", "$1");
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase().replace('º', ' ').replace('ª', ' ').replaceAll("\\s+", " ");
    }
}
