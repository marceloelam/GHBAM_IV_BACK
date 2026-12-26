package br.com.iv.cdss.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * Ultimos exames do paciente que entram nos escores de risco cronico (Framingham, KDIGO): colesterol total, HDL,
 * creatinina serica e relacao albumina/creatinina na urina. So leitura dos itens estruturados do laudo (extraidos do
 * PDF no lancamento); o PDF em si (MinIO) nao e lido aqui.
 *
 * Conservador como o calculo de TFG do CDSS: so aceita o exame reconhecido (LOINC ou nome exato) e na unidade da
 * formula (mg/dL; mg/g na albuminuria). Unidade diferente ou valor fora do plausivel fica de fora - o profissional
 * digita. Laudo sem item estruturado nao aparece.
 */
@ApplicationScoped
public class LaboratorioEscoresRisco {

    /** Exame aceito: chave usada pela tela, LOINCs, nomes normalizados, unidades aceitas e faixa plausivel. */
    record Exame(String chave, Set<String> loinc, Set<String> nomes, Set<String> unidades, double minimo, double maximo) {
    }

    public static final String ORIGEM_HOSPITAL = "Laboratório do hospital";
    public static final String ORIGEM_GPEC = "Resultado registrado no G-PEC";

    /** Linha lida do banco: um exame de um laudo (hospital) ou um resultado do SOAP (G-PEC). */
    public record Linha(int idpedidoresultado, int bam, String data, String nomeExame, String loinc, String valor,
            String unidade, String origem) {
        public Linha(int idpedidoresultado, int bam, String data, String nomeExame, String loinc, String valor,
                String unidade) {
            this(idpedidoresultado, bam, data, nomeExame, loinc, valor, unidade, ORIGEM_HOSPITAL);
        }
    }

    static final List<Exame> EXAMES = List.of(
            new Exame("colesterolTotal", Set.of("2093-3"), Set.of("colesterol total", "colesterol total serico", "dosagem de colesterol total"),
                    Set.of("mg dl"), 50, 700),
            new Exame("hdl", Set.of("2085-9"),
                    Set.of("hdl", "hdl colesterol", "colesterol hdl", "hdl c", "colesterol hdl c", "dosagem de colesterol hdl"), Set.of("mg dl"), 5, 200),
            new Exame("creatinina", Set.of("2160-0"), Set.of("creatinina", "creatinina serica", "creatinina no soro", "dosagem de creatinina"),
                    Set.of("mg dl"), 0.1, 20),
            new Exame("albuminuria", Set.of("9318-7", "14959-1"),
                    Set.of("relacao albumina creatinina", "relacao albumina creatinina urinaria",
                            "relacao albumina creatinina na urina", "albumina creatinina urina",
                            "razao albumina creatinina", "rac"),
                    Set.of("mg g", "mg g creatinina", "mg g de creatinina"), 0, 10000));

    @Inject
    EntityManager em;

    /** Mais recente de cada exame do paciente (todos os BAMs, como o resto do Prontuario Completo). */
    public Map<String, Map<String, Object>> doPaciente(int idpaciente) {
        return escolher(linhasDoPaciente(idpaciente));
    }

    /**
     * Cidadao do G-PEC: resultados de exames dos atendimentos finalizados (nome SIGTAP + valor; o e-SUS registra
     * esses exames em mg/dL) e, se o cidadao estiver ligado a um paciente do hospital, o laboratorio dele. Fica o mais
     * recente por data. Albuminuria do G-PEC nao entra: o resultado nao traz unidade (mg/L x mg/g).
     */
    public Map<String, Map<String, Object>> doCidadao(long idCidadao) {
        List<Linha> linhas = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Object[]> aps = em.createNativeQuery("""
                SELECT COALESCE(NULLIF(r ->> 'dataResultado',''), CAST(CAST(a.inicio AS date) AS text)), r ->> 'nome',
                       r -> 'resultadoExame' -> 0 ->> 'valorResultado'
                FROM aps_atendimento a
                CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(a.dados -> 'resultadosExames') = 'array'
                     THEN a.dados -> 'resultadosExames' ELSE CAST('[]' AS jsonb) END) r
                WHERE a.id_cidadao = :id AND a.status = 'FINALIZADO'
                ORDER BY a.inicio DESC
                LIMIT 500""").setParameter("id", idCidadao).getResultList();
        for (Object[] r : aps) {
            linhas.add(new Linha(0, 0, texto(r[0]), texto(r[1]), null, texto(r[2]), "mg/dL", ORIGEM_GPEC));
        }
        @SuppressWarnings("unchecked")
        List<Object> paciente = em.createNativeQuery("SELECT id_paciente FROM aps_cidadao WHERE id = :id AND id_paciente IS NOT NULL")
                .setParameter("id", idCidadao).getResultList();
        if (!paciente.isEmpty() && paciente.get(0) instanceof Number n) {
            linhas.addAll(linhasDoPaciente(n.intValue()));
        }
        return escolher(maisRecentePrimeiro(linhas));
    }

