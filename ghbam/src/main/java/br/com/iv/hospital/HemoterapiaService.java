package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Agencia transfusional: estoque de bolsas, requisicao, compatibilidade, transfusao a beira-leito e hemovigilancia. */
@ApplicationScoped
public class HemoterapiaService {

    private static final List<String> TIPOS_REACAO = List.of("FEBRIL_NAO_HEMOLITICA", "ALERGICA", "HEMOLITICA_AGUDA", "HEMOLITICA_TARDIA",
            "TRALI", "SOBRECARGA_CIRCULATORIA", "CONTAMINACAO_BACTERIANA", "HIPOTENSAO", "OUTRA");

    @Inject
    HospDb h;

    private static LocalDateTime hora(Object v) {
        return v == null ? null : LocalDateTime.parse(texto(v));
    }

    public Map<String, Object> painel(Ator ator) {
        List<Map<String, Object>> reqs = h.lista("SELECT * FROM hemo_requisicao WHERE unidade = :un AND (status = 'ABERTA' OR solicitado_em > now() - interval '7 days' "
                + "OR EXISTS (SELECT 1 FROM hemo_transfusao t WHERE t.idrequisicao = hemo_requisicao.id AND t.status IN ('RESERVADA','ENTREGUE','EM_CURSO'))) "
                + "ORDER BY CASE modalidade WHEN 'EXTREMA_URGENCIA' THEN 0 WHEN 'URGENCIA' THEN 1 WHEN 'ROTINA' THEN 2 ELSE 3 END, solicitado_em", "un", ator.unidade());
        List<Map<String, Object>> transf = h.lista("SELECT t.*, b.numero, b.produto, b.abo, b.rh, b.validade, b.volume_ml AS volume_bolsa, r.paciente, r.bam, "
                + "r.abo AS abo_paciente, r.rh AS rh_paciente, CAST(extract(epoch FROM now() - t.inicio) / 60 AS int) AS minutos FROM hemo_transfusao t "
                + "JOIN hemo_bolsa b ON b.id = t.idbolsa JOIN hemo_requisicao r ON r.id = t.idrequisicao WHERE t.unidade = :un AND t.status <> 'CANCELADA' "
                + "AND (t.status IN ('RESERVADA','ENTREGUE','EM_CURSO') OR t.reservada_em > now() - interval '7 days') ORDER BY t.id DESC", "un", ator.unidade());
        return p("requisicoes", reqs, "transfusoes", transf, "agencia", ator.tem("phemoagencia", "kadm"));
    }

    public List<Map<String, Object>> estoque(Ator ator) {
        return h.lista("SELECT b.*, b.validade < now() AS vencida, b.validade < now() + interval '3 days' AS vence_logo FROM hemo_bolsa b "
                + "WHERE b.unidade = :un AND (b.status IN ('DISPONIVEL','RESERVADA','ENTREGUE') OR b.recebida_em > now() - interval '30 days') "
                + "ORDER BY CASE b.status WHEN 'DISPONIVEL' THEN 0 WHEN 'RESERVADA' THEN 1 ELSE 2 END, b.validade", "un", ator.unidade());
    }

    @Transactional
    public void receberBolsa(Ator ator, Entrada e) {
        LocalDateTime validade = e.dataHora("validade", "Validade");
        if (validade == null) throw HospErro.invalido("Informe: Validade.");
        if (validade.isBefore(LocalDateTime.now())) throw HospErro.invalido("A bolsa está vencida: devolva ao fornecedor.");
        String numero = e.exigido("numero", "Número da bolsa", 40).toUpperCase();
        String produto = e.opcao("produto", "Hemocomponente", HemoRules.PRODUTOS);
        if (h.contar("SELECT count(*) FROM hemo_bolsa WHERE unidade = :un AND numero = :n AND produto = :p", "un", ator.unidade(), "n", numero, "p", produto) > 0) {
            throw HospErro.conflito("Essa bolsa já foi recebida.");
        }
        h.inserir("hemo_bolsa", p("unidade", ator.unidade(), "numero", numero, "produto", produto, "abo", e.opcao("abo", "ABO", HemoRules.ABO),
                "rh", e.opcao("rh", "Rh", HemoRules.RH), "volume_ml", e.inteiro("volume_ml", "Volume", 5, 1000), "validade", validade,
                "fornecedor", e.exigido("fornecedor", "Hemocentro fornecedor", 120), "temperatura", e.numero("temperatura", "Temperatura na chegada", "-90", "40"),
                "irradiada", e.logico("irradiada"), "filtrada", e.logico("filtrada"), "fenotipo", e.texto("fenotipo", "Fenótipo", 120),
                "recebida_em", LocalDateTime.now().withNano(0), "recebida_por", ator.assinatura()));
        h.log(ator, "HEMOTERAPIA", "recebeu a bolsa " + numero + " (" + produto + ")", null);
    }

