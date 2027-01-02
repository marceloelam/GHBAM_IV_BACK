package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Partograma nos moldes do Labour Care Guide da OMS. Registro errado e anulado com motivo, nunca apagado. */
@ApplicationScoped
public class PartogramaService {

    private static final List<String> GRAUS = List.of("0", "1", "2", "3");

    @Inject
    HospDb h;

    public List<Map<String, Object>> lista(Ator ator) {
        List<Map<String, Object>> l = h.lista("SELECT * FROM parto_trabalho WHERE unidade = :un AND (status = 'ATIVO' OR encerrado_em > now() - interval '30 days') "
                + "ORDER BY status, inicio_fase_ativa DESC", "un", ator.unidade());
        l.forEach(t -> {
            if (!"ATIVO".equals(t.get("status"))) return;
            List<Map<String, Object>> regs = registros(longo(t.get("id")));
            t.put("alertas", alertasAgora(t, regs));
            List<Map<String, Object>> exames = regs.stream().filter(r -> r.get("dilatacao") != null).toList();
            t.put("dilatacao", exames.isEmpty() ? null : exames.get(exames.size() - 1).get("dilatacao"));
            t.put("ultimo_registro", regs.isEmpty() ? null : regs.get(regs.size() - 1).get("momento"));
        });
        return l;
    }

    private List<Map<String, Object>> registros(long id) {
        return h.lista("SELECT * FROM parto_registro WHERE idtrabalho = :id AND anulado_motivo IS NULL ORDER BY momento, id", "id", id);
    }

    public Map<String, Object> detalhe(Ator ator, long id) {
        Map<String, Object> t = h.um("SELECT * FROM parto_trabalho WHERE id = :id AND unidade = :un", "id", id, "un", ator.unidade());
        if (t == null) throw HospErro.naoEncontrado("Partograma não encontrado nesta unidade.");
        t.put("alertas", "ATIVO".equals(t.get("status")) ? alertasAgora(t, registros(id)) : List.of());
        t.put("registros", h.lista("SELECT * FROM parto_registro WHERE idtrabalho = :id ORDER BY momento, id", "id", id));
        return t;
    }

    /** Alertas de tempo (dilatacao parada, expulsivo, vigilancia atrasada) somados aos do ultimo registro. */
    private List<String> alertasAgora(Map<String, Object> t, List<Map<String, Object>> regs) {
        LocalDateTime agora = LocalDateTime.now();
        List<String> a = new ArrayList<>();
        LocalDateTime expulsivo = hora(t.get("expulsivo_em"));
        if (expulsivo == null) {
            String d = PartogramaRules.alertaDilatacao(regs.stream().filter(r -> r.get("dilatacao") != null)
                    .map(r -> new PartogramaRules.Exame(hora(r.get("momento")), ((Number) r.get("dilatacao")).doubleValue())).toList(), agora);
            if (d != null) a.add(d);
        } else {
            String e = PartogramaRules.alertaExpulsivo(expulsivo, inteiro(t.get("partos")), agora);
            if (e != null) a.add(e);
        }
        LocalDateTime bcf = regs.stream().filter(r -> r.get("fcf") != null).map(r -> hora(r.get("momento"))).reduce((x, y) -> y).orElse(hora(t.get("criado_em")));
        // BCF a cada 30 min na dilatacao e a cada 5 min no expulsivo; aqui so avisa com folga, para nao gritar a toa.
        long sem = Duration.between(bcf, agora).toMinutes();
        if (sem > (expulsivo == null ? 40 : 15)) a.add("Sem ausculta do BCF registrada há " + sem + " min.");
        if (!regs.isEmpty() && regs.get(regs.size() - 1).get("alertas") instanceof List<?> ult) ult.forEach(x -> a.add(String.valueOf(x)));
        return a;
    }

