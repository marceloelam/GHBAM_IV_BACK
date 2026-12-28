package br.com.iv.ccih;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Regras puras da CCIH (sem banco): catalogos, antimicrobianos restritos,
 * densidade de incidencia e alerta de surto. Testadas em CcihRulesTest.
 */
public final class CcihRules {

    private CcihRules() {
    }

    public static final String CASO_SUSPEITO = "SUSPEITO";
    public static final String CASO_CONFIRMADO = "CONFIRMADO";
    public static final String CASO_DESCARTADO = "DESCARTADO";

    public static final String ATM_PENDENTE = "PENDENTE";
    public static final String ATM_LIBERADO = "LIBERADO";
    public static final String ATM_NEGADO = "NEGADO";
    public static final String ATM_SUSPENSO = "SUSPENSO";

    /** Sitios de IRAS (criterios diagnosticos ANVISA). */
    public static final Map<String, String> SITIOS = new LinkedHashMap<>();
    /** Dispositivos (tipos de dispositivo_invasivo) que formam o denominador de cada sitio. */
    public static final Map<String, List<String>> DISPOSITIVOS_DO_SITIO = new LinkedHashMap<>();
    public static final Map<String, String> CRITERIOS = new LinkedHashMap<>();
    public static final Map<String, String> PERFIS_RESISTENCIA = new LinkedHashMap<>();
    public static final Map<String, String> ISOLAMENTOS = new LinkedHashMap<>();
    public static final Map<String, String> INDICACOES = new LinkedHashMap<>();

    static {
        SITIOS.put("IPCSL", "IPCS laboratorial associada a cateter central");
        SITIOS.put("IPCSC", "IPCS clinica associada a cateter central");
        SITIOS.put("PAV", "Pneumonia associada a ventilacao mecanica");
        SITIOS.put("ITU_AC", "ITU associada a cateter vesical");
        SITIOS.put("ISC_SUPERFICIAL", "Sitio cirurgico - incisional superficial");
        SITIOS.put("ISC_PROFUNDA", "Sitio cirurgico - incisional profunda");
        SITIOS.put("ISC_ORGAO", "Sitio cirurgico - orgao/cavidade");
        SITIOS.put("PNEUMONIA", "Pneumonia nao associada a ventilacao");
        SITIOS.put("ITU", "ITU nao associada a cateter");
        SITIOS.put("PELE", "Pele e partes moles");
        SITIOS.put("GASTRO", "Gastrointestinal (ex.: C. difficile)");
        SITIOS.put("OUTRA", "Outra");

        DISPOSITIVOS_DO_SITIO.put("IPCSL", List.of("CVC", "PICC"));
        DISPOSITIVOS_DO_SITIO.put("IPCSC", List.of("CVC", "PICC"));
        DISPOSITIVOS_DO_SITIO.put("PAV", List.of("TOT"));
        DISPOSITIVOS_DO_SITIO.put("ITU_AC", List.of("SVD"));

        CRITERIOS.put("LABORATORIAL", "Laboratorial (cultura/exame)");
        CRITERIOS.put("CLINICO", "Clinico");

        PERFIS_RESISTENCIA.put("SENSIVEL", "Sem multirresistencia");
        PERFIS_RESISTENCIA.put("CARBAPENEMASE", "Enterobacteria produtora de carbapenemase (KPC/NDM)");
        PERFIS_RESISTENCIA.put("ESBL", "Enterobacteria ESBL");
        PERFIS_RESISTENCIA.put("ACINETO_CR", "Acinetobacter resistente a carbapenemico");
        PERFIS_RESISTENCIA.put("PSEUDO_CR", "Pseudomonas resistente a carbapenemico");
        PERFIS_RESISTENCIA.put("MRSA", "S. aureus resistente a oxacilina (MRSA)");
        PERFIS_RESISTENCIA.put("VRE", "Enterococo resistente a vancomicina (VRE)");
        PERFIS_RESISTENCIA.put("CANDIDA_AURIS", "Candida auris");
        PERFIS_RESISTENCIA.put("OUTRO_MR", "Outro multirresistente");

        ISOLAMENTOS.put("CONTATO", "Precaucao de contato");
        ISOLAMENTOS.put("GOTICULAS", "Precaucao para goticulas");
        ISOLAMENTOS.put("AEROSSOIS", "Precaucao para aerossois");
        ISOLAMENTOS.put("CONTATO_GOTICULAS", "Contato + goticulas");
        ISOLAMENTOS.put("CONTATO_AEROSSOIS", "Contato + aerossois");
        ISOLAMENTOS.put("PROTETOR", "Isolamento protetor (imunossuprimido)");

        INDICACOES.put("EMPIRICO", "Empirico (sem cultura ainda)");
        INDICACOES.put("TERAPEUTICO", "Dirigido por cultura");
        INDICACOES.put("PROFILAXIA", "Profilaxia");
    }

