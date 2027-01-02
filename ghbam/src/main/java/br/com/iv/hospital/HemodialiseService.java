package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Hemodialise (RDC 11/2014): pacientes, sessao com monitorizacao, reuso do dialisador, adequacao e agua. */
@ApplicationScoped
public class HemodialiseService {

    private static final List<String> SOROLOGIA = List.of("NEGATIVO", "POSITIVO", "DESCONHECIDO");

    @Inject
    HospDb h;

    public Map<String, Object> painel(Ator ator) {
        List<Map<String, Object>> curso = h.lista("SELECT s.*, d.paciente, d.bam, d.acesso, d.hbsag, CAST(extract(epoch FROM now() - s.inicio) / 60 AS int) AS minutos FROM dial_sessao s JOIN dial_paciente d ON d.id = s.iddial "
                + "WHERE s.unidade = :un AND (s.status = 'EM_CURSO' OR s.inicio > now() - interval '30 days') ORDER BY CASE s.status WHEN 'EM_CURSO' THEN 0 ELSE 1 END, s.inicio DESC LIMIT 1000", "un", ator.unidade());
        curso.stream().filter(s -> "EM_CURSO".equals(s.get("status"))).forEach(s -> s.put("alertas", alertas(s)));
        return p("sessoes", curso, "pacientes", h.lista("SELECT d.*, (SELECT ktv FROM dial_sessao s WHERE s.iddial = d.id AND ktv IS NOT NULL ORDER BY inicio DESC LIMIT 1) AS ultimo_ktv, "
                + "(SELECT max(inicio) FROM dial_sessao s WHERE s.iddial = d.id) AS ultima_sessao, d.acesso = 'CATETER_CURTO' AND d.acesso_data < current_date - 90 AS cateter_prolongado, "
                + "d.sorologia_em IS NULL OR d.sorologia_em < current_date - interval '6 months' AS sorologia_vencida FROM dial_paciente d WHERE d.unidade = :un AND (d.ativo OR d.criado_em > now() - interval '180 days') ORDER BY d.ativo DESC, d.paciente", "un", ator.unidade()),
                "agua", h.lista("SELECT * FROM dial_agua WHERE unidade = :un AND coletada_em > now() - interval '90 days' ORDER BY coletada_em DESC LIMIT 500", "un", ator.unidade()),
                "agua_hoje", h.contar("SELECT count(*) FROM dial_agua WHERE unidade = :un AND tipo = 'DIARIA' AND coletada_em >= current_date", "un", ator.unidade()) > 0);
    }

    private static List<String> alertas(Map<String, Object> s) {
        List<String> a = new ArrayList<>();
        List<?> m = (List<?>) s.get("monitor");
        LocalDateTime ultimo = LocalDateTime.parse(texto(s.get("inicio")));
        if (!m.isEmpty()) {
            Map<?, ?> u = (Map<?, ?>) m.get(m.size() - 1);
            a.addAll(DialiseRules.alertasMonitor((Integer) s.get("pas_pre"), u.get("pas") == null ? null : ((Number) u.get("pas")).intValue()));
            ultimo = LocalDateTime.parse(texto(u.get("em")));
        }
        long min = Duration.between(ultimo, LocalDateTime.now()).toMinutes();
        if (min > 60) a.add("Sem sinais vitais há " + min + " min.");
        return a;
    }