    /** So sugere: quem abre o partograma confere e corrige. Cada dado vem com a origem em `fontes`. */
    public Map<String, Object> historia(Ator ator, int bam) {
        Map<String, Object> pac = h.paciente(bam, ator);
        int idpaciente = inteiro(pac.get("idpaciente"));
        Map<String, Object> r = p();
        List<String> fontes = new ArrayList<>();

        // RN ja admitido: o vinculo do cadastro legado e o nome da mae, por isso so vale o que nasceu a partir deste atendimento.
        List<Map<String, Object>> rns = h.lista("SELECT rn.idpaciente, rn.nome, rn.sexo, rn.hora, replace(rn.nascimento, '/', '-') AS dia, c.idade_gestacional_semanas AS ig, c.tipo_parto, "
                + "c.peso_nascimento AS peso, c.apgar1, c.apgar5, c.numero_gestacoes, c.numero_partos FROM pacientes rn LEFT JOIN LATERAL (SELECT * FROM consulta_pediatrica x "
                + "WHERE x.prontuario = rn.prontuario ORDER BY x.id LIMIT 1) c ON true WHERE upper(trim(rn.mae)) = upper(trim(:nome)) AND rn.idpaciente > :p "
                + "AND replace(rn.nascimento, '/', '-') BETWEEN (SELECT to_char(b.data - interval '1 day', 'YYYY-MM-DD') FROM bam b WHERE b.idbam = :bam) "
                + "AND to_char(now(), 'YYYY-MM-DD') ORDER BY dia, rn.hora, rn.idpaciente LIMIT 6", "nome", pac.get("paciente"), "p", idpaciente, "bam", bam);
        LocalDate referencia = LocalDate.now();
        if (!rns.isEmpty()) {
            Map<String, Object> rn = rns.get(0);
            referencia = LocalDate.parse(texto(rn.get("dia")));
            if (rn.get("ig") != null) r.put("ig_semanas", rn.get("ig"));
            if (rn.get("numero_gestacoes") != null) r.put("gestacoes", rn.get("numero_gestacoes"));
            if (rn.get("ig") != null || rn.get("numero_gestacoes") != null || rn.get("numero_partos") != null) fontes.add("Admissão do RN");
            // A admissao conta o parto atual; o partograma pede so os anteriores.
            if (rn.get("numero_partos") != null) r.put("partos", Math.max(0, inteiro(rn.get("numero_partos")) - 1));
            String hora = texto(rn.get("hora"));
            String tipo = texto(rn.get("tipo_parto")).toUpperCase();
            r.put("rn", p("quantos", rns.size(), "nascimento_em", hora.matches("\\d{2}:\\d{2}.*") ? rn.get("dia") + "T" + hora.substring(0, 5) : null,
                    "sexo_rn", texto(rn.get("sexo")).toUpperCase().startsWith("F") ? "FEMININO" : "MASCULINO",
                    "peso_rn", PartogramaRules.gramas((Number) rn.get("peso")), "apgar1", rn.get("apgar1"), "apgar5", rn.get("apgar5"),
                    "desfecho", tipo.startsWith("CES") ? "CESAREA" : tipo.startsWith("F") ? "FORCEPS" : tipo.startsWith("N") ? "VAGINAL" : null));
        }

        Map<String, Object> pre = h.um("SELECT g.dum, g.gestas_previas, g.partos, g.alto_risco FROM aps_gestacao g JOIN aps_cidadao c ON c.id = g.id_cidadao "
                + "WHERE c.id_paciente = :p AND g.status <> 'ENCERRADA' AND g.dum > current_date - 320 ORDER BY g.id DESC LIMIT 1", "p", idpaciente);
        if (pre != null) {
            fontes.add("Pré-natal do G-PEC");
            if (pre.get("gestas_previas") != null) r.putIfAbsent("gestacoes", inteiro(pre.get("gestas_previas")) + 1);
            if (pre.get("partos") != null) r.putIfAbsent("partos", pre.get("partos"));
            long dias = ChronoUnit.DAYS.between(LocalDate.parse(texto(pre.get("dum")).substring(0, 10)), referencia);
            if (dias >= 140 && dias < 322) {
                r.put("ig_semanas", dias / 7);
                r.put("ig_dias", dias % 7);
            }
            if (HospDb.sim(pre.get("alto_risco"))) r.put("riscos", "Pré-natal de alto risco.");
        }

        Map<String, Object> ant = h.um("SELECT gestacoes, partos, nascimento_em, encerrado_em > now() - interval '150 days' AS recente FROM parto_trabalho "
                + "WHERE idpaciente = :p AND unidade = :un AND status = 'ENCERRADO' ORDER BY encerrado_em DESC LIMIT 1", "p", idpaciente, "un", ator.unidade());
        if (ant != null && !r.containsKey("gestacoes")) {
            fontes.add("Partograma anterior");
            // Ate 150 dias e a mesma gestacao (ex.: alta porque ainda nao era trabalho de parto).
            boolean mesma = HospDb.sim(ant.get("recente")) && ant.get("nascimento_em") == null;
            r.put("gestacoes", inteiro(ant.get("gestacoes")) + (mesma ? 0 : 1));
            r.putIfAbsent("partos", inteiro(ant.get("partos")) + (ant.get("nascimento_em") == null ? 0 : 1));
        }
        List<GestacaoEscrita.Trecho> escritos = textos(ator, idpaciente, bam);
        horasDoParto(r, escritos, bam);
        if (!r.containsKey("gestacoes") || !r.containsKey("partos") || !r.containsKey("ig_semanas")) {
            GestacaoEscrita.Achado a = GestacaoEscrita.ler(escritos, referencia);
            // O que a equipe escreveu no prontuario do RN completa o que faltar no da mae.
            GestacaoEscrita.Achado doRn = rns.isEmpty() ? a : GestacaoEscrita.ler(textos(ator, inteiro(rns.get(0).get("idpaciente")), 0), referencia);
            if (completar(r, a)) fontes.add("Evoluções da paciente");
            if (completar(r, doRn)) fontes.add("Evoluções do RN");
        }
        r.put("fontes", fontes);
        r.put("parto", h.um("SELECT desfecho, nascimento_em, sexo_rn, peso_rn, apgar1, apgar5, ig_semanas, gestacoes, partos FROM parto_trabalho "
                + "WHERE bam = :bam AND unidade = :un AND nascimento_em IS NOT NULL ORDER BY encerrado_em DESC LIMIT 1", "bam", bam, "un", ator.unidade()));
        return r;
    }

