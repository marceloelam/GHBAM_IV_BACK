package br.com.iv.ccih;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import br.com.iv.service.RegrasSurtoEpidemiologico;

/**
 * Regras da investigacao de surto da CCIH, sem banco. O fluxo de situacao e o mesmo do surto
 * da vigilancia (RegrasSurtoEpidemiologico): EM_INVESTIGACAO -> CONFIRMADO ou DESCARTADO,
 * CONFIRMADO -> ENCERRADO. Testadas em CcihSurtoRulesTest.
 */
public final class CcihSurtoRules {

    private CcihSurtoRules() {}

    public static final String EM_INVESTIGACAO = RegrasSurtoEpidemiologico.EM_INVESTIGACAO;
    public static final String CONFIRMADO = RegrasSurtoEpidemiologico.CONFIRMADO;
    public static final String DESCARTADO = RegrasSurtoEpidemiologico.DESCARTADO;
    public static final String ENCERRADO = RegrasSurtoEpidemiologico.ENCERRADO;

    public static final Map<String, String> SITUACOES = new LinkedHashMap<>();
    public static final Map<String, String> TIPOS_CASO = new LinkedHashMap<>();
    public static final Map<String, String> CLASSIFICACOES = new LinkedHashMap<>();
    public static final Map<String, String> MEDIDAS = new LinkedHashMap<>();

    static {
        SITUACOES.put(EM_INVESTIGACAO, "Em investigação");
        SITUACOES.put(CONFIRMADO, "Surto confirmado");
        SITUACOES.put(DESCARTADO, "Descartado");
        SITUACOES.put(ENCERRADO, "Encerrado");

        TIPOS_CASO.put("INFECCAO", "Infecção (IRAS)");
        TIPOS_CASO.put("COLONIZACAO", "Colonização");

        CLASSIFICACOES.put("CONFIRMADO", "Confirmado");
        CLASSIFICACOES.put("PROVAVEL", "Provável");

        // Medidas de controle usuais na investigacao de surto em servico de saude.
        MEDIDAS.put("PRECAUCAO", "Precaução de contato para os casos");
        MEDIDAS.put("COORTE", "Coorte de pacientes e de equipe");
        MEDIDAS.put("BUSCA_ATIVA", "Busca ativa / swab de vigilância dos contatos");
        MEDIDAS.put("LIMPEZA", "Limpeza e desinfecção terminal reforçada");
        MEDIDAS.put("HIGIENE_MAOS", "Reforço e auditoria da higiene das mãos");
        MEDIDAS.put("RESTRICAO", "Restrição de admissões ou transferências");
        MEDIDAS.put("AMBIENTE", "Cultura de ambiente, água ou superfícies");
        MEDIDAS.put("PROCESSO", "Revisão de processo (bundles, preparo de medicação, artigos)");
        MEDIDAS.put("EDUCACAO", "Treinamento da equipe");
        MEDIDAS.put("COMUNICACAO", "Comunicação à direção e às equipes");
        MEDIDAS.put("OUTRA", "Outra medida");
    }

    public static final int MIN_TITULO = 5;
    public static final int MIN_DEFINICAO = 20;
    public static final int MIN_TEXTO = 10;

    /** Agente em que um caso isolado ja e alerta (ex.: Candida auris): declara com 1 confirmado. */
    public static boolean casoUnico(String perfil, String agente) {
        if ("CAURIS".equals(perfil)) return true;
        return CcihRules.normalizar(agente).contains("AURIS");
    }

    /** Mensagem de erro, ou null quando a mudanca pode ser gravada. */
    public static String validarSituacao(String atual, String novo, String justificativa, long confirmados, boolean casoUnico) {
        if (justificativa != null && !justificativa.isBlank() && justificativa.trim().length() < MIN_TEXTO) {
            return "Justifique com pelo menos " + MIN_TEXTO + " caracteres.";
        }
        return RegrasSurtoEpidemiologico.validarMudanca(atual, novo, justificativa, confirmados, casoUnico);
    }

    public static boolean ativo(String status) {
        return EM_INVESTIGACAO.equals(status) || CONFIRMADO.equals(status);
    }

    /**
     * Curva epidemica: casos por dia ate 31 dias de intervalo, por semana (segunda-feira) acima disso.
     * Inclui os periodos sem caso entre o primeiro e o ultimo, para a curva nao mentir.
     */
    public static Map<String, Object> curva(Collection<LocalDate> datas) {
        Map<String, Object> r = new LinkedHashMap<>();
        List<Map<String, Object>> pontos = new ArrayList<>();
        r.put("pontos", pontos);
        List<LocalDate> validas = datas == null ? List.of() : datas.stream().filter(d -> d != null).sorted().toList();
        if (validas.isEmpty()) {
            r.put("granularidade", "DIA");
            return r;
        }
        LocalDate primeira = validas.get(0);
        LocalDate ultima = validas.get(validas.size() - 1);
        boolean porSemana = ChronoUnit.DAYS.between(primeira, ultima) > 31;
        r.put("granularidade", porSemana ? "SEMANA" : "DIA");
        TreeMap<LocalDate, Integer> contagem = new TreeMap<>();
        for (LocalDate d : validas) contagem.merge(periodo(d, porSemana), 1, Integer::sum);
        for (LocalDate p = periodo(primeira, porSemana); !p.isAfter(ultima); p = porSemana ? p.plusWeeks(1) : p.plusDays(1)) {
            Map<String, Object> ponto = new LinkedHashMap<>();
            ponto.put("inicio", p);
            ponto.put("quantidade", contagem.getOrDefault(p, 0));
            pontos.add(ponto);
        }
        return r;
    }

    private static LocalDate periodo(LocalDate d, boolean porSemana) {
        return porSemana ? d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : d;
    }
}