    @Transactional
    public void salvarPaciente(Ator ator, Entrada e) {
        Map<String, Object> c = p("tipo", e.opcao("tipo", "Tipo", List.of("AGUDO", "CRONICO")), "acesso", e.opcao("acesso", "Acesso vascular", List.of("FAV", "PROTESE", "CATETER_LONGO", "CATETER_CURTO")),
                "acesso_local", e.texto("acesso_local", "Local do acesso", 80), "acesso_data", e.data("acesso_data", "Data do acesso"), "peso_seco", e.numero("peso_seco", "Peso seco", "1", "400"),
                "turno", e.texto("turno", "Turno", 20), "hbsag", e.opcao("hbsag", "HBsAg", SOROLOGIA), "hcv", e.opcao("hcv", "Anti-HCV", SOROLOGIA), "hiv", e.opcao("hiv", "Anti-HIV", SOROLOGIA), "sorologia_em", e.data("sorologia_em", "Data da sorologia"));
        Object bam;
        if (e.tem("id")) {
            long id = e.id("id", "Paciente");
            Map<String, Object> d = h.travar("dial_paciente", id, ator);
            bam = d.get("bam");
            boolean ativo = e.logico("ativo");
            c.putAll(p("ativo", ativo, "motivo_saida", ativo ? null : e.motivo("motivo_saida", "Motivo da saída", 300)));
            h.alterar("dial_paciente", id, c);
        } else {
            Map<String, Object> pac = h.camposPaciente(e, ator);
            if (h.contar("SELECT count(*) FROM dial_paciente WHERE unidade = :un AND idpaciente = :p AND ativo", "un", ator.unidade(), "p", pac.get("idpaciente")) > 0) throw HospErro.conflito("O paciente já está na hemodiálise desta unidade.");
            bam = pac.get("bam");
            c.putAll(pac);
            c.put("criado_por", ator.assinatura());
            h.inserir("dial_paciente", c);
        }
        h.log(ator, "HEMODIALISE", "salvou o cadastro do paciente", bam);
    }