    /** Hora da fase ativa: a escrita pela equipe; se o bebe ja nasceu e ninguem escreveu, a chegada da mae, marcada como estimativa. */
    private void horasDoParto(Map<String, Object> r, List<GestacaoEscrita.Trecho> escritos, int bam) {
        Object nasc = r.get("rn") instanceof Map<?, ?> rn ? rn.get("nascimento_em") : null;
        LocalDateTime ate = nasc == null ? LocalDateTime.now() : LocalDateTime.parse(texto(nasc));
        GestacaoEscrita.Parto parto = GestacaoEscrita.lerParto(escritos, ate.minusHours(48), ate);
        if (parto.inicio() != null) r.put("inicio", parto.inicio());
        if (parto.bolsaRota() != null) r.put("bolsa_rota_em", minuto(parto.bolsaRota()));
        if (parto.faseAtiva() != null) {
            r.put("inicio_fase_ativa", minuto(parto.faseAtiva()));
            r.put("fase_ativa_origem", "EVOLUCAO");
        } else if (nasc != null) {
            Map<String, Object> b = h.um("SELECT to_char(data, 'YYYY-MM-DD') AS dia, hora FROM bam WHERE idbam = :b", "b", bam);
            LocalTime chegada = horaDe(b.get("hora"));
            if (chegada == null || b.get("dia") == null) return;
            LocalDateTime c = LocalDate.parse(texto(b.get("dia"))).atTime(chegada);
            if (!c.isBefore(ate) || c.isBefore(ate.minusHours(24))) return;
            r.put("inicio_fase_ativa", minuto(c));
            r.put("fase_ativa_origem", "CHEGADA");
        }
    }

    private static String minuto(LocalDateTime v) {
        return v.toString().substring(0, 16);
    }

    private static LocalTime horaDe(Object v) {
        String s = texto(v).trim();
        return s.matches("([01]\\d|2[0-3]):[0-5]\\d.*") ? LocalTime.parse(s.substring(0, 5)) : null;
    }

    private static boolean completar(Map<String, Object> r, GestacaoEscrita.Achado a) {
        boolean usou = false;
        if (a.gestacoes() != null && !r.containsKey("gestacoes") && !r.containsKey("partos")) {
            r.put("gestacoes", a.gestacoes());
            r.put("partos", a.partos());
            usou = true;
        }
        if (a.igDias() != null && !r.containsKey("ig_semanas")) {
            r.put("ig_semanas", a.igDias() / 7);
            if (a.diasExatos()) r.put("ig_dias", a.igDias() % 7);
            usou = true;
        }
        return usou;
    }

