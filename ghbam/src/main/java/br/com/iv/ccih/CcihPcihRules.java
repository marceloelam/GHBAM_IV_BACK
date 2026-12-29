package br.com.iv.ccih;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Regras do PCIH (Portaria MS 2.616/1998, Anexo I), sem banco. Testadas em CcihPcihRulesTest.
 * Composicao: consultores representando servico medico, enfermagem, farmacia, laboratorio de
 * microbiologia e administracao (item 2.1); executores, no minimo 2 de nivel superior da saude,
 * um deles preferencialmente enfermeiro (item 2.3). Plano: PLANEJADA -> EM_ANDAMENTO ->
 * CONCLUIDA, ou CANCELADA com justificativa; concluida e cancelada nao mudam mais.
 */
public final class CcihPcihRules {

    private CcihPcihRules() {}

    public static final String PLANEJADA = "PLANEJADA";
    public static final String EM_ANDAMENTO = "EM_ANDAMENTO";
    public static final String CONCLUIDA = "CONCLUIDA";
    public static final String CANCELADA = "CANCELADA";
    public static final String CONSULTOR = "CONSULTOR";
    public static final String EXECUTOR = "EXECUTOR";
    public static final String ORDINARIA = "ORDINARIA";

    public static final int MIN_TEXTO = 10;
    public static final int MIN_EXECUTORES = 2;

    public static final Map<String, String> CATEGORIAS = new LinkedHashMap<>();
    public static final Map<String, String> FUNCOES = new LinkedHashMap<>();
    public static final Map<String, String> PAPEIS = new LinkedHashMap<>();
    public static final Map<String, String> EIXOS = new LinkedHashMap<>();
    public static final Map<String, String> SITUACOES = new LinkedHashMap<>();
    public static final Map<String, String> TIPOS_REUNIAO = new LinkedHashMap<>();

    /** Categorias que a Portaria exige entre os consultores. */
    public static final List<String> CONSULTORES_OBRIGATORIOS =
            List.of("MEDICO", "ENFERMAGEM", "FARMACIA", "MICROBIOLOGIA", "ADMINISTRACAO");

    static {
        CATEGORIAS.put("MEDICO", "Serviço médico");
        CATEGORIAS.put("ENFERMAGEM", "Enfermagem");
        CATEGORIAS.put("FARMACIA", "Farmácia");
        CATEGORIAS.put("MICROBIOLOGIA", "Laboratório de microbiologia");
        CATEGORIAS.put("ADMINISTRACAO", "Administração");
        CATEGORIAS.put("OUTRA", "Outra área");

        FUNCOES.put(CONSULTOR, "Consultor");
        FUNCOES.put(EXECUTOR, "Executor (SCIH)");

        PAPEIS.put("PRESIDENTE", "Presidente");
        PAPEIS.put("VICE", "Vice-presidente");
        PAPEIS.put("SECRETARIO", "Secretário(a)");
        PAPEIS.put("MEMBRO", "Membro");

        EIXOS.put("VIGILANCIA", "Vigilância epidemiológica das IRAS");
        EIXOS.put("PREVENCAO", "Prevenção e bundles");
        EIXOS.put("HIGIENE_MAOS", "Higiene das mãos");
        EIXOS.put("ANTIMICROBIANOS", "Uso racional de antimicrobianos");
        EIXOS.put("EDUCACAO", "Educação permanente");
        EIXOS.put("PROTOCOLOS", "Normas e protocolos");
        EIXOS.put("AMBIENTE", "Limpeza, desinfecção e esterilização");
        EIXOS.put("TRABALHADOR", "Saúde do trabalhador");
        EIXOS.put("OUTRO", "Outro");

        SITUACOES.put(PLANEJADA, "Planejada");
        SITUACOES.put(EM_ANDAMENTO, "Em andamento");
        SITUACOES.put(CONCLUIDA, "Concluída");
        SITUACOES.put(CANCELADA, "Cancelada");

        TIPOS_REUNIAO.put(ORDINARIA, "Ordinária");
        TIPOS_REUNIAO.put("EXTRAORDINARIA", "Extraordinária");
    }

    public record Membro(String categoria, String funcao, String papel) {}