    @Transactional
    public void iniciar(Ator ator, Entrada e) {
        ator.exigir("Iniciar a sessão é da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
        Map<String, Object> d = h.travar("dial_paciente", e.id("iddial", "Paciente"), ator);
        if (!HospDb.sim(d.get("ativo"))) throw HospErro.conflito("Paciente inativo na hemodiálise.");
        if (h.contar("SELECT count(*) FROM dial_sessao WHERE iddial = :id AND status = 'EM_CURSO'", "id", longo(d.get("id"))) > 0) throw HospErro.conflito("O paciente já está em sessão.");
        String maquina = e.exigido("maquina", "Máquina", 40).toUpperCase();
        if (h.contar("SELECT count(*) FROM dial_sessao WHERE unidade = :un AND maquina = :m AND status = 'EM_CURSO'", "un", ator.unidade(), "m", maquina) > 0) throw HospErro.conflito("A máquina " + maquina + " está em uso.");
        int minutos = e.inteiroExigido("minutos_previstos", "Duração prevista", 30, 1440);
        Integer uf = e.inteiro("uf_prescrita", "Ultrafiltração", 0, 15000);
        int uso = e.tem("uso_numero") ? e.inteiroExigido("uso_numero", "Uso do dialisador", 1, 200) : 1;
        Integer vi = e.inteiro("volume_inicial", "Volume inicial", 1, 500);
        Integer va = e.inteiro("volume_atual", "Volume atual", 1, 500);
        Boolean residual = e.logicoLivre("residual_ok");
        BigDecimal peso = e.numeroExigido("peso_pre", "Peso antes", "1", "400");
        List<String> avisos = new ArrayList<>(DialiseRules.alertasInicio(texto(d.get("hbsag")), texto(d.get("hcv")), texto(d.get("hiv")), d.get("sorologia_em") == null ? null : LocalDate.parse(texto(d.get("sorologia_em"))),
                uso, vi, va, residual, minutos, uf, peso.doubleValue(), LocalDate.now()));
        Map<String, Object> agua = h.um("SELECT conforme FROM dial_agua WHERE unidade = :un AND tipo = 'DIARIA' AND coletada_em >= current_date ORDER BY coletada_em DESC LIMIT 1", "un", ator.unidade());
        if (agua == null) avisos.add("A água de hoje ainda não foi conferida.");
        else if (!HospDb.sim(agua.get("conforme"))) avisos.add("A última conferência da água de hoje está fora do padrão.");
        String assumido = e.assumir(avisos);
        h.inserir("dial_sessao", p("unidade", ator.unidade(), "iddial", longo(d.get("id")), "maquina", maquina, "minutos_previstos", minutos, "qb", e.inteiro("qb", "Fluxo de sangue", 20, 600), "qd", e.inteiro("qd", "Fluxo do dialisato", 100, 1000),
                "uf_prescrita", uf, "heparina", e.texto("heparina", "Heparina", 80), "dialisador", e.exigido("dialisador", "Dialisador", 80), "uso_numero", uso, "volume_inicial", vi, "volume_atual", va, "residual_ok", residual,
                "peso_pre", peso, "pas_pre", e.inteiroExigido("pas_pre", "PA sistólica", 30, 300), "pad_pre", e.inteiroExigido("pad_pre", "PA diastólica", 10, 200), "ureia_pre", e.numero("ureia_pre", "Ureia antes", "1", "600"),
                "inicio", e.momento("inicio", "Início"), "justificativa", assumido, "iniciada_por", ator.assinatura()));
        h.log(ator, "HEMODIALISE", "iniciou a sessão na máquina " + maquina + (assumido == null ? "" : ". " + assumido), d.get("bam"));
    }

    private Map<String, Object> emCurso(Ator ator, long id) {
        Map<String, Object> s = h.travar("dial_sessao", id, ator);
        if (!"EM_CURSO".equals(s.get("status"))) throw HospErro.conflito("Sessão já encerrada.");
        return s;
    }

    private Object bam(Map<String, Object> s) {
        return h.um("SELECT bam FROM dial_paciente WHERE id = :id", "id", longo(s.get("iddial"))).get("bam");
    }

    @Transactional
    public void monitorar(Ator ator, long id, Entrada e) {
        ator.exigir("Os sinais vitais são da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
        Map<String, Object> s = emCurso(ator, id);
        List<Object> m = new ArrayList<>((List<?>) s.get("monitor"));
        m.add(p("em", LocalDateTime.now().withNano(0).toString(), "pas", e.inteiroExigido("pas", "PA sistólica", 30, 300), "pad", e.inteiroExigido("pad", "PA diastólica", 10, 200), "fc", e.inteiroExigido("fc", "Frequência cardíaca", 20, 300),
                "pa_arterial", e.inteiro("pa_arterial", "Pressão arterial da linha", -500, 500), "pa_venosa", e.inteiro("pa_venosa", "Pressão venosa", -500, 500), "uf", e.inteiro("uf", "UF acumulada", 0, 15000),
                "intercorrencia", e.texto("intercorrencia", "Intercorrência", 300), "por", ator.assinatura()));
        h.alterar("dial_sessao", id, p("monitor", HospDb.json(m)));
        h.log(ator, "HEMODIALISE", "registrou sinais vitais na sessão " + id + (e.tem("intercorrencia") ? " com intercorrência" : ""), bam(s));
    }

    @Transactional
    public void encerrar(Ator ator, long id, Entrada e) {
        ator.exigir("Encerrar a sessão é da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
        Map<String, Object> s = emCurso(ator, id);
        LocalDateTime inicio = LocalDateTime.parse(texto(s.get("inicio")));
        LocalDateTime fim = e.momento("fim", "Fim");
        if (!fim.isAfter(inicio)) throw HospErro.invalido("O fim precisa ser depois do início.");
        double horas = Duration.between(inicio, fim).toMinutes() / 60.0;
        boolean antes = horas * 60 < ((Number) s.get("minutos_previstos")).intValue() * 0.9;
        String obs = antes ? e.motivo("observacao", "A sessão durou menos que o previsto: motivo", 1000) : e.texto("observacao", "Observação", 1000);
        BigDecimal pos = e.numeroExigido("peso_pos", "Peso depois", "1", "400");
        double pre = ((Number) s.get("peso_pre")).doubleValue();
        BigDecimal up = e.numero("ureia_pos", "Ureia depois", "1", "600");
        Double ktv = null;
        Double urr = null;
        if (up != null && s.get("ureia_pre") != null) {
            double ui = ((Number) s.get("ureia_pre")).doubleValue();
            ktv = DialiseRules.ktv(ui, up.doubleValue(), horas, pre, pos.doubleValue());
            urr = DialiseRules.urr(ui, up.doubleValue());
        }
        h.alterar("dial_sessao", id, p("status", antes ? "INTERROMPIDA" : "CONCLUIDA", "fim", fim, "peso_pos", pos, "pas_pos", e.inteiroExigido("pas_pos", "PA sistólica", 30, 300), "pad_pos", e.inteiroExigido("pad_pos", "PA diastólica", 10, 200),
                "ureia_pos", up, "ktv", dec(ktv, 2), "urr", dec(urr, 1), "observacao", obs, "encerrada_por", ator.assinatura()));
        h.log(ator, "HEMODIALISE", (antes ? "interrompeu" : "concluiu") + " a sessão " + id, bam(s));
    }

    private static BigDecimal dec(Double v, int casas) {
        return v == null ? null : BigDecimal.valueOf(v).setScale(casas, RoundingMode.HALF_UP);
    }

    @Transactional
    public Map<String, Object> agua(Ator ator, Entrada e) {
        String tipo = e.opcao("tipo", "Tipo de análise", List.of("DIARIA", "MICROBIOLOGICA"));
        String ponto = e.exigido("ponto", "Ponto de coleta", 80);
        BigDecimal cloro = e.numero("cloro", "Cloro total", "0", "20");
        Integer bact = e.inteiro("bacterias", "Bactérias", 0, 1000000);
        if ("DIARIA".equals(tipo) && cloro == null) throw HospErro.invalido("Informe: Cloro total.");
        if ("MICROBIOLOGICA".equals(tipo) && bact == null) throw HospErro.invalido("Informe: Bactérias.");
        BigDecimal cond = e.numero("condutividade", "Condutividade", "0", "5000");
        BigDecimal endo = e.numero("endotoxina", "Endotoxina", "0", "1000");
        Boolean coli = e.logicoLivre("coliformes");
        List<String> fora = DialiseRules.agua(cloro, cond, bact, endo, coli, e.logico("dialisato"));
        h.inserir("dial_agua", p("unidade", ator.unidade(), "coletada_em", e.momento("coletada_em", "Coleta"), "tipo", tipo, "ponto", ponto + (e.logico("dialisato") ? " (dialisato)" : ""), "cloro", cloro, "ph", e.numero("ph", "pH", "0", "14"),
                "condutividade", cond, "bacterias", bact, "endotoxina", endo, "coliformes", coli, "conforme", fora.isEmpty(), "conduta", fora.isEmpty() ? e.texto("conduta", "Conduta", 1000) : String.join(" ", fora) + " | " + e.motivo("conduta", "Conduta (resultado fora do padrão: " + String.join(" ", fora) + ")", 700), "por", ator.assinatura()));
        h.log(ator, "HEMODIALISE", "registrou análise da água em " + ponto + (fora.isEmpty() ? "" : " FORA DO PADRÃO"), null);
        return p("conforme", fora.isEmpty(), "alertas", fora);
    }

    public Map<String, Object> indicadores(Ator ator, LocalDate de, LocalDate ate) {
        return p("geral", h.um("SELECT count(*) AS sessoes, count(DISTINCT iddial) AS pacientes, count(*) FILTER (WHERE s.status = 'INTERROMPIDA') AS interrompidas, count(ktv) AS com_ktv, "
                + "count(*) FILTER (WHERE ktv >= 1.2) AS ktv_adequado, round(avg(ktv), 2) AS ktv_medio, count(*) FILTER (WHERE uso_numero > 1) AS com_reuso, count(*) FILTER (WHERE justificativa IS NOT NULL) AS com_justificativa, "
                + "count(*) FILTER (WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(s.monitor) m WHERE CAST(m ->> 'pas' AS int) < 90)) AS com_hipotensao "
                + "FROM dial_sessao s WHERE s.unidade = :un AND s.inicio >= :de AND s.inicio < :ate", "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay()),
                "acessos", h.lista("SELECT acesso, count(*) AS total FROM dial_paciente WHERE unidade = :un AND ativo GROUP BY 1 ORDER BY 2 DESC", "un", ator.unidade()),
                "agua_fora", h.contar("SELECT count(*) FROM dial_agua WHERE unidade = :un AND NOT conforme AND coletada_em >= :de AND coletada_em < :ate", "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay()));
    }
}
