package br.com.iv.ccih;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Perfis de multirresistencia da marcacao permanente (V316). Todos levam precaucao de contato
 * (ANVISA, Medidas de prevencao de IRAS; CDC MDRO 2006) e a marcacao so sai por decisao da CCIH.
 */
public final class CcihColonizacaoRules {

    public static final Map<String, String> PERFIS = new LinkedHashMap<>();
    public static final Map<String, String> SIGLAS = new LinkedHashMap<>();

    public static final String PRECAUCAO = "CONTATO";
    public static final int MOTIVO_MINIMO = 10;
    public static final int MAX_PACIENTES_ALERTA = 300;

    static {
        perfil("ERC", "ERC/KPC", "Enterobactéria resistente a carbapenêmicos (KPC, NDM, OXA-48)");
        perfil("MRSA", "MRSA", "Staphylococcus aureus resistente à oxacilina (MRSA)");
        perfil("VRE", "VRE", "Enterococo resistente à vancomicina (VRE)");
        perfil("ACB_MR", "Acinetobacter MR", "Acinetobacter baumannii resistente a carbapenêmicos");
        perfil("PSA_MR", "Pseudomonas MR", "Pseudomonas aeruginosa resistente a carbapenêmicos");
        perfil("ESBL", "ESBL", "Enterobactéria produtora de ESBL");
        perfil("CDIFF", "C. difficile", "Clostridioides difficile");
        perfil("CAURIS", "C. auris", "Candida auris");
        perfil("OUTRO", "MR", "Outro microrganismo multirresistente");
    }

    private CcihColonizacaoRules() {
    }

    private static void perfil(String codigo, String sigla, String rotulo) {
        PERFIS.put(codigo, rotulo);
        SIGLAS.put(codigo, sigla);
    }

    public static String sigla(String perfil) {
        return SIGLAS.getOrDefault(perfil, perfil);
    }

    /** "ERC/KPC, MRSA" na ordem do catalogo, sem repetir. */
    public static String siglas(Collection<String> perfis) {
        return PERFIS.keySet().stream().filter(perfis::contains).map(CcihColonizacaoRules::sigla)
                .collect(Collectors.joining(", "));
    }

    /** Motivo da precaucao aberta sozinha na reinternacao. */
    public static String motivoPrecaucao(Collection<String> perfis) {
        return "Colonizado/infectado por " + siglas(perfis)
                + " (marcação permanente da CCIH): precaução de contato aberta na internação.";
    }
}
