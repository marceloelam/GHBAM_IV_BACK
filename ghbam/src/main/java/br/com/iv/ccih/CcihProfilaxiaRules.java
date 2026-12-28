package br.com.iv.ccih;

import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Profilaxia antimicrobiana cirurgica (ANVISA, Medidas de Prevencao de IRAS; ASHP/IDSA):
 * dose ate 60 min antes da incisao (120 para vancomicina e fluoroquinolona) e suspensao em ate 24 h
 * do fim da cirurgia (48 h na cirurgia cardiaca). Funcoes puras, testadas em CcihProfilaxiaRulesTest.
 */
public final class CcihProfilaxiaRules {

    private CcihProfilaxiaRules() {
    }

    public static final String SEM_REGISTRO = "SEM_REGISTRO";
    public static final String NAO_INDICADA = "NAO_INDICADA";
    public static final String SEM_DOSE = "SEM_DOSE";
    public static final String NO_TEMPO = "NO_TEMPO";
    public static final String ANTECIPADA = "ANTECIPADA";
    public static final String APOS_INCISAO = "APOS_INCISAO";
    public static final String SEM_INCISAO = "SEM_INCISAO";

    public static final String DURACAO_ADEQUADA = "ADEQUADA";
    public static final String DURACAO_PROLONGADA = "PROLONGADA";
    public static final String EM_TRATAMENTO = "EM_TRATAMENTO";

    public static final Map<String, String> MOMENTOS = new LinkedHashMap<>();
    public static final Map<String, String> DURACOES = new LinkedHashMap<>();
    public static final Map<String, String> REVISOES = new LinkedHashMap<>();

    static {
        MOMENTOS.put(NO_TEMPO, "Dose no tempo certo");
        MOMENTOS.put(ANTECIPADA, "Dose antes da janela");
        MOMENTOS.put(APOS_INCISAO, "Dose depois da incisão");
        MOMENTOS.put(SEM_DOSE, "Indicada, sem dose registrada");
        MOMENTOS.put(SEM_INCISAO, "Sem hora da incisão");
        MOMENTOS.put(NAO_INDICADA, "Sem indicação");
        MOMENTOS.put(SEM_REGISTRO, "Sem registro no preparo");

        DURACOES.put(DURACAO_ADEQUADA, "Suspensa no prazo");
        DURACOES.put(DURACAO_PROLONGADA, "Prolongada");
        DURACOES.put(EM_TRATAMENTO, "Já em tratamento antes");

        REVISOES.put("TRATAMENTO", "Tratamento de infecção (não é profilaxia)");
        REVISOES.put("PROLONGADA_CONFIRMADA", "Profilaxia prolongada confirmada");
        REVISOES.put("ADEQUADA", "Adequada após revisão");
    }

    /** Janela em minutos antes da incisao. */
    public static int janelaMinutos(String antibiotico) {
        String n = normal(antibiotico);
        return n.contains("VANCO") || n.contains("FLOXACIN") ? 120 : 60;
    }

    /** Momento da dose em relacao a incisao. indicado null = o preparo nao foi preenchido. */
    public static String momento(Boolean indicado, String antibiotico, LocalDateTime dose, LocalDateTime incisao) {
        if (indicado == null) return SEM_REGISTRO;
        if (!indicado) return NAO_INDICADA;
        if (dose == null) return SEM_DOSE;
        if (incisao == null) return SEM_INCISAO;
        long min = Duration.between(dose, incisao).toMinutes();
        if (min < 0) return APOS_INCISAO;
        return min <= janelaMinutos(antibiotico) ? NO_TEMPO : ANTECIPADA;
    }

    /** Limite de duracao: 48 h na cirurgia cardiaca, 24 h nas demais. */
    public static int limiteHoras(String procedimento) {
        String n = normal(procedimento);
        boolean cardiaca = "REVASCULARIZACAO_MIOCARDIO".equals(CcihIscRules.categoria(procedimento))
                || n.contains("CARDIAC") || n.contains("VALV") || n.contains("CORONAR") || n.contains("EXTRACORP");
        return cardiaca ? 48 : 24;
    }

    /**
     * Duracao a partir das dispensacoes de antimicrobiano do paciente. antesDaCirurgia: houve antimicrobiano
     * nas 48 h antes do inicio (tratamento em curso, fora da conta). Prolongada: dispensacao depois do limite,
     * ate 72 h alem dele (mais tarde e outro episodio, nao continuacao da profilaxia).
     */
    public static String duracao(LocalDateTime fim, int limiteHoras, boolean antesDaCirurgia, List<LocalDateTime> dispensacoes) {
        if (antesDaCirurgia) return EM_TRATAMENTO;
        if (fim == null) return null;
        LocalDateTime limite = fim.plusHours(limiteHoras);
        LocalDateTime ate = limite.plusHours(72);
        for (LocalDateTime d : dispensacoes) {
            if (d != null && d.isAfter(limite) && !d.isAfter(ate)) return DURACAO_PROLONGADA;
        }
        return DURACAO_ADEQUADA;
    }

    /** Percentual com uma casa; null quando nao ha denominador. */
    public static Double percentual(long parte, long total) {
        if (total <= 0) return null;
        return Math.round(parte * 1000.0 / total) / 10.0;
    }

    private static String normal(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }
}
