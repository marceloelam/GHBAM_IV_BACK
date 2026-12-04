package br.com.iv.cdss.service;

import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import br.com.iv.entity.ProntuarioClinicoItem;
import br.com.iv.repository.ProntuarioClinicoItemRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * "O que o sistema percebeu" em um BAM: cruza sinais vitais, prescricao, evolucoes, pedidos
 * de exame e alergias e aponta o que um segundo observador notaria - hipoglicemia com insulina,
 * hipotensao com anti-hipertensivo, antibiotico prolongado, sintoma repetido sem investigacao,
 * contradicao entre o texto e o que foi medido.
 *
 * Regras fixas e auditaveis (sem IA): cada achado traz os registros que o sustentam, com data.
 * Nunca diagnostica nem prescreve; sugere o que conferir. So leitura.
 * As janelas contam a partir do registro mais recente do BAM, para o achado nao "sumir"
 * quando o paciente ja saiu e o profissional revisa o atendimento depois.
 */
@ApplicationScoped
public class AchadosClinicosService {
    static final int JANELA_HORAS = 72;
    static final int JANELA_SINTOMA_DIAS = 7;
    static final int DIAS_ANTIBIOTICO = 7;
    static final int MAX_EVIDENCIAS = 4;

    private static final DateTimeFormatter BR_HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private static final DateTimeFormatter BR_DIA = DateTimeFormatter.ofPattern("dd/MM");

    static final Pattern INSULINA = Pattern.compile("\\b(INSULINA)\\b");
    static final Pattern ANTI_HIPERTENSIVO = Pattern.compile("\\b(LOSARTANA|CAPTOPRIL|ENALAPRIL|ANLODIPINO|ANLODIPINA|"
            + "HIDROCLOROTIAZIDA|FUROSEMIDA|CARVEDILOL|ATENOLOL|PROPRANOLOL|METOPROLOL|HIDRALAZINA|CLONIDINA|"
            + "NIFEDIPINO|ESPIRONOLACTONA|VALSARTANA|METILDOPA|NITROPRUSSIATO|NITROGLICERINA|INDAPAMIDA)\\b");
    static final Pattern ANTIBIOTICO = Pattern.compile("\\b(CEFTRIAXONA|CEFEPIME|MEROPENEM|PIPERACILINA|VANCOMICINA|"
            + "CIPROFLOXACINO|LEVOFLOXACINO|MOXIFLOXACINO|AMOXICILINA|AMPICILINA|CLINDAMICINA|METRONIDAZOL|AZITROMICINA|"
            + "CLARITROMICINA|CEFAZOLINA|OXACILINA|GENTAMICINA|AMICACINA|POLIMIXINA|TEICOPLANINA|LINEZOLIDA|"
            + "SULFAMETOXAZOL|ERTAPENEM|IMIPENEM|CEFALOTINA|CEFTAZIDIMA|CEFUROXIMA|TIGECICLINA|DAPTOMICINA)\\b");

    /** Sintoma -> regex (texto ja sem acento, minusculo) e exames que costumam investiga-lo. */
    record Sintoma(String nome, String regex, List<String> exames, String investigacao) { }