    @Transactional
    public void baixarBolsa(Ator ator, long id, Entrada e) {
        Map<String, Object> b = h.travar("hemo_bolsa", id, ator);
        if (!"DISPONIVEL".equals(b.get("status"))) throw HospErro.conflito("Só dá para descartar ou devolver bolsa disponível.");
        String destino = e.opcao("destino", "Destino", List.of("DESCARTADA", "DEVOLVIDA"));
        String motivo = e.motivo("motivo", "Motivo", 300);
        h.alterar("hemo_bolsa", id, p("status", destino, "motivo", motivo));
        h.log(ator, "HEMOTERAPIA", destino.toLowerCase() + " a bolsa " + b.get("numero") + ": " + motivo, null);
    }

    @Transactional
    public Long requisitar(Ator ator, Entrada e) {
        ator.exigir("A requisição de transfusão é do médico.", "kmedico");
        Map<String, Object> campos = h.camposPaciente(e, ator);
        String modalidade = e.opcao("modalidade", "Modalidade", List.of("PROGRAMADA", "ROTINA", "URGENCIA", "EXTREMA_URGENCIA"));
        LocalDateTime programada = e.dataHora("data_programada", "Data programada");
        if ("PROGRAMADA".equals(modalidade) && programada == null) throw HospErro.invalido("Informe: Data programada.");
        campos.putAll(p("produto", e.opcao("produto", "Hemocomponente", HemoRules.PRODUTOS), "quantidade", e.inteiroExigido("quantidade", "Quantidade", 1, 30),
                "modalidade", modalidade, "data_programada", programada, "indicacao", e.motivo("indicacao", "Indicação clínica", 500),
                "hemoglobina", e.numero("hemoglobina", "Hemoglobina", "1", "25"), "plaquetas", e.inteiro("plaquetas", "Plaquetas", 0, 2000000),
                "rni", e.numero("rni", "RNI", "0.5", "20"), "peso", e.numero("peso", "Peso", "0.3", "400"),
                "transfusao_previa", e.logico("transfusao_previa"), "reacao_previa", e.texto("reacao_previa", "Reação anterior", 300),
                "gestante", e.logico("gestante"), "solicitado_por", ator.assinatura()));
        Long id = h.inserir("hemo_requisicao", campos);
        h.log(ator, "HEMOTERAPIA", "requisitou " + campos.get("quantidade") + " de " + campos.get("produto") + " (" + modalidade + ")", campos.get("bam"));
        return id;
    }

    private Map<String, Object> requisicaoAberta(Ator ator, long id) {
        Map<String, Object> r = h.travar("hemo_requisicao", id, ator);
        if (!"ABERTA".equals(r.get("status"))) throw HospErro.conflito("Requisição já encerrada.");
        return r;
    }

    @Transactional
    public void cancelarRequisicao(Ator ator, long id, Entrada e) {
        Map<String, Object> r = requisicaoAberta(ator, id);
        if (h.contar("SELECT count(*) FROM hemo_transfusao WHERE idrequisicao = :id AND status <> 'CANCELADA'", "id", id) > 0) {
            throw HospErro.conflito("Há bolsa ligada a esta requisição: encerre em vez de cancelar.");
        }
        String motivo = e.motivo("motivo", "Motivo", 300);
        h.alterar("hemo_requisicao", id, p("status", "CANCELADA", "motivo", motivo));
        h.log(ator, "HEMOTERAPIA", "cancelou a requisição " + id + ": " + motivo, r.get("bam"));
    }

