package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Regras da microbiologia da CCIH, sem banco. Testadas em CcihMicrobiologiaRulesTest.
 * - Perfil multirresistente sugerido pelo fenotipo do antibiograma (so resultado R conta).
 * - Aquisicao hospitalar: coleta a partir do 3o dia de internacao (D1 = dia da admissao), criterio ANVISA.
 * - Antibiograma cumulativo (CLSI M39): primeiro isolado de cada paciente por microrganismo no
 *   periodo, sem swab de vigilancia nem contaminante; especie com menos de 30 isolados vem marcada.
 */
public final class CcihMicrobiologiaRules {

    private CcihMicrobiologiaRules() {}

    public static final String POSITIVO = "POSITIVO";
    public static final String NEGATIVO = "NEGATIVO";
    public static final String HOSPITALAR = "HOSPITALAR";
    public static final String COMUNITARIA = "COMUNITARIA";
    public static final String VIGILANCIA = "SWAB_VIGILANCIA";
    public static final int MIN_ISOLADOS = 30;

    public static final Map<String, String> MATERIAIS = new LinkedHashMap<>();
    public static final Map<String, String> RESULTADOS = new LinkedHashMap<>();

    static {
        MATERIAIS.put("SANGUE", "Hemocultura");
        MATERIAIS.put("URINA", "Urocultura");
        MATERIAIS.put("SECRECAO_TRAQUEAL", "Secreção traqueal / aspirado");
        MATERIAIS.put("LBA", "Lavado broncoalveolar");
        MATERIAIS.put("PONTA_CATETER", "Ponta de cateter");
        MATERIAIS.put("FERIDA", "Secreção de ferida / tecido");
        MATERIAIS.put("LIQUOR", "Líquor");
        MATERIAIS.put("LIQUIDO", "Outro líquido (pleural, ascítico, sinovial)");
        MATERIAIS.put(VIGILANCIA, "Swab de vigilância (retal, nasal, axilar)");
        MATERIAIS.put("OUTRO", "Outro material");

        RESULTADOS.put(POSITIVO, "Positiva");
        RESULTADOS.put(NEGATIVO, "Negativa");
    }

    private static final List<String> ENTEROBACTERALES = List.of("ESCHERICHIA", "E. COLI", "E.COLI", "KLEBSIELLA",
            "ENTEROBACTER", "PROTEUS", "SERRATIA", "CITROBACTER", "MORGANELLA", "PROVIDENCIA", "SALMONELLA", "SHIGELLA");
    private static final List<String> CARBAPENEMICOS = List.of("ERTAPENEM", "IMIPENEM", "MEROPENEM");
    private static final List<String> CEFALOSPORINAS_3_4 = List.of("CEFTRIAXONA", "CEFOTAXIMA", "CEFTAZIDIMA", "CEFEPIMA");

    /** Nome do antimicrobiano normalizado (maiusculas, sem acento, espacos simples). */
    public static String antimicrobiano(String nome) {
        return CcihRules.normalizar(nome);
    }

    private static boolean resistente(Map<String, String> testes, List<String> nomes) {
        for (Map.Entry<String, String> t : testes.entrySet()) {
            if (!"R".equals(t.getValue())) continue;
            String n = antimicrobiano(t.getKey());
            for (String alvo : nomes) if (n.equals(alvo) || n.startsWith(alvo + " ")) return true;
        }
        return false;
    }

    private static boolean contem(String texto, List<String> termos) {
        return termos.stream().anyMatch(texto::contains);
    }

    /** Perfil multirresistente (codigos de CcihColonizacaoRules) sugerido pelo fenotipo; null quando nenhum. */
    public static String perfilSugerido(String microrganismo, Map<String, String> testes) {
        String m = CcihRules.normalizar(microrganismo);
        if (m.isEmpty()) return null;
        Map<String, String> t = testes == null ? Map.of() : testes;
        if (m.contains("AURIS")) return "CAURIS";
        if (m.contains("DIFFICILE")) return "CDIFF";
        if (m.contains("STAPHYLOCOCCUS AUREUS") || m.equals("S. AUREUS")) {
            return resistente(t, List.of("OXACILINA", "CEFOXITINA")) ? "MRSA" : null;
        }
        if (m.contains("ENTEROCOCCUS")) return resistente(t, List.of("VANCOMICINA")) ? "VRE" : null;
        if (m.contains("ACINETOBACTER")) return resistente(t, CARBAPENEMICOS) ? "ACB_MR" : null;
        if (m.contains("PSEUDOMONAS AERUGINOSA") || m.equals("P. AERUGINOSA")) {
            return resistente(t, List.of("IMIPENEM", "MEROPENEM")) ? "PSA_MR" : null;
        }
        if (contem(m, ENTEROBACTERALES)) {
            if (resistente(t, CARBAPENEMICOS)) return "ERC";
            if (resistente(t, CEFALOSPORINAS_3_4)) return "ESBL";
        }
        return null;
    }

    /** HOSPITALAR quando a coleta foi a partir do 3o dia da internacao; null sem as datas. */
    public static String aquisicao(LocalDate admissao, LocalDate coleta) {
        if (admissao == null || coleta == null) return null;
        return ChronoUnit.DAYS.between(admissao, coleta) >= 2 ? HOSPITALAR : COMUNITARIA;
    }

    public record Isolado(Integer idpaciente, String microrganismo, LocalDate coleta, Map<String, String> testes) {}

    /** Antibiograma cumulativo: lista por microrganismo, do mais frequente ao menos. */
    public static List<Map<String, Object>> cumulativo(List<Isolado> isolados) {
        List<Isolado> ordenados = new ArrayList<>(isolados);
        ordenados.sort(Comparator.comparing(Isolado::coleta, Comparator.nullsLast(Comparator.naturalOrder())));
        Set<String> vistos = new HashSet<>();
        Map<String, String> nomes = new LinkedHashMap<>();
        Map<String, Integer> contagem = new LinkedHashMap<>();
        Map<String, Map<String, int[]>> porMicro = new LinkedHashMap<>();
        for (Isolado i : ordenados) {
            String chave = CcihRules.normalizar(i.microrganismo());
            if (chave.isEmpty() || !vistos.add(i.idpaciente() + "|" + chave)) continue;
            nomes.putIfAbsent(chave, i.microrganismo().trim());
            contagem.merge(chave, 1, Integer::sum);
            Map<String, int[]> atms = porMicro.computeIfAbsent(chave, k -> new TreeMap<>());
            if (i.testes() == null) continue;
            i.testes().forEach((atm, res) -> {
                int[] n = atms.computeIfAbsent(antimicrobiano(atm), k -> new int[2]);
                n[0]++;
                if ("S".equals(res)) n[1]++;
            });
        }
        List<Map<String, Object>> r = new ArrayList<>();
        for (String chave : contagem.keySet()) {
            List<Map<String, Object>> atms = new ArrayList<>();
            porMicro.get(chave).forEach((atm, n) -> {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("antimicrobiano", atm);
                a.put("testados", n[0]);
                a.put("sensiveis", n[1]);
                a.put("percentual", Math.round(n[1] * 1000.0 / n[0]) / 10.0);
                atms.add(a);
            });
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("microrganismo", nomes.get(chave));
            m.put("isolados", contagem.get(chave));
            m.put("cautela", contagem.get(chave) < MIN_ISOLADOS);
            m.put("antimicrobianos", atms);
            r.add(m);
        }
        r.sort(Comparator.comparing((Map<String, Object> m) -> (Integer) m.get("isolados")).reversed());
        return r;
    }
}