    /** Textos clinicos do paciente nesta unidade, do mais antigo ao mais novo, a partir de 30 dias antes do BAM (bam 0 = todos). */
    private List<GestacaoEscrita.Trecho> textos(Ator ator, int idpaciente, int bam) {
        List<GestacaoEscrita.Trecho> t = new ArrayList<>();
        h.lista("WITH b AS (SELECT idbam FROM bam WHERE paciente_idpaciente = :p AND unidade = :un AND (:bam = 0 OR data >= (SELECT x.data - interval '30 days' FROM bam x WHERE x.idbam = :bam))) "
                + "SELECT to_char(dia, 'YYYY-MM-DD') AS dia, hora, texto FROM ("
                + "SELECT CAST(data AS date) AS dia, concat_ws(' ', frente, verso) AS texto, 1 AS o, idanamneseinternacao AS n, CAST(NULL AS text) AS hora FROM anamneseinternacao WHERE nbam IN (SELECT idbam FROM b) "
                + "UNION ALL SELECT CAST(x.data AS date), a.anamnese, 0, x.idbam, x.hora FROM bam x JOIN avaliacao a ON a.idavaliacao = x.avaliacao_idavaliacao WHERE x.idbam IN (SELECT idbam FROM b) "
                + "UNION ALL SELECT CAST(data AS date), relato, 2, idatendimento, hora FROM atendimento WHERE bam IN (SELECT idbam FROM b) "
                + "UNION ALL SELECT CAST(data AS date), relato, 3, idevolucao, horaev FROM evolucaopaciente WHERE nbam IN (SELECT idbam FROM b) AND inativo IS NOT TRUE "
                + "UNION ALL SELECT CAST(data AS date), relato, 4, idevolucao, hora FROM evolucaopacienteenf WHERE nbam IN (SELECT idbam FROM b) "
                + "UNION ALL SELECT CAST(datasolicitacao AS date), sintomasclinicos, 5, idlaudo, NULL FROM laudoautorizacao WHERE bam IN (SELECT idbam FROM b)) z "
                + "WHERE texto <> '' ORDER BY dia NULLS LAST, hora NULLS FIRST, o, n LIMIT 80", "p", idpaciente, "un", ator.unidade(), "bam", bam)
                .forEach(x -> t.add(new GestacaoEscrita.Trecho(x.get("dia") == null ? null : LocalDate.parse(texto(x.get("dia"))), horaDe(x.get("hora")), texto(x.get("texto")))));
        return t;
    }

    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private static LocalDateTime hora(Object v) {
        return v == null ? null : LocalDateTime.parse(texto(v));
    }

    @Transactional
    public Map<String, Object> abrir(Ator ator, Entrada e) {
        Map<String, Object> c = h.camposPaciente(e, ator);
        if (h.contar("SELECT count(*) FROM parto_trabalho WHERE bam = :b AND status = 'ATIVO'", "b", c.get("bam")) > 0) {
            throw HospErro.conflito("Este BAM já tem um partograma aberto.");
        }
        int gestacoes = e.inteiroExigido("gestacoes", "Gestações", 1, 30);
        int partos = e.inteiroExigido("partos", "Partos anteriores", 0, 30);
        if (partos >= gestacoes) throw HospErro.invalido("Partos anteriores devem ser menos que as gestações (conte a atual).");
        Map<String, Object> sexo = h.paciente(inteiro(c.get("bam")), ator);
        if (texto(sexo.get("sexo")).toUpperCase().startsWith("M")) throw HospErro.invalido("O cadastro deste BAM é do sexo masculino. Confira o número.");
        c.putAll(p("gestacoes", gestacoes, "partos", partos, "ig_semanas", e.inteiroExigido("ig_semanas", "Semanas de gestação", 20, 45),
                "ig_dias", e.tem("ig_dias") ? e.inteiroExigido("ig_dias", "Dias", 0, 6) : 0, "inicio", e.opcao("inicio", "Início do trabalho de parto", List.of("ESPONTANEO", "INDUZIDO")),
                "inicio_fase_ativa", e.momento("inicio_fase_ativa", "Início da fase ativa"),
                "bolsa_rota_em", e.tem("bolsa_rota_em") ? e.momento("bolsa_rota_em", "Hora da bolsa rota") : null,
                "riscos", e.texto("riscos", "Fatores de risco", 500), "criado_por", ator.assinatura()));
        long id = h.inserir("parto_trabalho", c);
        h.log(ator, "PARTOGRAMA", "abriu o partograma", c.get("bam"));
        return detalhe(ator, id);
    }