    /**
     * Antimicrobianos de uso restrito (liberacao pela CCIH). Mesma lista do
     * frontend (ccihRestritos.js): carbapenemicos, polimixinas, glicopeptideos,
     * oxazolidinona, lipopeptideo, glicilciclina, novos betalactamicos e
     * antifungicos de amplo espectro.
     */
    public static final List<String> ANTIMICROBIANOS_RESTRITOS = List.of(
            "MEROPENEM", "IMIPENEM", "ERTAPENEM", "DORIPENEM",
            "POLIMIXINA", "COLISTINA", "COLISTIMETATO",
            "VANCOMICINA", "TEICOPLANINA", "LINEZOLIDA", "DAPTOMICINA", "TIGECICLINA",
            "AVIBACTAM", "CEFTOLOZANO", "CEFIDEROCOL",
            "MICAFUNGINA", "CASPOFUNGINA", "ANIDULAFUNGINA", "VORICONAZOL", "ISAVUCONAZOL",
            "ANFOTERICINA B LIPOSSOMAL", "ANFOTERICINA LIPOSSOMAL", "ANFOTERICINA B COMPLEXO LIPIDICO");

    public static String normalizar(String valor) {
        if (valor == null) return "";
        String semAcento = Normalizer.normalize(valor, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return semAcento.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    public static boolean antimicrobianoRestrito(String medicamento) {
        String nome = normalizar(medicamento);
        if (nome.isEmpty()) return false;
        return ANTIMICROBIANOS_RESTRITOS.stream().anyMatch(nome::contains);
    }

    /** Codigo de um catalogo, ou excecao com a mensagem para o usuario. */
    public static String codigo(Map<String, ?> catalogo, String valor, String campo) {
        String c = normalizar(valor);
        if (!catalogo.containsKey(c)) {
            throw new IllegalArgumentException(campo + " invalido.");
        }
        return c;
    }

    /** Casos por 1.000 dispositivos-dia, com uma casa decimal; null sem denominador. */
    public static Double densidade(long casos, long dispositivosDia) {
        if (dispositivosDia <= 0) return null;
        return Math.round(casos * 10000.0 / dispositivosDia) / 10.0;
    }

    public static int diasValidos(Integer dias, int maximo) {
        if (dias == null || dias < 1 || dias > maximo) {
            throw new IllegalArgumentException("Informe de 1 a " + maximo + " dias.");
        }
        return dias;
    }

    /** Ultimo dia coberto pela liberacao, contando o dia da decisao. */
    public static LocalDate liberadoAte(LocalDate inicio, int dias) {
        return inicio.plusDays(dias - 1L);
    }

    /** Caso resumido para o alerta de surto (so os campos que a regra usa). */
    public record CasoSurto(long id, String setor, String sitio, String microrganismo, LocalDate data) {
    }

    public static final int JANELA_SURTO_DIAS = 14;

    /**
     * Possivel surto (para a CCIH investigar, nao conclusao): no mesmo setor,
     * dentro de 14 dias, 2 ou mais casos com o mesmo microrganismo, ou 3 ou
     * mais casos do mesmo sitio. Casos descartados nao entram (filtrar antes).
     */
    public static List<Map<String, Object>> alertasSurto(List<CasoSurto> casos) {
        List<Map<String, Object>> alertas = new ArrayList<>();
        if (casos == null || casos.isEmpty()) return alertas;
        Map<String, List<CasoSurto>> porMicro = new LinkedHashMap<>();
        Map<String, List<CasoSurto>> porSitio = new LinkedHashMap<>();
        for (CasoSurto c : casos) {
            if (c.data() == null) continue;
            String setor = normalizar(c.setor()).isEmpty() ? "SEM SETOR" : normalizar(c.setor());
            String micro = normalizar(c.microrganismo());
            if (!micro.isEmpty()) {
                porMicro.computeIfAbsent(setor + "|" + micro, k -> new ArrayList<>()).add(c);
            }
            porSitio.computeIfAbsent(setor + "|" + normalizar(c.sitio()), k -> new ArrayList<>()).add(c);
        }
        porMicro.forEach((chave, lista) -> adicionarSeAgrupado(alertas, chave, lista, 2, "MICRORGANISMO"));
        porSitio.forEach((chave, lista) -> adicionarSeAgrupado(alertas, chave, lista, 3, "SITIO"));
        return alertas;
    }

    private static void adicionarSeAgrupado(List<Map<String, Object>> alertas, String chave, List<CasoSurto> lista,
            int minimo, String tipo) {
        if (lista.size() < minimo) return;
        List<CasoSurto> ordenados = new ArrayList<>(lista);
        ordenados.sort(Comparator.comparing(CasoSurto::data));
        // Maior grupo que cabe numa janela de 14 dias (janela deslizante).
        int melhorInicio = 0;
        int melhorFim = 0;
        int inicio = 0;
        for (int fim = 0; fim < ordenados.size(); fim++) {
            while (ChronoUnit.DAYS.between(ordenados.get(inicio).data(), ordenados.get(fim).data()) >= JANELA_SURTO_DIAS) {
                inicio++;
            }
            if (fim - inicio > melhorFim - melhorInicio) {
                melhorInicio = inicio;
                melhorFim = fim;
            }
        }
        int quantidade = melhorFim - melhorInicio + 1;
        if (quantidade < minimo) return;
        String[] partes = chave.split("\\|", 2);
        List<Long> ids = ordenados.subList(melhorInicio, melhorFim + 1).stream().map(CasoSurto::id).toList();
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("tipo", tipo);
        a.put("setor", partes[0]);
        a.put("agente", "SITIO".equals(tipo) ? SITIOS.getOrDefault(partes[1], partes[1]) : partes[1]);
        a.put("casos", quantidade);
        a.put("de", ordenados.get(melhorInicio).data());
        a.put("ate", ordenados.get(melhorFim).data());
        a.put("ids", ids);
        alertas.add(a);
    }
}