    static final List<Sintoma> SINTOMAS = List.of(
            new Sintoma("Dispneia", "dispneia|desconforto respiratorio|falta de ar", List.of("TORAX", "GASOMETRIA"),
                    "RX de tórax ou gasometria"),
            new Sintoma("Dor torácica", "dor toracica|precordialgia|dor no peito", List.of("TROPONINA", "ECG", "ELETROCARDIO"),
                    "troponina ou ECG"),
            new Sintoma("Dor abdominal", "dor abdominal|abdome doloroso|epigastralgia",
                    List.of("ABDOM", "AMILASE", "LIPASE", "USG", "ULTRASSON"), "imagem de abdome, amilase ou lipase"),
            new Sintoma("Sangramento", "sangramento|melena|hematoquezia|hematemese|hemorragia",
                    List.of("HEMOGRAMA", "HEMOGLOBINA", "COAGULOGRAMA", "TAP", "PROTROMBINA"), "hemograma ou coagulograma"),
            new Sintoma("Confusão / rebaixamento", "confus[ao]|desorientad|rebaixamento|sonolent",
                    List.of("SODIO", "GLICOSE", "CRANIO", "TOMOGRAFIA"), "sódio, glicemia ou imagem de crânio"),
            new Sintoma("Vômitos", "vomito|emese", List.of("POTASSIO", "SODIO"), "eletrólitos"),
            new Sintoma("Diarreia", "diarreia", List.of("POTASSIO", "SODIO"), "eletrólitos"),
            new Sintoma("Edema", "edema|anasarca", List.of("ALBUMINA", "CREATININA", "UREIA"), "albumina ou função renal"),
            new Sintoma("Febre", "febre|febril|hipertermia", List.of(), ""));

    private static final String NEGACAO = "\\b(nega|sem|ausencia de|nao apresenta|nao refere|nao ha)\\s+(\\S+\\s+){0,2}";

    @Inject
    EntityManager em;

    @Inject
    ProntuarioClinicoItemRepository prontuarioRepository;

    record Afericao(LocalDateTime quando, Double tax, Double pas, Double fc, Double spo, Double hgt) { }

    record ItemPrescricao(LocalDateTime quando, String texto) { }

    record Evolucao(LocalDate dia, String texto) { }

    public Map<String, Object> analisar(int idbam) {
        Integer idpaciente = pacienteDoBam(idbam);
        if (idpaciente == null) {
            throw new IllegalArgumentException("BAM não encontrado.");
        }
        return montar(idbam, afericoes(idbam), prescricao(idbam), evolucoes(idbam), exames(idbam), alergias(idpaciente));
    }

    static Map<String, Object> montar(int idbam, List<Afericao> afericoes, List<ItemPrescricao> prescricao,
            List<Evolucao> evolucoes, List<String> exames, List<String> alergias) {
        LocalDateTime referencia = referencia(afericoes, prescricao, evolucoes);
        List<Map<String, Object>> achados = new ArrayList<>();
        if (referencia != null) {
            LocalDateTime desde = referencia.minusHours(JANELA_HORAS);
            List<Afericao> recentes = afericoes.stream().filter(a -> !a.quando().isBefore(desde)).toList();
            glicemia(recentes, prescricao, achados);
            hipotensao(recentes, prescricao, achados);
            oxigenacao(recentes, achados);
            taquicardia(recentes, achados);
            febreMedida(recentes, prescricao, achados);
            antibioticoProlongado(prescricao, referencia, achados);
            alergiaNaPrescricao(alergias, prescricao, referencia, achados);
            sintomasRepetidos(evolucoes, afericoes, exames, referencia, achados);
            evolucaoRepetida(evolucoes, achados);
        }
        achados.sort(Comparator.comparingInt(a -> peso(String.valueOf(a.get("nivel")))));

        Map<String, Object> analisados = new LinkedHashMap<>();
        analisados.put("afericoes", afericoes.size());
        analisados.put("itensPrescricao", prescricao.size());
        analisados.put("evolucoes", evolucoes.size());
        analisados.put("pedidosExame", exames.size());
        analisados.put("alergias", alergias.size());

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("idbam", idbam);
        r.put("referencia", referencia == null ? null : referencia.format(BR_HORA));
        r.put("analisados", analisados);
        r.put("achados", achados);
        r.put("aviso", "Apoio à decisão: os achados vêm de regras fixas sobre o que está registrado. "
                + "Não são diagnóstico; confirme com a avaliação do paciente.");
        return r;
    }

    // ---------------------------------------------------------------- regras

