package br.com.iv.hospital;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Limites de alerta do Labour Care Guide da OMS (manual de 2020, secoes 2 a 6).
 * O alerta nao indica intervencao sozinho: pede reavaliar e registrar o plano.
 */
public final class PartogramaRules {

    /** Minutos que a dilatacao pode ficar no mesmo centimetro antes do alerta. */
    private static final Map<Integer, Integer> LIMITE_MIN = Map.of(5, 360, 6, 300, 7, 180, 8, 150, 9, 120);

    private PartogramaRules() {
    }

    public record Observacao(Integer fcf, String desaceleracao, String liquido, String posicaoFetal, String bossa, String moldagem,
            Integer contracoes, Integer duracao, Integer pulso, Integer pas, Integer pad, Double temperatura, String proteinuria,
            String cetonuria, Boolean acompanhante, Boolean alivioDor, Boolean liquidoOral, String postura) {
    }

    public record Exame(LocalDateTime momento, double dilatacao) {
    }

    /** A admissao do RN guarda em kg, mas ha quem digite em gramas. Fora da faixa plausivel nao sugere nada. */
    public static Integer gramas(Number peso) {
        if (peso == null) return null;
        long g = Math.round(peso.doubleValue() < 20 ? peso.doubleValue() * 1000 : peso.doubleValue());
        return g >= 200 && g <= 7000 ? (int) g : null;
    }

    public static List<String> alertas(Observacao o) {
        List<String> a = new ArrayList<>();
        if (o.fcf() != null && (o.fcf() < 110 || o.fcf() >= 160)) a.add("BCF " + o.fcf() + " bpm (alerta: abaixo de 110 ou a partir de 160).");
        if ("L".equals(o.desaceleracao())) a.add("Desaceleração tardia.");
        if ("M3".equals(o.liquido())) a.add("Líquido com mecônio espesso (+++).");
        if ("S".equals(o.liquido())) a.add("Líquido sanguinolento.");
        if ("P".equals(o.posicaoFetal()) || "T".equals(o.posicaoFetal())) a.add("Posição fetal " + ("P".equals(o.posicaoFetal()) ? "posterior." : "transversa."));
        if ("3".equals(o.bossa())) a.add("Bossa +++.");
        if ("3".equals(o.moldagem())) a.add("Moldagem +++.");
        if (o.contracoes() != null && (o.contracoes() <= 2 || o.contracoes() > 5)) a.add(o.contracoes() + " contrações em 10 min (alerta: até 2 ou mais de 5).");
        if (o.duracao() != null && (o.duracao() < 20 || o.duracao() > 60)) a.add("Contrações de " + o.duracao() + " s (alerta: abaixo de 20 ou acima de 60).");
        if (o.pulso() != null && (o.pulso() < 60 || o.pulso() >= 120)) a.add("Pulso materno " + o.pulso() + " bpm.");
        if (o.pas() != null && (o.pas() < 80 || o.pas() >= 140)) a.add("Pressão sistólica " + o.pas() + " mmHg.");
        if (o.pad() != null && o.pad() >= 90) a.add("Pressão diastólica " + o.pad() + " mmHg.");
        if (o.temperatura() != null && (o.temperatura() < 35 || o.temperatura() >= 37.5)) a.add("Temperatura materna " + String.format(java.util.Locale.of("pt", "BR"), "%.1f", o.temperatura()) + " °C.");
        if ("2".equals(o.proteinuria()) || "3".equals(o.proteinuria())) a.add("Proteinúria " + "+".repeat(Integer.parseInt(o.proteinuria())) + ".");
        if ("2".equals(o.cetonuria()) || "3".equals(o.cetonuria()) || "4".equals(o.cetonuria())) a.add("Cetonúria " + "+".repeat(Integer.parseInt(o.cetonuria())) + ".");
        if (Boolean.FALSE.equals(o.acompanhante())) a.add("Sem acompanhante (direito garantido por lei).");
        if (Boolean.FALSE.equals(o.alivioDor())) a.add("Sem alívio da dor.");
        if (Boolean.FALSE.equals(o.liquidoOral())) a.add("Sem líquido por via oral.");
        if ("SU".equals(o.postura())) a.add("Deitada de costas: ofereça outra posição.");
        return a;
    }

    /** Tempo parado no mesmo centimetro (fase ativa). Exames em ordem de horario. */
    public static String alertaDilatacao(List<Exame> exames, LocalDateTime agora) {
        if (exames.isEmpty()) return null;
        int cm = (int) Math.floor(exames.get(exames.size() - 1).dilatacao());
        Integer limite = LIMITE_MIN.get(cm);
        if (limite == null) return null;
        LocalDateTime desde = null;
        for (int i = exames.size() - 1; i >= 0 && (int) Math.floor(exames.get(i).dilatacao()) == cm; i--) desde = exames.get(i).momento();
        long minutos = Duration.between(desde, agora).toMinutes();
        return minutos >= limite ? "Dilatação em " + cm + " cm há " + horas(minutos) + " (limite da OMS: " + horas(limite) + ")." : null;
    }

    public static String alertaExpulsivo(LocalDateTime inicio, int partosAnteriores, LocalDateTime agora) {
        if (inicio == null) return null;
        long minutos = Duration.between(inicio, agora).toMinutes();
        int limite = partosAnteriores == 0 ? 180 : 120;
        return minutos >= limite ? "Período expulsivo há " + horas(minutos) + " (limite da OMS: " + horas(limite) + ")." : null;
    }

    /** O expulsivo termina no nascimento: nao pode comecar depois dele. Compara por minuto, que e o que a tela mostra. */
    public static boolean expulsivoDepoisDoNascimento(LocalDateTime expulsivo, LocalDateTime nascimento) {
        return expulsivo != null && nascimento != null
                && expulsivo.truncatedTo(ChronoUnit.MINUTES).isAfter(nascimento.truncatedTo(ChronoUnit.MINUTES));
    }

    private static String horas(long minutos) {
        return minutos % 60 == 0 ? minutos / 60 + " h" : minutos / 60 + " h " + minutos % 60 + " min";
    }
}