    /** Ordena por data (desc) sem desfazer a ordem original entre linhas da mesma data. */
    static List<Linha> maisRecentePrimeiro(List<Linha> linhas) {
        List<Linha> ordenadas = new ArrayList<>(linhas);
        ordenadas.sort(Comparator.comparing((Linha l) -> chaveData(l.data())).reversed());
        return ordenadas;
    }

    /** aaaa-MM-dd, aaaa/MM/dd ou dd/MM/aaaa viram aaaaMMdd para comparar; outro formato fica por ultimo. */
    static String chaveData(String data) {
        String d = data == null ? "" : data.trim();
        java.util.regex.Matcher iso = java.util.regex.Pattern.compile("^(\\d{4})[-/](\\d{2})[-/](\\d{2})").matcher(d);
        if (iso.find()) return iso.group(1) + iso.group(2) + iso.group(3);
        java.util.regex.Matcher br = java.util.regex.Pattern.compile("^(\\d{2})/(\\d{2})/(\\d{4})").matcher(d);
        if (br.find()) return br.group(3) + br.group(2) + br.group(1);
        return "";
    }

    private List<Linha> linhasDoPaciente(int idpaciente) {
        @SuppressWarnings("unchecked")
        List<Object[]> linhas = em.createNativeQuery("""
                SELECT p.idpedidoresultado, p.bam, COALESCE(NULLIF(p.data_coleta,''), p.dt), i.nome_exame, i.codigo_loinc,
                       i.valor, i.unidade_medida
                FROM pedidoresultadolaboratorio p
                JOIN bam b ON b.idbam = p.bam
                JOIN pedidoresultadolaboratorio_item i ON i.idpedidoresultado = p.idpedidoresultado
                WHERE b.paciente_idpaciente = :idp
                ORDER BY p.idpedidoresultado DESC, i.ordem
                LIMIT 2000""").setParameter("idp", idpaciente).getResultList();
        return linhas.stream().map(r -> new Linha(inteiro(r[0]), inteiro(r[1]), texto(r[2]), texto(r[3]),
                texto(r[4]), texto(r[5]), texto(r[6]))).toList();
    }

    /** Linhas em ordem do mais recente: fica a primeira aceita de cada exame. */
    static Map<String, Map<String, Object>> escolher(List<Linha> linhas) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Linha l : linhas) {
            Exame exame = identificar(l.nomeExame(), l.loinc());
            if (exame == null || out.containsKey(exame.chave())) continue;
            String unidade = normalizar(l.unidade());
            if (!exame.unidades().contains(unidade)) continue; // sem unidade ou outra unidade: nao converte
            Double numero = ValoresCriticosLaboratorio.lerNumero(l.valor(), false);
            if (numero == null || numero < exame.minimo() || numero > exame.maximo()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("valor", numero);
            item.put("unidade", l.unidade());
            item.put("exame", l.nomeExame());
            item.put("data", l.data());
            item.put("bam", l.bam());
            item.put("idpedidoresultado", l.idpedidoresultado());
            item.put("origem", l.origem());
            out.put(exame.chave(), item);
        }
        return out;
    }

    static Exame identificar(String nomeExame, String loinc) {
        String codigo = loinc == null ? "" : loinc.trim();
        if (!codigo.isBlank()) {
            // LOINC de outro exame (ex.: creatinina urinaria 2161-8) nunca cai no nome.
            return EXAMES.stream().filter(e -> e.loinc().contains(codigo)).findFirst().orElse(null);
        }
        String nome = normalizar(nomeExame);
        return EXAMES.stream().filter(e -> e.nomes().contains(nome)).findFirst().orElse(null);
    }

    static String normalizar(String s) {
        if (s == null) return "";
        String sem = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return sem.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String texto(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    private static int inteiro(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