    private Map<String, Object> ativo(Ator ator, long id) {
        Map<String, Object> t = h.travar("parto_trabalho", id, ator);
        if (!"ATIVO".equals(t.get("status"))) throw HospErro.conflito("Partograma encerrado.");
        return t;
    }

    @Transactional
    public Map<String, Object> registrar(Ator ator, long id, Entrada e) {
        Map<String, Object> t = ativo(ator, id);
        LocalDateTime momento = e.momento("momento", "Hora");
        BigDecimal dil = e.numero("dilatacao", "Dilatação", "0", "10");
        Map<String, Object> c = p("idtrabalho", id, "momento", momento, "dilatacao", dil, "descida", e.inteiro("descida", "Descida (quintos)", 0, 5),
                "posicao_fetal", e.opcaoLivre("posicao_fetal", "Posição fetal", List.of("A", "P", "T")), "bossa", e.opcaoLivre("bossa", "Bossa", GRAUS),
                "moldagem", e.opcaoLivre("moldagem", "Moldagem", GRAUS), "fcf", e.inteiro("fcf", "BCF", 50, 240),
                "desaceleracao", e.opcaoLivre("desaceleracao", "Desaceleração", List.of("N", "E", "L", "V")),
                "liquido", e.opcaoLivre("liquido", "Líquido", List.of("I", "C", "M1", "M2", "M3", "S")),
                "contracoes", e.inteiro("contracoes", "Contrações em 10 min", 0, 15), "duracao", e.inteiro("duracao", "Duração", 0, 300),
                "pulso", e.inteiro("pulso", "Pulso", 20, 250), "pas", e.inteiro("pas", "PA sistólica", 40, 300), "pad", e.inteiro("pad", "PA diastólica", 20, 200),
                "temperatura", e.numero("temperatura", "Temperatura", "30", "43"), "proteinuria", e.opcaoLivre("proteinuria", "Proteinúria", GRAUS),
                "cetonuria", e.opcaoLivre("cetonuria", "Cetonúria", List.of("0", "1", "2", "3", "4")), "acompanhante", e.logicoLivre("acompanhante"),
                "alivio_dor", e.logicoLivre("alivio_dor"), "liquido_oral", e.logicoLivre("liquido_oral"),
                "postura", e.opcaoLivre("postura", "Postura", List.of("SU", "MO")), "ocitocina", e.texto("ocitocina", "Ocitocina", 60),
                "medicacao", e.texto("medicacao", "Medicação", 300), "avaliacao", e.texto("avaliacao", "Avaliação", 1000), "plano", e.texto("plano", "Plano", 1000));
        if (c.values().stream().filter(v -> v != null).count() <= 2) throw HospErro.invalido("Preencha ao menos uma observação.");
        Map<String, Object> ultimo = h.um("SELECT dilatacao FROM parto_registro WHERE idtrabalho = :id AND anulado_motivo IS NULL AND dilatacao IS NOT NULL "
                + "AND momento <= :m ORDER BY momento DESC LIMIT 1", "id", id, "m", momento);
        if (dil != null && ultimo != null && dil.compareTo((BigDecimal) ultimo.get("dilatacao")) < 0) {
            e.assumir(List.of("Dilatação menor que a do exame anterior (" + ultimo.get("dilatacao") + " cm). Confira o exame."));
        }
        List<String> alertas = PartogramaRules.alertas(new PartogramaRules.Observacao((Integer) c.get("fcf"), (String) c.get("desaceleracao"), (String) c.get("liquido"),
                (String) c.get("posicao_fetal"), (String) c.get("bossa"), (String) c.get("moldagem"), (Integer) c.get("contracoes"), (Integer) c.get("duracao"),
                (Integer) c.get("pulso"), (Integer) c.get("pas"), (Integer) c.get("pad"), c.get("temperatura") == null ? null : ((BigDecimal) c.get("temperatura")).doubleValue(),
                (String) c.get("proteinuria"), (String) c.get("cetonuria"), (Boolean) c.get("acompanhante"), (Boolean) c.get("alivio_dor"), (Boolean) c.get("liquido_oral"), (String) c.get("postura")));
        c.putAll(p("alertas", HospDb.json(alertas), "registrado_por", ator.assinatura()));
        h.inserir("parto_registro", c);
        h.log(ator, "PARTOGRAMA", "registrou observação" + (alertas.isEmpty() ? "" : " com alerta: " + String.join(" ", alertas)), t.get("bam"));
        return detalhe(ator, id);
    }