    @Transactional
    public void encerrarRequisicao(Ator ator, long id) {
        Map<String, Object> r = requisicaoAberta(ator, id);
        h.alterar("hemo_requisicao", id, p("status", "ATENDIDA"));
        h.log(ator, "HEMOTERAPIA", "encerrou a requisição " + id, r.get("bam"));
    }

    @Transactional
    public void amostra(Ator ator, long id, Entrada e) {
        Map<String, Object> r = requisicaoAberta(ator, id);
        // Etiquetar a amostra de outro paciente e a maior causa de reacao hemolitica: confirma o BAM da pulseira.
        if (e.inteiroExigido("bam_conferido", "BAM da pulseira", 1, Integer.MAX_VALUE) != inteiro(r.get("bam"))) {
            throw HospErro.conflito("O BAM da pulseira não é o desta requisição. Não colha a amostra.");
        }
        // Amostra nova derruba a tipagem da anterior: os testes sao da amostra, nao da requisicao.
        h.alterar("hemo_requisicao", id, p("amostra_em", e.momento("amostra_em", "Hora da coleta"), "amostra_por", ator.assinatura(),
                "abo", null, "rh", null, "pai", null, "tipagem_em", null, "tipagem_por", null));
        h.log(ator, "HEMOTERAPIA", "colheu a amostra pré-transfusional da requisição " + id, r.get("bam"));
    }

    @Transactional
    public void tipagem(Ator ator, long id, Entrada e) {
        Map<String, Object> r = requisicaoAberta(ator, id);
        if (r.get("amostra_em") == null) throw HospErro.conflito("Registre primeiro a coleta da amostra.");
        String abo = e.opcao("abo", "ABO", HemoRules.ABO);
        String rh = e.opcao("rh", "Rh", HemoRules.RH);
        Map<String, Object> antes = h.um("SELECT abo, rh FROM hemo_requisicao WHERE idpaciente = :p AND id <> :id AND abo IS NOT NULL ORDER BY tipagem_em DESC LIMIT 1",
                "p", inteiro(r.get("idpaciente")), "id", id);
        List<String> avisos = new ArrayList<>();
        if (antes != null && !(abo.equals(antes.get("abo")) && rh.equals(antes.get("rh")))) {
            avisos.add("Tipagem diferente da anterior deste paciente (" + antes.get("abo") + antes.get("rh") + "). Suspeite de troca de amostra e colha outra.");
        }
        String assumido = e.assumir(avisos);
        h.alterar("hemo_requisicao", id, p("abo", abo, "rh", rh, "pai", e.opcao("pai", "Pesquisa de anticorpos irregulares", List.of("NEGATIVA", "POSITIVA")),
                "tipagem_em", LocalDateTime.now().withNano(0), "tipagem_por", ator.assinatura()));
        h.log(ator, "HEMOTERAPIA", "tipou " + abo + rh + " na requisição " + id + (assumido == null ? "" : ". " + assumido), r.get("bam"));
    }

