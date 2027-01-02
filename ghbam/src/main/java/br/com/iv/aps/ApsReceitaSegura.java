package br.com.iv.aps;

import static br.com.iv.aps.ApsConfiguracaoService.str;
import static br.com.iv.aps.ApsDb.p;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import br.com.iv.cdss.dto.CdssAlertDto;
import br.com.iv.cdss.dto.CdssAvaliacaoPrescricaoRequest;
import br.com.iv.cdss.service.CdssService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Confere a receita do SOAP do G-PEC com o MESMO motor da prescricao do hospital (alergia, interacao,
 * duplicidade, dose maxima, pediatria, idoso) e acrescenta gestacao, que o motor do hospital nao recebe.
 * So avisa: nunca impede a finalizacao. A decisao e' do profissional.
 */
@ApplicationScoped
public class ApsReceitaSegura {

    /** Avisos internos do motor que nao ajudam quem prescreve na UBS. */
    private static final Set<String> FORA = Set.of("CDSS_BULARIO_REGRA_PENDENTE", "CDSS_ALTA_VIGILANCIA", "CDSS_MEDICAMENTO_AUSENTE");

    private static final Pattern MASSA = Pattern.compile("\\d+(?:[.,]\\d+)?\\s*(?:mcg|ug|mg|g)\\b", Pattern.CASE_INSENSITIVE);
    /** Concentracao por unidade solida: "500 mg". "50 mg/ml", "5 %" e associacoes ficam de fora. */
    private static final Pattern CONCENTRACAO = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(mcg|mg|g)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIDADES = Pattern.compile("^(\\d+(?:[.,]\\d+)?|meio|meia|um|uma|dois|duas)\\s*(?:comprimid|comp\\b|cp\\b|cap|dragea|drg|$)");

    @Inject
    ApsDb db;

    @Inject
    CdssService cdss;

    /**
     * @param medicamentos itens do SOAP (nome, dose, doseFrequenciaTipo...)
     * @param pesoInformado peso digitado no atendimento; sem ele vale a ultima medicao recente
     * @param gestante marcado como pre-natal no atendimento; a gestacao ativa do prontuario tambem conta
     */
    public Map<String, Object> conferir(Long idCidadao, Long idAtendimento, List<Map<String, Object>> medicamentos,
            Double pesoInformado, boolean gestante) {
        Map<String, Object> c = db.one("SELECT id, id_paciente, data_nascimento FROM aps_cidadao WHERE id = :id", p("id", idCidadao));
        if (c == null) {
            throw new IllegalArgumentException("Cidadao nao encontrado.");
        }
        Integer idade = idade(c.get("data_nascimento"));
        Double peso = pesoInformado != null && pesoInformado > 0 ? pesoInformado : ultimoPeso(idCidadao, idade);
        boolean gravida = gestante || db.one("SELECT id FROM aps_gestacao WHERE id_cidadao = :id AND status = 'ATIVA' LIMIT 1",
                p("id", idCidadao)) != null;
        List<String> alergias = db.list("""
                SELECT descricao FROM aps_problema
                WHERE id_cidadao = :id AND tipo = 'ALERGIA' AND situacao <> 2 AND descricao IS NOT NULL
                """, p("id", idCidadao)).stream().map(m -> String.valueOf(m.get("descricao"))).toList();

        List<String> nomes = medicamentos.stream().map(m -> str(m.get("nome"))).toList();
        List<String> anteriores = new ArrayList<>(continuos(idCidadao, idAtendimento, nomes));
        List<Map<String, Object>> alertas = new ArrayList<>();
        for (int i = 0; i < medicamentos.size(); i++) {
            String nome = nomes.get(i);
            if (nome == null) {
                continue;
            }
            CdssAvaliacaoPrescricaoRequest r = new CdssAvaliacaoPrescricaoRequest();
            r.setIdpaciente(c.get("id_paciente") instanceof Number n ? n.intValue() : null);
            r.setMedicamento(nomeLimpo(nome));
            r.setDose(doseEmMassa(nome, str(medicamentos.get(i).get("dose"))));
            r.setFrequencia(frequencia(medicamentos.get(i)));
            r.setPesoKg(peso);
            r.setIdadeAnos(idade);
            r.setAlergias(new ArrayList<>(alergias));
            // So os itens anteriores: cada par de medicamentos gera um aviso, nao dois.
            r.setMedicamentosAtuais(new ArrayList<>(anteriores));
            Set<String> vistos = new LinkedHashSet<>();
            for (CdssAlertDto a : cdss.avaliarPrescricao(r).getAlertas()) {
                if (!FORA.contains(a.getCodigo()) && vistos.add(a.getCodigo() + "|" + a.getMensagem())) {
                    alertas.add(alerta(i, nome, a.getCodigo(), a.getSeveridade(), a.getTitulo(), a.getMensagem(), a.getRecomendacao()));
                }
            }
            if (gravida) {
                Gestacao g = riscoNaGestacao(nome);
                if (g != null) {
                    alertas.add(alerta(i, nome, "APS_GESTACAO", g.severidade(), "Gestante: confira este medicamento", g.motivo(),
                            "Confirme a indicação ou escolha uma alternativa segura na gestação."));
                }
            }
            anteriores.add(nomeLimpo(nome));
        }
        alertas.sort(java.util.Comparator.comparingInt(a -> switch (String.valueOf(a.get("severidade"))) {
            case "CRITICAL" -> 0;
            case "MAJOR" -> 1;
            default -> 2;
        }));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("alertas", alertas);
        out.put("gestante", gravida);
        out.put("pesoUsado", peso);
        return out;
    }