    static void glicemia(List<Afericao> recentes, List<ItemPrescricao> prescricao, List<Map<String, Object>> achados) {
        List<Afericao> hipo = recentes.stream().filter(a -> faixa(a.hgt(), 20, 69)).toList();
        if (!hipo.isEmpty()) {
            Afericao pior = hipo.stream().min(Comparator.comparingDouble(Afericao::hgt)).orElseThrow();
            ItemPrescricao insulina = ultimoAntes(prescricao, INSULINA, pior.quando(), 36);
            List<Map<String, Object>> ev = new ArrayList<>();
            hipo.stream().limit(3).forEach(a -> ev.add(evidencia("Sinais vitais", a.quando(), "HGT " + inteiro(a.hgt()) + " mg/dL")));
            String vezes = hipo.size() > 1 ? " (" + hipo.size() + " registros abaixo de 70)" : "";
            if (insulina != null) {
                ev.add(evidencia("Prescrição", insulina.quando(), resumo(insulina.texto())));
                achados.add(achado("HIPOGLICEMIA_INSULINA", "ALTO", "Hipoglicemia com insulina prescrita",
                        "HGT de " + inteiro(pior.hgt()) + " mg/dL em " + pior.quando().format(BR_HORA) + vezes
                                + " enquanto a insulina segue na prescrição.",
                        "Revisar dose e horário da insulina e a oferta alimentar; repetir HGT conforme protocolo.", ev));
            } else {
                achados.add(achado("HIPOGLICEMIA", "MEDIO", "Hipoglicemia registrada",
                        "HGT de " + inteiro(pior.hgt()) + " mg/dL em " + pior.quando().format(BR_HORA) + vezes + ".",
                        "Investigar a causa (jejum, infecção, função hepática ou renal, medicação).", ev));
            }
        }
        List<Afericao> hiper = recentes.stream().filter(a -> faixa(a.hgt(), 250, 700)).toList();
        if (hiper.size() >= 2) {
            Afericao ultimo = hiper.get(hiper.size() - 1);
            ItemPrescricao insulina = ultimoAntes(prescricao, INSULINA, ultimo.quando(), 48);
            List<Map<String, Object>> ev = new ArrayList<>();
            hiper.stream().skip(Math.max(0, hiper.size() - 3)).forEach(a ->
                    ev.add(evidencia("Sinais vitais", a.quando(), "HGT " + inteiro(a.hgt()) + " mg/dL")));
            if (insulina != null) ev.add(evidencia("Prescrição", insulina.quando(), resumo(insulina.texto())));
            achados.add(achado("HIPERGLICEMIA", "MEDIO", "Hiperglicemia persistente",
                    hiper.size() + " glicemias acima de 250 mg/dL nas últimas 72 h"
                            + (insulina != null ? ", mesmo com insulina prescrita." : ", sem insulina na prescrição."),
                    insulina != null ? "Avaliar ajuste do esquema de insulina (basal e correção)."
                            : "Avaliar necessidade de insulina ou escala de correção.", ev));
        }
    }

    static void hipotensao(List<Afericao> recentes, List<ItemPrescricao> prescricao, List<Map<String, Object>> achados) {
        List<Afericao> baixas = recentes.stream().filter(x -> faixa(x.pas(), 50, 89)).toList();
        for (Afericao a : baixas) {
            ItemPrescricao anti = ultimoAntes(prescricao, ANTI_HIPERTENSIVO, a.quando(), 36);
            if (anti == null) continue;
            List<Map<String, Object>> ev = new ArrayList<>();
            baixas.stream().limit(3).forEach(x ->
                    ev.add(evidencia("Sinais vitais", x.quando(), "PA sistólica " + inteiro(x.pas()) + " mmHg")));
            ev.add(evidencia("Prescrição", anti.quando(), resumo(anti.texto())));
            achados.add(achado("HIPOTENSAO_ANTI_HIPERTENSIVO", "ALTO", "Hipotensão com anti-hipertensivo prescrito",
                    "PA sistólica de " + inteiro(a.pas()) + " mmHg em " + a.quando().format(BR_HORA)
                            + (baixas.size() > 1 ? " (" + baixas.size() + " registros abaixo de 90)" : "")
                            + " com " + primeiro(anti.texto(), ANTI_HIPERTENSIVO).toLowerCase(Locale.ROOT) + " na prescrição.",
                    "Avaliar suspender ou ajustar o anti-hipertensivo e investigar a causa da hipotensão.", ev));
            return;
        }
    }