    @Transactional
    public void reservar(Ator ator, long id, Entrada e) {
        Map<String, Object> r = requisicaoAberta(ator, id);
        Map<String, Object> b = h.travar("hemo_bolsa", e.id("idbolsa", "Bolsa"), ator);
        if (!"DISPONIVEL".equals(b.get("status"))) throw HospErro.conflito("A bolsa " + b.get("numero") + " não está mais disponível.");
        if (!b.get("produto").equals(r.get("produto"))) throw HospErro.conflito("A bolsa é de outro hemocomponente.");
        boolean hemacias = "HEMACIAS".equals(b.get("produto"));
        String compat = hemacias ? e.opcao("compatibilidade", "Prova de compatibilidade", List.of("COMPATIVEL", "INCOMPATIVEL", "NAO_REALIZADA")) : "NAO_SE_APLICA";
        String assumido = e.assumir(HemoRules.alertasReserva(texto(b.get("produto")), (String) r.get("abo"), (String) r.get("rh"), (String) r.get("pai"),
                hora(r.get("amostra_em")), texto(b.get("abo")), texto(b.get("rh")), hora(b.get("validade")), compat, LocalDateTime.now()));
        h.inserir("hemo_transfusao", p("unidade", ator.unidade(), "idrequisicao", id, "idbolsa", longo(b.get("id")), "compatibilidade", compat,
                "reservada_por", ator.assinatura(), "justificativa", assumido));
        h.alterar("hemo_bolsa", longo(b.get("id")), p("status", "RESERVADA"));
        h.log(ator, "HEMOTERAPIA", "reservou a bolsa " + b.get("numero") + (assumido == null ? "" : ". " + assumido), r.get("bam"));
    }