    private static Map<String, Object> alerta(int indice, String medicamento, String codigo, String severidade, String titulo,
            String mensagem, String recomendacao) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("indice", indice);
        m.put("medicamento", nomeLimpo(medicamento));
        m.put("codigo", codigo);
        m.put("severidade", severidade);
        m.put("titulo", titulo);
        m.put("mensagem", mensagem);
        m.put("recomendacao", recomendacao);
        return m;
    }

    /** Uso continuo receitado no G-PEC nos ultimos 6 meses e que nao esta sendo renovado nesta receita. */
    private List<String> continuos(Long idCidadao, Long idAtendimento, List<String> naReceita) {
        Set<String> renovados = new LinkedHashSet<>();
        naReceita.forEach(n -> renovados.add(principio(n)));
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, Object> a : db.list("""
                SELECT dados -> 'medicamentos' AS medicamentos FROM aps_atendimento
                WHERE id_cidadao = :c AND status = 'FINALIZADO' AND id <> :a
                  AND inicio >= CURRENT_DATE - INTERVAL '6 months'
                ORDER BY inicio DESC
                """, p("c", idCidadao, "a", idAtendimento == null ? 0L : idAtendimento))) {
            if (a.get("medicamentos") instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("usoContinuo")) && m.get("nome") != null
                            && !renovados.contains(principio(String.valueOf(m.get("nome"))))) {
                        out.add(nomeLimpo(String.valueOf(m.get("nome"))));
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** Peso de crianca envelhece rapido: 3 meses; adulto, 12 meses. */
    private Double ultimoPeso(Long idCidadao, Integer idade) {
        int meses = idade != null && idade < 18 ? 3 : 12;
        Map<String, Object> m = db.one("""
                SELECT peso FROM aps_medicao WHERE id_cidadao = :c AND peso IS NOT NULL AND data_hora >= CAST(:desde AS date)
                ORDER BY data_hora DESC LIMIT 1
                """, p("c", idCidadao, "desde", LocalDate.now().minusMonths(meses)));
        return m == null ? null : ApsDomicilioService.dbl(m.get("peso"));
    }

    static Integer idade(Object nascimento) {
        try {
            return nascimento == null ? null : Period.between(LocalDate.parse(String.valueOf(nascimento).substring(0, 10)), LocalDate.now()).getYears();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** O SOAP guarda "Amoxicilina 500 mg (Cápsula · Cápsula)": tira a forma farmaceutica. */
    static String nomeLimpo(String nome) {
        return nome == null ? "" : nome.replaceAll("\\s*\\(.*$", "").trim();
    }

    static String principio(String nome) {
        return normalizar(nomeLimpo(nome)).replaceAll("\\s*\\d.*$", "").trim();
    }

    /**
     * "2 comprimidos" de "Paracetamol 750 mg" vira "1500 mg", que e' o que o motor sabe comparar. Dose ja em massa
     * passa igual; ml, gotas e associacoes ("500 mg + 125 mg") ficam como estao, sem chute.
     */
    static String doseEmMassa(String nome, String dose) {
        if (dose == null || MASSA.matcher(dose).find()) {
            return dose;
        }
        String limpo = nomeLimpo(nome);
        Matcher conc = CONCENTRACAO.matcher(limpo);
        Matcher un = UNIDADES.matcher(normalizar(dose));
        if (limpo.contains("+") || !conc.find() || !un.find()) {
            return dose;
        }
        double quantidade = switch (un.group(1)) {
            case "meio", "meia" -> 0.5;
            case "um", "uma" -> 1;
            case "dois", "duas" -> 2;
            default -> Double.parseDouble(un.group(1).replace(',', '.'));
        };
        double total = quantidade * Double.parseDouble(conc.group(1).replace(',', '.'));
        return (total == Math.rint(total) ? String.valueOf((long) total) : String.valueOf(total)) + " " + conc.group(2).toLowerCase(Locale.ROOT);
    }

    /** Posologia do SOAP em texto que o motor entende; vazio quando nao da' para afirmar as tomadas por dia. */
    static String frequencia(Map<String, Object> m) {
        if (Boolean.TRUE.equals(m.get("doseUnica"))) {
            return "1x ao dia";
        }
        String tipo = str(m.get("doseFrequenciaTipo"));
        String valor = str(m.get("doseFrequencia"));
        if (valor == null) {
            return "";
        }
        if (tipo == null || "3".equals(tipo)) {
            return valor.matches("\\d{1,2}") ? valor + "/" + valor + "h" : "";
        }
        // Periodo: unidade 1 = dia. "3 vezes a cada 1 dia" = 3x ao dia; outros periodos nao viram dose diaria.
        boolean porDia = "1".equals(str(m.get("doseFrequenciaUnidadeMedida")))
                && (str(m.get("doseFrequenciaQuantidade")) == null || "1".equals(str(m.get("doseFrequenciaQuantidade"))));
        if (!porDia) {
            return "";
        }
        return "2".equals(tipo) ? (valor.matches("\\d{1,2}") ? valor + "x ao dia" : "") : "1x ao dia";
    }

    record Gestacao(String severidade, String motivo) {
    }

    private record RegraGestacao(Pattern nomes, String severidade, String motivo) {
    }

    private static RegraGestacao regra(String nomes, String severidade, String motivo) {
        return new RegraGestacao(Pattern.compile("\\b(?:" + nomes + ")"), severidade, motivo);
    }

    /** Lista curta, so do que bula/protocolo desaconselha na gestacao. Nao estar aqui NAO quer dizer seguro. */
    private static final List<RegraGestacao> GESTACAO = List.of(
            regra("isotretinoina|acitretina|talidomida|lenalidomida|metotrexato|leflunomida|micofenolato|ribavirina", "CRITICAL",
                    "Contraindicado na gestação: risco alto de malformação ou perda fetal."),
            regra("misoprostol", "CRITICAL", "Provoca contração uterina: contraindicado fora de indicação obstétrica."),
            regra("valproato|acido valproico|divalproato|topiramato", "CRITICAL",
                    "Anticonvulsivante com risco conhecido de malformação. Não suspenda de forma abrupta: avalie a troca com o especialista."),
            regra("varfarina", "CRITICAL", "Atravessa a placenta: risco de malformação e sangramento fetal."),
            regra("captopril|enalapril|lisinopril|ramipril|perindopril|benazepril|losartana|valsartana|candesartana|olmesartana|telmisartana|irbesartana|alisquireno",
                    "CRITICAL", "Anti-hipertensivo contraindicado na gestação: risco de lesão renal e morte fetal."),
            regra("doxiciclina|tetraciclina|minociclina", "MAJOR", "Tetraciclina: afeta dentes e ossos do feto, principalmente após o 4º mês."),
            regra("ciprofloxacino|levofloxacino|norfloxacino|moxifloxacino|ofloxacino", "MAJOR", "Quinolona: em geral evitada na gestação quando há alternativa."),
            regra("ibuprofeno|diclofenaco|naproxeno|nimesulida|cetoprofeno|piroxicam|meloxicam|cetorolaco|indometacina", "MAJOR",
                    "Anti-inflamatório: evitar na gestação, sobretudo a partir de 20 semanas (rim do feto, líquido amniótico e canal arterial)."),
            regra("carbamazepina|fenitoina|fenobarbital|litio|carbonato de litio", "MAJOR",
                    "Exige avaliação de risco e benefício na gestação. Não suspenda de forma abrupta: avalie com o especialista."),
            regra("finasterida|dutasterida|testosterona|nandrolona", "CRITICAL", "Hormonal contraindicado na gestação: afeta o desenvolvimento genital do feto."),
            regra("sinvastatina|atorvastatina|rosuvastatina|pravastatina", "MAJOR", "Estatina: em geral suspensa na gestação."),
            regra("atenolol", "MAJOR", "Associado a restrição de crescimento fetal: há alternativas preferidas na gestação."));

    static Gestacao riscoNaGestacao(String medicamento) {
        String n = normalizar(nomeLimpo(medicamento));
        for (RegraGestacao r : GESTACAO) {
            if (r.nomes().matcher(n).find()) {
                return new Gestacao(r.severidade(), r.motivo());
            }
        }
        return null;
    }

    private static String normalizar(String s) {
        return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }
}