    /** Pendencias da composicao da CCIH em relacao a Portaria; lista vazia quando atende. */
    public static List<String> pendenciasComposicao(Collection<Membro> ativos) {
        List<String> r = new ArrayList<>();
        if (ativos == null || ativos.isEmpty()) {
            r.add("Nenhum membro cadastrado: registre a composição nomeada pela direção.");
            return r;
        }
        Set<String> consultores = new HashSet<>();
        int executores = 0;
        boolean enfermeiroExecutor = false;
        boolean presidente = false;
        for (Membro m : ativos) {
            if (CONSULTOR.equals(m.funcao())) consultores.add(m.categoria());
            if (EXECUTOR.equals(m.funcao())) {
                executores++;
                if ("ENFERMAGEM".equals(m.categoria())) enfermeiroExecutor = true;
            }
            if ("PRESIDENTE".equals(m.papel())) presidente = true;
        }
        for (String c : CONSULTORES_OBRIGATORIOS) {
            if (!consultores.contains(c)) r.add("Falta consultor de " + CATEGORIAS.get(c).toLowerCase() + ".");
        }
        if (executores < MIN_EXECUTORES) {
            r.add("Membros executores: " + executores + " de no mínimo " + MIN_EXECUTORES + " (para cada 200 leitos).");
        }
        if (executores > 0 && !enfermeiroExecutor) r.add("Nenhum enfermeiro entre os executores (preferencial pela Portaria).");
        if (!presidente) r.add("Sem presidente designado.");
        return r;
    }

    public record Acao(String status, LocalDate prazo) {}

    public static boolean atrasada(String status, LocalDate prazo, LocalDate hoje) {
        return (PLANEJADA.equals(status) || EM_ANDAMENTO.equals(status)) && prazo != null && prazo.isBefore(hoje);
    }

    /** Contagem por situacao, atrasadas e percentual concluido (sem contar canceladas). */
    public static Map<String, Object> resumo(Collection<Acao> acoes, LocalDate hoje) {
        Map<String, Integer> porSituacao = new LinkedHashMap<>();
        for (String s : SITUACOES.keySet()) porSituacao.put(s, 0);
        int atrasadas = 0;
        for (Acao a : acoes) {
            porSituacao.merge(a.status(), 1, Integer::sum);
            if (atrasada(a.status(), a.prazo(), hoje)) atrasadas++;
        }
        int validas = acoes.size() - porSituacao.get(CANCELADA);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("total", acoes.size());
        r.put("porSituacao", porSituacao);
        r.put("atrasadas", atrasadas);
        r.put("percentualConcluido", validas <= 0 ? null : Math.round(porSituacao.get(CONCLUIDA) * 1000.0 / validas) / 10.0);
        return r;
    }

    /**
     * Meses ja encerrados do ano sem reuniao ordinaria (o regimento usual e mensal). O mes corrente
     * nao conta: ainda da tempo de reunir.
     */
    public static List<Integer> mesesSemReuniao(Collection<LocalDate> ordinarias, int ano, LocalDate hoje) {
        int ultimo = ano < hoje.getYear() ? 12 : ano == hoje.getYear() ? hoje.getMonthValue() - 1 : 0;
        Set<Integer> comReuniao = new HashSet<>();
        for (LocalDate d : ordinarias) if (d.getYear() == ano) comReuniao.add(d.getMonthValue());
        List<Integer> r = new ArrayList<>();
        for (int m = 1; m <= ultimo; m++) if (!comReuniao.contains(m)) r.add(m);
        return r;
    }

    /** Valida a mudanca de situacao da acao; texto e o resultado (concluida) ou a justificativa (cancelada). */
    public static void validarSituacao(String atual, String novo, String texto) {
        if (!SITUACOES.containsKey(novo)) throw new IllegalArgumentException("Situação inválida.");
        if (CONCLUIDA.equals(atual) || CANCELADA.equals(atual)) {
            throw new IllegalStateException("Ação " + SITUACOES.get(atual).toLowerCase() + " não muda mais.");
        }
        if (novo.equals(atual) || PLANEJADA.equals(novo)) {
            throw new IllegalArgumentException("A ação já passou dessa situação.");
        }
        int tamanho = texto == null ? 0 : texto.trim().length();
        if (CONCLUIDA.equals(novo) && tamanho < MIN_TEXTO) {
            throw new IllegalArgumentException("Descreva o resultado ou a evidência (pelo menos " + MIN_TEXTO + " caracteres).");
        }
        if (CANCELADA.equals(novo) && tamanho < MIN_TEXTO) {
            throw new IllegalArgumentException("Justifique o cancelamento (pelo menos " + MIN_TEXTO + " caracteres).");
        }
    }
}