    @Transactional
    public void agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> t = h.travar("hemo_transfusao", id, ator);
        Map<String, Object> b = h.travar("hemo_bolsa", longo(t.get("idbolsa")), ator);
        Map<String, Object> r = h.um("SELECT * FROM hemo_requisicao WHERE id = :id", "id", longo(t.get("idrequisicao")));
        String status = texto(t.get("status"));
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        String texto;
        switch (acao) {
            case "liberar-bolsa" -> {
                ator.exigir("Ação da agência transfusional.", "phemoagencia", "kadm");
                exigir(status, "RESERVADA", "ENTREGUE");
                String motivo = e.motivo("motivo", "Motivo", 300);
                h.alterar("hemo_transfusao", id, p("status", "CANCELADA", "justificativa", motivo));
                // Bolsa que saiu da agencia so volta ao estoque se a agencia confirmar a cadeia de frio.
                boolean volta = "RESERVADA".equals(status) || e.logico("cadeia_frio");
                h.alterar("hemo_bolsa", longo(b.get("id")), p("status", volta ? "DISPONIVEL" : "DESCARTADA", "motivo", volta ? null : motivo));
                texto = "desfez a reserva da bolsa " + b.get("numero") + ": " + motivo;
            }
            case "entregar" -> {
                ator.exigir("Ação da agência transfusional.", "phemoagencia", "kadm");
                exigir(status, "RESERVADA");
                h.alterar("hemo_transfusao", id, p("status", "ENTREGUE", "entregue_em", agora, "entregue_por", ator.assinatura(),
                        "recebida_por", e.exigido("recebida_por", "Quem recebeu", 160)));
                h.alterar("hemo_bolsa", longo(b.get("id")), p("status", "ENTREGUE"));
                texto = "entregou a bolsa " + b.get("numero");
            }
            case "instalar" -> {
                ator.exigir("A instalação é da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
                exigir(status, "ENTREGUE");
                if (e.inteiroExigido("bam_conferido", "BAM da pulseira", 1, Integer.MAX_VALUE) != inteiro(r.get("bam"))) {
                    throw HospErro.conflito("PACIENTE ERRADO: o BAM da pulseira não é o da bolsa. Não instale.");
                }
                if (!texto(b.get("numero")).equalsIgnoreCase(e.exigido("bolsa_conferida", "Número da bolsa", 40))) {
                    throw HospErro.conflito("BOLSA ERRADA: o número lido não é o da bolsa reservada. Não instale.");
                }
                String conferente = e.exigido("conferida_por", "Segundo profissional que conferiu", 160);
                if (conferente.contains(ator.matricula())) throw HospErro.invalido("A conferência precisa ser de outro profissional.");
                String assumido = e.assumir(HemoRules.alertasInstalacao(hora(t.get("entregue_em")), hora(b.get("validade")), agora));
                h.alterar("hemo_transfusao", id, p("status", "EM_CURSO", "inicio", agora, "instalada_por", ator.assinatura(), "conferida_por", conferente,
                        "sinais", HospDb.json(List.of(sinais(e, agora, ator))), "justificativa", juntar(t.get("justificativa"), assumido)));
                texto = "instalou a bolsa " + b.get("numero") + ", conferida por " + conferente + (assumido == null ? "" : ". " + assumido);
            }
            case "sinais" -> {
                ator.exigir("Os sinais vitais são da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
                exigir(status, "EM_CURSO");
                List<Object> lista = new ArrayList<>((List<?>) t.get("sinais"));
                lista.add(sinais(e, agora, ator));
                h.alterar("hemo_transfusao", id, p("sinais", HospDb.json(lista)));
                texto = "registrou sinais vitais na transfusão da bolsa " + b.get("numero");
            }
            case "concluir", "interromper" -> {
                ator.exigir("O encerramento é da enfermagem ou do médico.", "kenfermagem", "ktcenfermagem", "kmedico");
                exigir(status, "EM_CURSO");
                boolean interrompe = "interromper".equals(acao);
                List<String> avisos = new ArrayList<>();
                if (!interrompe && Duration.between(hora(t.get("inicio")), agora).toMinutes() > HemoRules.HORAS_MAXIMO_INFUSAO * 60) {
                    avisos.add("A transfusão passou de 4 horas, o tempo máximo permitido.");
                }
                String assumido = interrompe ? "Interrompida: " + e.motivo("motivo", "Motivo da interrupção", 500) : e.assumir(avisos);
                h.alterar("hemo_transfusao", id, p("status", interrompe ? "INTERROMPIDA" : "CONCLUIDA", "fim", agora, "encerrada_por", ator.assinatura(),
                        "volume_ml", e.inteiroExigido("volume_ml", "Volume infundido", 0, 2000), "justificativa", juntar(t.get("justificativa"), assumido)));
                h.alterar("hemo_bolsa", longo(b.get("id")), p("status", "TRANSFUNDIDA"));
                texto = (interrompe ? "interrompeu" : "concluiu") + " a transfusão da bolsa " + b.get("numero") + (assumido == null ? "" : ". " + assumido);
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        h.log(ator, "HEMOTERAPIA", texto, r.get("bam"));
    }

    private static void exigir(String atual, String... aceitos) {
        if (!List.of(aceitos).contains(atual)) throw HospErro.conflito("Esta transfusão mudou de situação. Atualize a tela.");
    }

    private static String juntar(Object antes, String novo) {
        return novo == null ? (String) antes : antes == null ? novo : antes + "\n" + novo;
    }

    private static Map<String, Object> sinais(Entrada e, LocalDateTime agora, Ator ator) {
        return p("em", agora.toString(), "pas", e.inteiroExigido("pas", "Pressão sistólica", 30, 300), "pad", e.inteiroExigido("pad", "Pressão diastólica", 10, 200),
                "fc", e.inteiroExigido("fc", "Frequência cardíaca", 20, 300), "temp", e.numeroExigido("temp", "Temperatura", "30", "43"),
                "sat", e.inteiro("sat", "Saturação", 30, 100), "por", ator.assinatura());
    }

    /** Alertas da transfusao em curso, calculados sobre o que ja foi registrado. */
    public List<String> alertas(Map<String, Object> t) {
        List<String> a = new ArrayList<>();
        if ("EM_CURSO".equals(t.get("status")) && t.get("sinais") instanceof List<?> s && !s.isEmpty()) {
            Map<?, ?> ini = (Map<?, ?>) s.get(0);
            Map<?, ?> fim = (Map<?, ?>) s.get(s.size() - 1);
            long min = Duration.between(hora(t.get("inicio")), LocalDateTime.now()).toMinutes();
            a.addAll(HemoRules.suspeitaReacao(dec(ini.get("temp")), dec(fim.get("temp")), ent(ini.get("pas")), ent(fim.get("pas")), ent(fim.get("sat"))));
            if (s.size() == 1 && min >= 10) a.add("Faltam os sinais vitais dos primeiros 10 minutos.");
            if (min > HemoRules.HORAS_MAXIMO_INFUSAO * 60) a.add("Passou de 4 horas: encerre a transfusão.");
        }
        if ("ENTREGUE".equals(t.get("status")) && Duration.between(hora(t.get("entregue_em")), LocalDateTime.now()).toMinutes() > HemoRules.MINUTOS_PARA_INSTALAR) {
            a.add("Bolsa entregue há mais de 30 minutos e não instalada.");
        }
        return a;
    }

    private static Double dec(Object v) {
        return v == null ? null : ((Number) v).doubleValue();
    }

    private static Integer ent(Object v) {
        return v == null ? null : ((Number) v).intValue();
    }

    @Transactional
    public void reacao(Ator ator, long id, Entrada e) {
        ator.exigir("A reação é registrada pela assistência ou pela agência.", "kenfermagem", "ktcenfermagem", "kmedico", "phemoagencia");
        Map<String, Object> t = h.travar("hemo_transfusao", id, ator);
        if (t.get("inicio") == null) throw HospErro.conflito("A transfusão ainda não começou.");
        Map<String, Object> r = h.um("SELECT bam FROM hemo_requisicao WHERE id = :id", "id", longo(t.get("idrequisicao")));
        String tipo = e.opcao("tipo", "Tipo de reação", TIPOS_REACAO);
        h.inserir("hemo_reacao", p("unidade", ator.unidade(), "idtransfusao", id, "ocorrida_em", e.momento("ocorrida_em", "Hora da reação"),
                "sinais", e.motivo("sinais", "Sinais e sintomas", 500), "tipo", tipo, "gravidade", e.opcao("gravidade", "Gravidade", List.of("LEVE", "MODERADA", "GRAVE", "OBITO")),
                "conduta", e.motivo("conduta", "Conduta", 1000), "notivisa", e.texto("notivisa", "Número no Notivisa", 40), "registrado_por", ator.assinatura()));
        h.log(ator, "HEMOTERAPIA", "registrou reação transfusional " + tipo + " na transfusão " + id, r.get("bam"));
    }

    @Transactional
    public void notivisa(Ator ator, long id, Entrada e) {
        h.travar("hemo_reacao", id, ator);
        String numero = e.exigido("notivisa", "Número no Notivisa", 40);
        h.alterar("hemo_reacao", id, p("notivisa", numero));
        h.log(ator, "HEMOTERAPIA", "informou a notificação " + numero + " da reação " + id, null);
    }

    public Map<String, Object> hemovigilancia(Ator ator, LocalDate de, LocalDate ate) {
        Object[] x = { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay() };
        return p("reacoes", h.lista("SELECT a.*, b.numero, b.produto, r.paciente, r.bam, a.notivisa IS NULL AND (a.gravidade = 'OBITO' AND a.ocorrida_em < now() - interval '48 hours') AS atrasada "
                + "FROM hemo_reacao a JOIN hemo_transfusao t ON t.id = a.idtransfusao JOIN hemo_bolsa b ON b.id = t.idbolsa JOIN hemo_requisicao r ON r.id = t.idrequisicao "
                + "WHERE a.unidade = :un AND a.ocorrida_em >= :de AND a.ocorrida_em < :ate ORDER BY a.ocorrida_em DESC", x),
                "resumo", h.um("SELECT count(*) AS transfusoes, count(*) FILTER (WHERE fim - inicio > interval '4 hours') AS acima_4h, "
                        + "count(*) FILTER (WHERE justificativa IS NOT NULL) AS com_justificativa FROM hemo_transfusao "
                        + "WHERE unidade = :un AND inicio >= :de AND inicio < :ate", x),
                "produtos", h.lista("SELECT b.produto, count(*) AS total FROM hemo_transfusao t JOIN hemo_bolsa b ON b.id = t.idbolsa "
                        + "WHERE t.unidade = :un AND t.inicio >= :de AND t.inicio < :ate GROUP BY 1 ORDER BY 2 DESC", x),
                "descartes", h.contar("SELECT count(*) FROM hemo_bolsa WHERE unidade = :un AND status = 'DESCARTADA' AND recebida_em >= :de AND recebida_em < :ate", x));
    }
}