    @Transactional
    public Map<String, Object> anular(Ator ator, long id, long registro, Entrada e) {
        Map<String, Object> t = ativo(ator, id);
        String motivo = e.motivo("motivo", "Motivo", 300);
        if (h.executar("UPDATE parto_registro SET anulado_motivo = :m, anulado_por = :por WHERE id = :r AND idtrabalho = :id AND anulado_motivo IS NULL",
                "m", motivo, "por", ator.assinatura(), "r", registro, "id", id) != 1) throw HospErro.conflito("Registro já anulado.");
        h.log(ator, "PARTOGRAMA", "anulou um registro: " + motivo, t.get("bam"));
        return detalhe(ator, id);
    }

    @Transactional
    public Map<String, Object> expulsivo(Ator ator, long id, Entrada e) {
        Map<String, Object> t = ativo(ator, id);
        LocalDateTime novo = e.momento("expulsivo_em", "Início do expulsivo");
        LocalDateTime anterior = hora(t.get("expulsivo_em"));
        h.alterar("parto_trabalho", id, p("expulsivo_em", novo));
        h.log(ator, "PARTOGRAMA", anterior == null ? "registrou o início do período expulsivo"
                : "corrigiu o início do período expulsivo de " + DATA_HORA.format(anterior) + " para " + DATA_HORA.format(novo), t.get("bam"));
        return detalhe(ator, id);
    }

    @Transactional
    public Map<String, Object> encerrar(Ator ator, long id, Entrada e) {
        Map<String, Object> t = ativo(ator, id);
        String d = e.opcao("desfecho", "Desfecho", List.of("VAGINAL", "FORCEPS", "VACUO", "CESAREA", "TRANSFERENCIA", "NAO_ERA_TP"));
        boolean nasceu = !List.of("TRANSFERENCIA", "NAO_ERA_TP").contains(d);
        LocalDateTime nascimento = nasceu ? e.momento("nascimento_em", "Hora do nascimento") : null;
        LocalDateTime expulsivo = hora(t.get("expulsivo_em"));
        if (PartogramaRules.expulsivoDepoisDoNascimento(expulsivo, nascimento)) {
            throw HospErro.invalido("O período expulsivo (" + DATA_HORA.format(expulsivo) + ") está depois do nascimento (" + DATA_HORA.format(nascimento)
                    + "). Confira a hora do nascimento ou use \"Corrigir expulsivo\".");
        }
        Integer perda = e.inteiro("perda_sanguinea", "Perda sanguínea", 0, 10000);
        h.alterar("parto_trabalho", id, p("status", "ENCERRADO", "desfecho", d, "nascimento_em", nascimento,
                "sexo_rn", nasceu ? e.opcao("sexo_rn", "Sexo do recém-nascido", List.of("FEMININO", "MASCULINO", "IGNORADO")) : null,
                "peso_rn", nasceu ? e.inteiro("peso_rn", "Peso do recém-nascido (g)", 200, 7000) : null,
                "apgar1", nasceu ? e.inteiroExigido("apgar1", "Apgar 1º minuto", 0, 10) : null, "apgar5", nasceu ? e.inteiroExigido("apgar5", "Apgar 5º minuto", 0, 10) : null,
                "perda_sanguinea", perda, "desfecho_obs", e.texto("desfecho_obs", "Observação", 1000),
                "encerrado_em", LocalDateTime.now().withNano(0), "encerrado_por", ator.assinatura()));
        h.log(ator, "PARTOGRAMA", "encerrou o partograma: " + d, t.get("bam"));
        return detalhe(ator, id);
    }
}