    static void oxigenacao(List<Afericao> recentes, List<Map<String, Object>> achados) {
        List<Afericao> baixas = recentes.stream().filter(a -> faixa(a.spo(), 50, 91)).toList();
        if (baixas.size() < 2) return;
        List<Map<String, Object>> ev = new ArrayList<>();
        baixas.stream().skip(Math.max(0, baixas.size() - 3)).forEach(a ->
                ev.add(evidencia("Sinais vitais", a.quando(), "SpO2 " + inteiro(a.spo()) + "%")));
        achados.add(achado("SPO2_BAIXA", "ALTO", "Saturação baixa repetida",
                baixas.size() + " aferições com SpO2 abaixo de 92% nas últimas 72 h.",
                "Reavaliar o padrão respiratório, a oferta de O2 e a necessidade de gasometria.", ev));
    }

    static void taquicardia(List<Afericao> recentes, List<Map<String, Object>> achados) {
        List<Afericao> altas = recentes.stream().filter(a -> faixa(a.fc(), 111, 250)).toList();
        if (altas.size() < 2) return;
        List<Map<String, Object>> ev = new ArrayList<>();
        altas.stream().skip(Math.max(0, altas.size() - 3)).forEach(a ->
                ev.add(evidencia("Sinais vitais", a.quando(), "FC " + inteiro(a.fc()) + " bpm")));
        achados.add(achado("TAQUICARDIA", "MEDIO", "Taquicardia persistente",
                altas.size() + " aferições com FC acima de 110 bpm nas últimas 72 h.",
                "Investigar dor, febre, hipovolemia, anemia, arritmia ou infecção.", ev));
    }

    static void febreMedida(List<Afericao> recentes, List<ItemPrescricao> prescricao, List<Map<String, Object>> achados) {
        List<Afericao> febre = recentes.stream().filter(a -> faixa(a.tax(), 37.8, 42.5)).toList();
        if (febre.size() < 2) return;
        Afericao ultima = febre.get(febre.size() - 1);
        String emUso = null;
        LocalDateTime desde = null;
        for (Map.Entry<String, LocalDateTime> e : inicioAntibioticos(prescricao).entrySet()) {
            if (Duration.between(e.getValue(), ultima.quando()).toHours() >= 72) {
                emUso = e.getKey();
                desde = e.getValue();
                break;
            }
        }
        List<Map<String, Object>> ev = new ArrayList<>();
        febre.stream().skip(Math.max(0, febre.size() - 3)).forEach(a ->
                ev.add(evidencia("Sinais vitais", a.quando(), "Temperatura " + decimal(a.tax()) + " °C")));
        if (emUso != null) {
            ev.add(evidencia("Prescrição", desde, capitalizar(emUso) + " desde " + desde.format(BR_DIA)));
            achados.add(achado("FEBRE_COM_ANTIBIOTICO", "ALTO", "Febre persistente apesar de antibiótico",
                    febre.size() + " registros de febre nas últimas 72 h com " + emUso.toLowerCase(Locale.ROOT)
                            + " em uso desde " + desde.format(BR_DIA) + ".",
                    "Reavaliar foco infeccioso, culturas e espectro do antibiótico.", ev));
        } else {
            achados.add(achado("FEBRE", "MEDIO", "Febre repetida",
                    febre.size() + " registros de temperatura de 37,8 °C ou mais nas últimas 72 h.",
                    "Investigar foco infeccioso e considerar culturas antes de iniciar antibiótico.", ev));
        }
    }

