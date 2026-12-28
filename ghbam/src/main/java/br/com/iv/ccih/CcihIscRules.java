package br.com.iv.ccih;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Regras puras da vigilancia de ISC pos-alta (sem banco), testaveis.
 * Categorias obrigatorias da notificacao de ISC da ANVISA (NT GVIMS/GGTES 01/2026) e prazo de
 * vigilancia dos Criterios Diagnosticos de IRAS: 30 dias, ou 90 dias com implante.
 */
public final class CcihIscRules {

    private CcihIscRules() {
    }

    public static final String OUTRA = "OUTRA";

    /** Codigo -> rotulo. A ordem e a do formulario da ANVISA. */
    public static final Map<String, String> CATEGORIAS = new LinkedHashMap<>();
    static {
        CATEGORIAS.put("CESAREA", "Parto cesariano");
        CATEGORIAS.put("PROTESE_MAMARIA", "Cirurgia de implante mamario");
        CATEGORIAS.put("ARTROPLASTIA_JOELHO", "Artroplastia total primaria de joelho");
        CATEGORIAS.put("ARTROPLASTIA_QUADRIL", "Artroplastia total primaria de quadril");
        CATEGORIAS.put("REVASCULARIZACAO_MIOCARDIO", "Revascularizacao do miocardio");
        CATEGORIAS.put("DERIVACAO_NEUROLOGICA", "Derivacao interna neurologica");
        CATEGORIAS.put(OUTRA, "Outras cirurgias");
    }

    /** Categorias que levam implante por definicao (prazo de 90 dias). */
    private static final Set<String> COM_IMPLANTE = Set.of("PROTESE_MAMARIA", "ARTROPLASTIA_JOELHO",
            "ARTROPLASTIA_QUADRIL", "DERIVACAO_NEUROLOGICA", "REVASCULARIZACAO_MIOCARDIO");

    public static final Map<String, String> SITUACOES = new LinkedHashMap<>();
    static {
        SITUACOES.put("EM_VIGILANCIA", "Em vigilancia");
        SITUACOES.put("SEM_ISC", "Encerrada sem ISC");
        SITUACOES.put("ISC", "ISC confirmada");
        SITUACOES.put("PERDA_SEGUIMENTO", "Perda de seguimento");
    }

    public static final Map<String, String> MEIOS = new LinkedHashMap<>();
    static {
        MEIOS.put("TELEFONE", "Telefone");
        MEIOS.put("MENSAGEM", "Mensagem (WhatsApp/SMS)");
        MEIOS.put("RETORNO_AMBULATORIAL", "Retorno ambulatorial");
        MEIOS.put("REINTERNACAO", "Reinternacao/atendimento na unidade");
        MEIOS.put("VISITA", "Visita domiciliar / UBS");
        MEIOS.put("OUTRO", "Outro");
    }

    public static final Map<String, String> RESULTADOS = new LinkedHashMap<>();
    static {
        RESULTADOS.put("SEM_SINAIS", "Sem sinais de infeccao");
        RESULTADOS.put("SUSPEITA", "Sinais de infeccao (avaliar ISC)");
        RESULTADOS.put("SEM_CONTATO", "Nao conseguiu contato");
    }

    /** Perguntas do questionario de egresso (sinais de ISC). */
    public static final Map<String, String> SINAIS = new LinkedHashMap<>();
    static {
        SINAIS.put("SECRECAO_PURULENTA", "Saida de pus pela incisao");
        SINAIS.put("VERMELHIDAO", "Vermelhidao ou calor na incisao");
        SINAIS.put("DOR_INCHACO", "Dor ou inchaco na incisao");
        SINAIS.put("FEBRE", "Febre");
        SINAIS.put("DEISCENCIA", "Abertura dos pontos");
        SINAIS.put("ANTIBIOTICO", "Recebeu antibiotico para a ferida");
        SINAIS.put("REABORDAGEM", "Voltou a operar / drenar");
    }

