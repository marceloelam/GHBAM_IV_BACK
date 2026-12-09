package br.com.iv.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Linhas ja classificadas da varredura epidemiologica, guardadas em memoria por dia de atendimento.
 * Os ultimos DIAS_AO_VIVO dias sao sempre consultados na hora; os anteriores valem por ate 26 horas
 * (o job da madrugada recarrega). Evolucao escrita com atraso em atendimento antigo aparece na recarga.
 */
public final class HistoricoVarredura {

    public static final int DIAS_AO_VIVO = 7;
    private static final long VALIDADE_MS = 26L * 60 * 60 * 1000;
    /** Cada consulta ao banco cobre no maximo um mes, para nao bater no statement_timeout. */
    private static final int BLOCO_DIAS = 31;
    /** Coluna da data do atendimento nas linhas da varredura. */
    private static final int COLUNA_DATA = 4;

    private record Dia(long carregadoEm, List<Object[]> linhas) {
        boolean valido() {
            return System.currentTimeMillis() - carregadoEm < VALIDADE_MS;
        }
    }

    private static final Map<String, Map<LocalDate, Dia>> CACHE = new ConcurrentHashMap<>();

    private HistoricoVarredura() {
    }

    public static void esquecer(String chave) {
        CACHE.remove(chave);
    }

    /**
     * Linhas de [inicio, fim], da data mais recente para a mais antiga. A chave precisa identificar o
     * municipio, a unidade, a origem e as regras. Devolve copias: quem chama pode alterar as linhas.
     */
    public static List<Object[]> obter(String chave, LocalDate inicio, LocalDate fim, LocalDate hoje,
            BiFunction<LocalDate, LocalDate, List<Object[]>> consulta) {
        LocalDate primeiroAoVivo = hoje.minusDays(DIAS_AO_VIVO - 1L);
        List<Object[]> resultado = new ArrayList<>();
        if (!fim.isBefore(primeiroAoVivo)) {
            resultado.addAll(consulta.apply(inicio.isAfter(primeiroAoVivo) ? inicio : primeiroAoVivo, fim));
        }
        LocalDate ultimoGuardado = fim.isBefore(primeiroAoVivo) ? fim : primeiroAoVivo.minusDays(1);
        if (ultimoGuardado.isBefore(inicio)) return resultado;

        if (CACHE.size() > 100) CACHE.clear();
        Map<LocalDate, Dia> dias = CACHE.computeIfAbsent(chave, k -> new ConcurrentHashMap<>());
        for (LocalDate de = inicio; !de.isAfter(ultimoGuardado); de = de.plusDays(1)) {
            if (valido(dias, de)) continue;
            LocalDate ate = de;
            while (ate.isBefore(ultimoGuardado) && ate.isBefore(de.plusDays(BLOCO_DIAS - 1L)) && !valido(dias, ate.plusDays(1))) {
                ate = ate.plusDays(1);
            }
            Map<LocalDate, List<Object[]>> porDia = new HashMap<>();
            for (Object[] linha : consulta.apply(de, ate)) {
                LocalDate data = LocalDate.parse(String.valueOf(linha[COLUNA_DATA]).substring(0, 10));
                porDia.computeIfAbsent(data, k -> new ArrayList<>()).add(linha);
            }
            long agora = System.currentTimeMillis();
            for (LocalDate dia = de; !dia.isAfter(ate); dia = dia.plusDays(1)) {
                dias.put(dia, new Dia(agora, porDia.getOrDefault(dia, List.of())));
            }
            de = ate;
        }
        for (LocalDate dia = ultimoGuardado; !dia.isBefore(inicio); dia = dia.minusDays(1)) {
            for (Object[] linha : dias.get(dia).linhas()) resultado.add(linha.clone());
        }
        return resultado;
    }

    private static boolean valido(Map<LocalDate, Dia> dias, LocalDate data) {
        Dia dia = dias.get(data);
        return dia != null && dia.valido();
    }
}