    static void antibioticoProlongado(List<ItemPrescricao> prescricao, LocalDateTime referencia,
            List<Map<String, Object>> achados) {
        for (Map.Entry<String, LocalDateTime> e : inicioAntibioticos(prescricao).entrySet()) {
            ItemPrescricao primeiro = null;
            ItemPrescricao ultimo = null;
            for (ItemPrescricao p : prescricao) {
                if (!contem(p.texto(), e.getKey())) continue;
                if (primeiro == null) primeiro = p;
                ultimo = p; // prescricao ja vem em ordem cronologica
            }
            if (ultimo == null || Duration.between(ultimo.quando(), referencia).toHours() > 48) continue; // ja suspenso
            long dias = ChronoUnit.DAYS.between(e.getValue().toLocalDate(), ultimo.quando().toLocalDate()) + 1;
            if (dias < DIAS_ANTIBIOTICO) continue;
            String nome = capitalizar(e.getKey());
            achados.add(achado("ANTIBIOTICO_PROLONGADO", "MEDIO", nome + " há " + dias + " dias",
                    nome + " prescrito desde " + e.getValue().format(BR_DIA) + " e ainda na prescrição de "
                            + ultimo.quando().format(BR_DIA) + ".",
                    "Reavaliar duração, resultado de culturas e possibilidade de descalonamento.",
                    List.of(evidencia("Prescrição", primeiro.quando(), "Primeira: " + resumo(primeiro.texto())),
                            evidencia("Prescrição", ultimo.quando(), "Mais recente: " + resumo(ultimo.texto())))));
        }
    }

    static void alergiaNaPrescricao(List<String> alergias, List<ItemPrescricao> prescricao, LocalDateTime referencia,
            List<Map<String, Object>> achados) {
        for (String alergia : alergias) {
            String termo = normalizar(alergia).toUpperCase(Locale.ROOT).trim();
            if (termo.length() < 4) continue;
            for (ItemPrescricao p : prescricao) {
                if (Duration.between(p.quando(), referencia).toHours() > 48) continue;
                if (!normalizar(p.texto()).toUpperCase(Locale.ROOT).contains(termo)) continue;
                achados.add(achado("ALERGIA_PRESCRICAO", "ALTO", "Prescrição com item da lista de alergias",
                        "O paciente tem alergia registrada a " + alergia.trim() + " e a prescrição de "
                                + p.quando().format(BR_HORA) + " contém esse termo.",
                        "Confirmar a alergia com o paciente e revisar o item antes de administrar.",
                        List.of(evidencia("Alergias", null, alergia.trim()),
                                evidencia("Prescrição", p.quando(), resumo(p.texto())))));
                break;
            }
        }
    }