    public static String normalizar(String texto) {
        if (texto == null) return "";
        return Normalizer.normalize(texto, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toUpperCase().replaceAll("[^A-Z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    private static boolean tem(String t, String... partes) {
        for (String p : partes) {
            if (t.contains(p)) return true;
        }
        return false;
    }

    /**
     * Categoria ANVISA pelo nome do procedimento (SIGTAP ou texto livre). Revisao de artroplastia,
     * derivacao externa (DVE) e retirada de protese ficam em OUTRA: a ANVISA pede so as primarias/internas.
     */
    public static String categoria(String procedimento) {
        String t = normalizar(procedimento);
        if (t.isEmpty()) return OUTRA;
        if (tem(t, "CESARIAN", "CESAREA", "CESARIA")) return "CESAREA";
        boolean artro = t.contains("ARTROPLASTIA") && !tem(t, "REVISAO", "PARCIAL", "UNICOMPARTIMENTAL", "RETIRADA");
        if (artro && t.contains("JOELHO") && tem(t, "TOTAL", "PRIMARIA")) return "ARTROPLASTIA_JOELHO";
        if (artro && tem(t, "QUADRIL", "COXO FEMORAL", "COXOFEMORAL") && tem(t, "TOTAL", "PRIMARIA")) return "ARTROPLASTIA_QUADRIL";
        if (tem(t, "REVASCULARIZACAO") && tem(t, "MIOCARD", "CORONAR")) return "REVASCULARIZACAO_MIOCARDIO";
        if (tem(t, "MAMA", "MAMARI") && tem(t, "PROTESE", "IMPLANTE", "INCLUSAO") && !tem(t, "RETIRADA")) return "PROTESE_MAMARIA";
        if (tem(t, "DERIVACAO") && tem(t, "VENTRICUL", "PERITONEAL", "LIQUOR", "ATRIAL", "LOMBO")
                && !tem(t, "EXTERNA")) return "DERIVACAO_NEUROLOGICA";
        return OUTRA;
    }

    /** Prazo da vigilancia em dias: 90 com implante, 30 sem. */
    public static int prazoDias(String categoria, boolean implante) {
        if ("CESAREA".equals(categoria)) return 30;
        return implante || COM_IMPLANTE.contains(categoria) ? 90 : 30;
    }

    public static boolean implantePorCategoria(String categoria) {
        return COM_IMPLANTE.contains(categoria);
    }

    /**
     * Contatos obrigatorios da busca ativa: no fim de cada janela (30 dias; com implante tambem 90).
     * O contato precoce (7 a 15 dias, retirada de pontos/puerperio) e opcional e nao gera pendencia:
     * cobrar 3 a 5 ligacoes por cirurgia vira perda de seguimento na pratica.
     */
    public static List<Integer> marcos(int prazoDias) {
        return prazoDias > 30 ? List.of(30, 90) : List.of(30);
    }

    /**
     * Proximo contato devido: o primeiro marco ja alcancado que ainda nao tem contato efetivo
     * (com resposta) feito a partir de 3 dias antes dele. Null se esta em dia.
     */
    public static Integer marcoPendente(LocalDate cirurgia, int prazoDias, List<LocalDate> contatosEfetivos, LocalDate hoje) {
        for (int m : marcos(prazoDias)) {
            LocalDate dia = cirurgia.plusDays(m);
            if (dia.isAfter(hoje)) return null;
            LocalDate desde = dia.minusDays(3);
            boolean feito = contatosEfetivos.stream().anyMatch(c -> !c.isBefore(desde));
            if (!feito) return m;
        }
        return null;
    }

    /** Proximo marco ainda por vir (para a agenda). */
    public static LocalDate proximoMarco(LocalDate cirurgia, int prazoDias, LocalDate hoje) {
        for (int m : marcos(prazoDias)) {
            LocalDate dia = cirurgia.plusDays(m);
            if (dia.isAfter(hoje)) return dia;
        }
        return null;
    }

    /**
     * Valida a data do diagnostico da ISC: nao antes da cirurgia; superficial ate 30 dias;
     * profunda e orgao/cavidade ate o prazo (30 ou 90). Devolve a mensagem de erro ou null.
     */
    public static String validarDiagnostico(String sitio, LocalDate cirurgia, int prazoDias, LocalDate diagnostico) {
        if (diagnostico == null) return "Informe a data do diagnostico.";
        if (diagnostico.isBefore(cirurgia)) return "O diagnostico nao pode ser antes da cirurgia.";
        if (diagnostico.isAfter(LocalDate.now())) return "Data do diagnostico no futuro.";
        boolean superficial = "ISC_SUPERFICIAL".equals(sitio);
        int limite = superficial ? 30 : prazoDias;
        if (diagnostico.isAfter(cirurgia.plusDays(limite))) {
            return "Fora da janela da ISC" + (superficial ? " superficial" : "") + " (ate " + limite + " dias da cirurgia).";
        }
        return null;
    }

    /** Sinais validos (codigos), na ordem do questionario. */
    public static List<String> sinais(List<?> informados) {
        List<String> r = new ArrayList<>();
        if (informados == null) return r;
        for (String s : SINAIS.keySet()) {
            if (informados.stream().anyMatch(i -> s.equals(String.valueOf(i)))) r.add(s);
        }
        return r;
    }

    /** Taxa de ISC em % (casos / procedimentos x 100), 2 casas; null sem procedimentos. */
    public static Double taxa(long casos, long procedimentos) {
        if (procedimentos <= 0) return null;
        return Math.round(casos * 10000.0 / procedimentos) / 100.0;
    }
}
