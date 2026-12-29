package br.com.iv.ccih;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Higiene das maos (OMS "Meus 5 momentos"; ANVISA, Programa Nacional de Prevencao e Controle de IRAS):
 * adesao por observacao direta e consumo de preparacao alcoolica em ml por paciente-dia.
 * Funcoes puras, testadas em CcihHigieneRulesTest.
 */
public final class CcihHigieneRules {

    private CcihHigieneRules() {
    }

    public static final Map<String, String> CATEGORIAS = new LinkedHashMap<>();
    public static final Map<Integer, String> MOMENTOS = new LinkedHashMap<>();
    public static final Map<String, String> ACOES = new LinkedHashMap<>();

    public static final String FRICCAO = "FRICCAO";
    public static final String LAVAGEM = "LAVAGEM";
    public static final String NAO_REALIZADA = "NAO_REALIZADA";

    /** Referencia da OMS para UTI: 20 ml de preparacao alcoolica por paciente-dia. */
    public static final int REFERENCIA_UTI_ML = 20;
    public static final int MAX_OPORTUNIDADES = 300;

    static {
        CATEGORIAS.put("ENFERMEIRO", "Enfermeiro(a)");
        CATEGORIAS.put("TECNICO_ENFERMAGEM", "Técnico/auxiliar de enfermagem");
        CATEGORIAS.put("MEDICO", "Médico(a)");
        CATEGORIAS.put("FISIOTERAPEUTA", "Fisioterapeuta");
        CATEGORIAS.put("OUTRO", "Outro profissional");

        MOMENTOS.put(1, "Antes de tocar o paciente");
        MOMENTOS.put(2, "Antes de procedimento limpo/asséptico");
        MOMENTOS.put(3, "Após risco de exposição a fluidos");
        MOMENTOS.put(4, "Após tocar o paciente");
        MOMENTOS.put(5, "Após tocar superfícies próximas ao paciente");

        ACOES.put(FRICCAO, "Fricção com preparação alcoólica");
        ACOES.put(LAVAGEM, "Lavagem com água e sabonete");
        ACOES.put(NAO_REALIZADA, "Não higienizou");
    }

    public static boolean adesao(String acao) {
        return FRICCAO.equals(acao) || LAVAGEM.equals(acao);
    }

    /** Percentual com uma casa; null quando nao ha denominador. */
    public static Double percentual(long parte, long total) {
        if (total <= 0) return null;
        return Math.round(parte * 1000.0 / total) / 10.0;
    }

    /** ml por paciente-dia com uma casa; null sem consumo ou sem paciente-dia. */
    public static Double mlPorPacienteDia(BigDecimal ml, long pacienteDia) {
        if (ml == null || pacienteDia <= 0) return null;
        return Math.round(ml.doubleValue() * 10.0 / pacienteDia) / 10.0;
    }

    /** Item do almoxarifado que e preparacao alcoolica para as maos (gel, espuma, solucao para maos). */
    public static boolean preparacaoAlcoolica(String descricao) {
        String d = normal(descricao);
        if (d.contains("PREPARACAO ALCOOLICA")) return true;
        boolean alcool = d.contains("ALCOOL") || d.contains("ALCOOLIC");
        return alcool && (d.contains("GEL") || d.contains("ESPUMA") || d.contains("MAOS") || d.contains("ANTISSEP"));
    }

    private static final Pattern VOLUME = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(ML|L|LT|LITROS?)\\b");

    /** Volume da embalagem em ml lido da descricao ("ALCOOL GEL 70% 500ML", "1 L"); null se nao houver. */
    public static BigDecimal mlDaDescricao(String descricao) {
        Matcher m = VOLUME.matcher(normal(descricao));
        BigDecimal r = null;
        while (m.find()) {
            BigDecimal v = new BigDecimal(m.group(1).replace(',', '.'));
            r = "ML".equals(m.group(2)) ? v : v.multiply(BigDecimal.valueOf(1000));
        }
        return r == null || r.signum() <= 0 ? null : r;
    }

    private static String normal(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }
}