    static void sintomasRepetidos(List<Evolucao> evolucoes, List<Afericao> afericoes, List<String> exames,
            LocalDateTime referencia, List<Map<String, Object>> achados) {
        LocalDate desde = referencia.toLocalDate().minusDays(JANELA_SINTOMA_DIAS);
        List<Evolucao> recentes = evolucoes.stream().filter(e -> !e.dia().isBefore(desde)).toList();
        String examesTexto = normalizar(String.join(" | ", exames)).toUpperCase(Locale.ROOT);
        for (Sintoma s : SINTOMAS) {
            Pattern presente = Pattern.compile("\\b(" + s.regex() + ")");
            Pattern negado = Pattern.compile(NEGACAO + "(" + s.regex() + ")");
            TreeSet<LocalDate> dias = new TreeSet<>();
            for (Evolucao e : recentes) {
                String t = normalizar(e.texto());
                if (presente.matcher(t).find() && !negado.matcher(t).find()) dias.add(e.dia());
            }
            if (dias.size() < 3) continue;
            String periodo = dias.first().format(BR_DIA) + " a " + dias.last().format(BR_DIA);
            List<Map<String, Object>> ev = new ArrayList<>();
            dias.descendingSet().stream().limit(3).forEach(d ->
                    ev.add(evidencia("Evolução médica", d.atStartOfDay(), "Cita " + s.nome().toLowerCase(Locale.ROOT))));

            if ("Febre".equals(s.nome())) {
                LocalDateTime inicio = dias.first().atStartOfDay();
                List<Afericao> temps = afericoes.stream()
                        .filter(a -> !a.quando().isBefore(inicio) && faixa(a.tax(), 34, 42.5)).toList();
                if (temps.size() >= 3 && temps.stream().noneMatch(a -> a.tax() >= 37.8)) {
                    double max = temps.stream().mapToDouble(Afericao::tax).max().orElse(0);
                    ev.add(evidencia("Sinais vitais", null, temps.size() + " temperaturas no período, máxima "
                            + decimal(max) + " °C"));
                    achados.add(achado("CONTRADICAO_FEBRE", "INFO", "Febre no texto, mas não nos sinais vitais",
                            "\"Febre\" aparece em " + dias.size() + " evoluções (" + periodo + "), mas nenhuma das "
                                    + temps.size() + " temperaturas aferidas no período chegou a 37,8 °C (máxima "
                                    + decimal(max) + " °C).",
                            "Confirmar se a febre é atual ou texto repetido de evoluções anteriores.", ev));
                }
                continue; // febre medida tem regra propria
            }

            // Alteracao de consciencia + hipoglicemia no mesmo periodo: liga os dois achados.
            if (s.nome().startsWith("Confus")) {
                LocalDateTime inicio = dias.first().atStartOfDay();
                Afericao hipo = afericoes.stream()
                        .filter(a -> !a.quando().isBefore(inicio) && faixa(a.hgt(), 20, 69))
                        .min(Comparator.comparingDouble(Afericao::hgt)).orElse(null);
                if (hipo != null) {
                    ev.add(0, evidencia("Sinais vitais", hipo.quando(), "HGT " + inteiro(hipo.hgt()) + " mg/dL"));
                    achados.add(achado("CONFUSAO_HIPOGLICEMIA", "ALTO", "Alteração de consciência e hipoglicemia no mesmo período",
                            "Confusão ou rebaixamento citado em " + dias.size() + " evoluções (" + periodo
                                    + ") e houve HGT de " + inteiro(hipo.hgt()) + " mg/dL em " + hipo.quando().format(BR_HORA)
                                    + ". A alteração de consciência pode ter causa metabólica.",
                            "Checar a glicemia sempre que houver alteração de consciência e revisar o esquema de insulina.", ev));
                    continue;
                }
            }

            // Sintoma repetido que ja tem exame relacionado nao vira achado (no teste com os
            // 82 internados era o mais frequente e o menos util: fadiga de alerta).
            if (s.exames().stream().anyMatch(examesTexto::contains)) continue;
            achados.add(achado("SINTOMA_SEM_INVESTIGACAO", "MEDIO", s.nome() + " repetido(a) sem exame relacionado",
                    s.nome() + " citado(a) em " + dias.size() + " dias diferentes (" + periodo
                            + ") e não encontrei pedido de " + s.investigacao() + " neste atendimento.",
                    "Avaliar se o sintoma já foi investigado ou se cabe pedir " + s.investigacao() + ".", ev));
        }
    }

    static void evolucaoRepetida(List<Evolucao> evolucoes, List<Map<String, Object>> achados) {
        if (evolucoes.size() < 2) return;
        Evolucao ultima = evolucoes.get(evolucoes.size() - 1);
        String atual = normalizar(ultima.texto()).replaceAll("\\s+", " ").trim();
        if (atual.length() < 120) return;
        for (int i = evolucoes.size() - 2; i >= 0; i--) {
            Evolucao anterior = evolucoes.get(i);
            if (!anterior.dia().isBefore(ultima.dia())) continue;
            if (atual.equals(normalizar(anterior.texto()).replaceAll("\\s+", " ").trim())) {
                achados.add(achado("EVOLUCAO_IDENTICA", "INFO", "Evolução idêntica à do dia anterior",
                        "O texto da evolução de " + ultima.dia().format(BR_DIA) + " é igual ao de "
                                + anterior.dia().format(BR_DIA) + ".",
                        "Confirmar se o texto descreve o estado atual do paciente.",
                        List.of(evidencia("Evolução médica", anterior.dia().atStartOfDay(), "Texto de referência"),
                                evidencia("Evolução médica", ultima.dia().atStartOfDay(), "Mesmo texto"))));
            }
            return; // compara so com o ultimo dia anterior que teve evolucao
        }
    }

    // ---------------------------------------------------------------- apoio

    static Map<String, LocalDateTime> inicioAntibioticos(List<ItemPrescricao> prescricao) {
        Map<String, LocalDateTime> inicio = new LinkedHashMap<>();
        for (ItemPrescricao p : prescricao) {
            Matcher m = ANTIBIOTICO.matcher(normalizar(p.texto()).toUpperCase(Locale.ROOT));
            while (m.find()) {
                inicio.merge(m.group(1), p.quando(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        return inicio;
    }

    static ItemPrescricao ultimoAntes(List<ItemPrescricao> prescricao, Pattern padrao, LocalDateTime quando, int horasAntes) {
        ItemPrescricao achado = null;
        for (ItemPrescricao p : prescricao) {
            if (p.quando().isAfter(quando) || p.quando().isBefore(quando.minusHours(horasAntes))) continue;
            if (!padrao.matcher(normalizar(p.texto()).toUpperCase(Locale.ROOT)).find()) continue;
            if (achado == null || p.quando().isAfter(achado.quando())) achado = p;
        }
        return achado;
    }

    static LocalDateTime referencia(List<Afericao> a, List<ItemPrescricao> p, List<Evolucao> e) {
        LocalDateTime ref = null;
        for (Afericao x : a) ref = maior(ref, x.quando());
        for (ItemPrescricao x : p) ref = maior(ref, x.quando());
        for (Evolucao x : e) ref = maior(ref, x.dia().atTime(23, 59));
        LocalDateTime agora = LocalDateTime.now();
        return ref == null ? null : ref.isAfter(agora) ? agora : ref;
    }

    private static LocalDateTime maior(LocalDateTime a, LocalDateTime b) {
        return b == null ? a : a == null || b.isAfter(a) ? b : a;
    }

    static Map<String, Object> achado(String codigo, String nivel, String titulo, String texto, String sugestao,
            List<Map<String, Object>> evidencias) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("codigo", codigo);
        m.put("nivel", nivel);
        m.put("titulo", titulo);
        m.put("texto", texto);
        m.put("sugestao", sugestao);
        m.put("evidencias", evidencias.size() > MAX_EVIDENCIAS ? evidencias.subList(0, MAX_EVIDENCIAS) : evidencias);
        return m;
    }

    static Map<String, Object> evidencia(String fonte, LocalDateTime quando, String texto) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fonte", fonte);
        m.put("quando", quando == null ? null
                : quando.toLocalTime().equals(LocalTime.MIDNIGHT) ? quando.format(BR_DIA) : quando.format(BR_HORA));
        m.put("texto", texto);
        return m;
    }

    private static int peso(String nivel) {
        return switch (nivel) {
            case "ALTO" -> 0;
            case "MEDIO" -> 1;
            default -> 2;
        };
    }

    static boolean faixa(Double v, double min, double max) {
        return v != null && v >= min && v <= max;
    }

    static String normalizar(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static boolean contem(String texto, String termo) {
        return Pattern.compile("\\b" + termo + "\\b").matcher(normalizar(texto).toUpperCase(Locale.ROOT)).find();
    }

    private static String primeiro(String texto, Pattern p) {
        Matcher m = p.matcher(normalizar(texto).toUpperCase(Locale.ROOT));
        return m.find() ? m.group(1) : "anti-hipertensivo";
    }

    private static String resumo(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 90 ? t.substring(0, 87) + "…" : t;
    }

    private static String capitalizar(String s) {
        return s.isEmpty() ? s : s.charAt(0) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    private static String inteiro(Double v) {
        return String.valueOf(Math.round(v));
    }

    private static String decimal(double v) {
        return String.format(Locale.forLanguageTag("pt-BR"), "%.1f", v);
    }

    static Double numero(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.doubleValue() == 0 ? null : n.doubleValue();
        try {
            double d = Double.parseDouble(o.toString().trim().replace(',', '.'));
            return d == 0 ? null : d;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- leitura

    Integer pacienteDoBam(int idbam) {
        List<?> r = em.createNativeQuery("select paciente_idpaciente from bam where idbam = :bam")
                .setParameter("bam", idbam).getResultList();
        return r.isEmpty() || r.get(0) == null ? null : ((Number) r.get(0)).intValue();
    }

    @SuppressWarnings("unchecked")
    List<Afericao> afericoes(int idbam) {
        List<Afericao> lista = new ArrayList<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "select data, hora, tax, pasist, fc, spo, peso from prescricaocont where bam = :bam "
                        + "order by idprescricaocontinuacao")
                .setParameter("bam", idbam).getResultList()) {
            LocalDateTime q = PainelHojeService.dataHora(texto(l[0]), texto(l[1]));
            if (q == null) continue;
            // "peso" dos sinais vitais guarda o HGT (o peso real vai em peso2).
            lista.add(new Afericao(q, numero(l[2]), numero(l[3]), numero(l[4]), numero(l[5]), numero(l[6])));
        }
        lista.sort(Comparator.comparing(Afericao::quando));
        return lista;
    }

    @SuppressWarnings("unchecked")
    List<ItemPrescricao> prescricao(int idbam) {
        List<ItemPrescricao> lista = new ArrayList<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "select data, hora, prescricao from prescricao where bam = :bam and coalesce(inativo, false) = false "
                        + "and prescricao is not null and prescricao <> ''")
                .setParameter("bam", idbam).getResultList()) {
            LocalDateTime q = PainelHojeService.dataHora(texto(l[0]), texto(l[1]));
            if (q != null) lista.add(new ItemPrescricao(q, texto(l[2])));
        }
        lista.sort(Comparator.comparing(ItemPrescricao::quando));
        return lista;
    }

    @SuppressWarnings("unchecked")
    List<Evolucao> evolucoes(int idbam) {
        List<Evolucao> lista = new ArrayList<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "select data, relato from evolucaopaciente where nbam = :bam and inativo is not true "
                        + "and data is not null order by data, idevolucao")
                .setParameter("bam", idbam).getResultList()) {
            LocalDate d = l[0] instanceof java.sql.Date sd ? sd.toLocalDate()
                    : l[0] instanceof LocalDate ld ? ld : null;
            if (d != null) lista.add(new Evolucao(d, texto(l[1])));
        }
        return lista;
    }

    @SuppressWarnings("unchecked")
    List<String> exames(int idbam) {
        return ((List<Object>) em.createNativeQuery("select pedido from pedidomedico2 where bam = :bam and pedido is not null")
                .setParameter("bam", idbam).getResultList()).stream().map(AchadosClinicosService::texto).toList();
    }

    List<String> alergias(int idpaciente) {
        Set<String> r = new LinkedHashSet<>();
        for (ProntuarioClinicoItem i : prontuarioRepository.listarPorPacienteTipo(idpaciente, "ALERGIA", "TODAS")) {
            if ("ATIVO".equalsIgnoreCase(i.getStatus()) && i.getTitulo() != null && !i.getTitulo().isBlank()) {
                r.add(i.getTitulo().trim());
            }
        }
        return new ArrayList<>(r);
    }

    private static String texto(Object o) {
        return o == null ? "" : o.toString().trim();
    }
}
