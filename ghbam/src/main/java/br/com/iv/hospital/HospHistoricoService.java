package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.sim;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Leva ao historico e ao prontuario completo o que os servicos hospitalares registram do paciente: partograma,
 * hemoterapia, hemodialise, quimioterapia, regulacao externa e coleta do laboratorio (o laudo liberado ja entra como
 * RESULTADO_LAB). Ouvidoria fica de fora de proposito: manifestacao e sigilosa e nao faz parte do prontuario.
 */
@ApplicationScoped
public class HospHistoricoService {

    private static final Logger LOG = Logger.getLogger(HospHistoricoService.class);

    private static final Map<String, String> NOMES = Map.ofEntries(
            Map.entry("ESPONTANEO", "Espontâneo"), Map.entry("INDUZIDO", "Induzido"), Map.entry("VAGINAL", "Parto vaginal"), Map.entry("FORCEPS", "Fórceps"),
            Map.entry("VACUO", "Vácuo-extrator"), Map.entry("CESAREA", "Cesárea"), Map.entry("TRANSFERENCIA", "Transferência"), Map.entry("NAO_ERA_TP", "Não era trabalho de parto"),
            Map.entry("FEMININO", "Feminino"), Map.entry("MASCULINO", "Masculino"), Map.entry("IGNORADO", "Ignorado"),
            Map.entry("HEMACIAS", "Concentrado de hemácias"), Map.entry("PLAQUETAS", "Plaquetas"), Map.entry("PLASMA", "Plasma fresco"), Map.entry("CRIO", "Crioprecipitado"),
            Map.entry("PROGRAMADA", "Programada"), Map.entry("ROTINA", "Rotina"), Map.entry("URGENCIA", "Urgência"), Map.entry("EXTREMA_URGENCIA", "Extrema urgência"),
            Map.entry("NEGATIVA", "Negativa"), Map.entry("POSITIVA", "Positiva"), Map.entry("COMPATIVEL", "Compatível"), Map.entry("INCOMPATIVEL", "Incompatível"),
            Map.entry("NAO_REALIZADA", "Não realizada"), Map.entry("NAO_SE_APLICA", "Não se aplica"),
            Map.entry("FEBRIL_NAO_HEMOLITICA", "Febril não hemolítica"), Map.entry("ALERGICA", "Alérgica"), Map.entry("HEMOLITICA_AGUDA", "Hemolítica aguda"),
            Map.entry("HEMOLITICA_TARDIA", "Hemolítica tardia"), Map.entry("TRALI", "TRALI (lesão pulmonar)"), Map.entry("SOBRECARGA_CIRCULATORIA", "Sobrecarga circulatória"),
            Map.entry("CONTAMINACAO_BACTERIANA", "Contaminação bacteriana"), Map.entry("HIPOTENSAO", "Hipotensão"), Map.entry("OBITO", "Óbito"),
            Map.entry("AGUDO", "Agudo"), Map.entry("CRONICO", "Crônico"), Map.entry("FAV", "Fístula (FAV)"), Map.entry("PROTESE", "Prótese"),
            Map.entry("CATETER_LONGO", "Cateter de longa permanência"), Map.entry("CATETER_CURTO", "Cateter de curta permanência"),
            Map.entry("VALIDADO", "Validado pela farmácia"), Map.entry("ADMINISTRACAO", "Em administração"), Map.entry("CONCLUIDO", "Concluído"), Map.entry("CONCLUIDA", "Concluída"),
            Map.entry("HIPERSENSIBILIDADE", "Hipersensibilidade"), Map.entry("INTERNACAO", "Internação"), Map.entry("A_ENVIAR", "A enviar"), Map.entry("FALTOU", "Paciente faltou"),
            Map.entry("VERMELHO", "Vermelho: emergência"), Map.entry("AMARELO", "Amarelo: urgência"), Map.entry("VERDE", "Verde: não urgente"), Map.entry("AZUL", "Azul: eletivo"));
    private static final Map<String, String> LIQUIDO = Map.of("I", "bolsa íntegra", "C", "claro", "M1", "mecônio +", "M2", "mecônio ++", "M3", "mecônio +++", "S", "sanguinolento");
    private static final Map<String, String> POSICAO = Map.of("A", "anterior", "P", "posterior", "T", "transversa");
    private static final Map<String, String> DESACELERACAO = Map.of("N", "sem desaceleração", "E", "desaceleração precoce", "V", "desaceleração variável", "L", "desaceleração tardia");
    private static final Map<String, String> POSTURA = Map.of("MO", "em movimento ou verticalizada", "SU", "deitada de costas");

    @Inject
    HospDb h;

    /** Um modulo com falha nao derruba o historico nem os outros modulos. */
    public List<Map<String, Object>> eventos(Collection<Integer> bams) {
        List<Map<String, Object>> r = new ArrayList<>();
        if (bams.isEmpty()) return r;
        String dosBams = ".bam IN (" + bams.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")";
        juntar(r, "partograma", () -> partogramas(dosBams));
        juntar(r, "hemoterapia", () -> hemoterapia(dosBams));
        juntar(r, "hemodialise", () -> hemodialise(dosBams));
        juntar(r, "quimioterapia", () -> quimioterapia(dosBams));
        juntar(r, "regulacao externa", () -> regulacao(dosBams));
        juntar(r, "coleta do laboratorio", () -> coletas(dosBams));
        return r;
    }

    private static void juntar(List<Map<String, Object>> r, String modulo, Supplier<List<Map<String, Object>>> leitura) {
        try {
            r.addAll(leitura.get());
        } catch (RuntimeException e) {
            LOG.warn("[HISTORICO_HOSPITALAR] " + modulo + " indisponivel no historico: " + e.getMessage());
        }
    }

    private static Map<Object, List<Map<String, Object>>> por(String coluna, List<Map<String, Object>> linhas) {
        return linhas.stream().collect(Collectors.groupingBy(x -> x.get(coluna)));
    }

    // ===== Partograma =====
    private List<Map<String, Object>> partogramas(String dosBams) {
        List<Map<String, Object>> partos = h.lista("SELECT t.* FROM parto_trabalho t WHERE t" + dosBams);
        if (partos.isEmpty()) return partos;
        var regs = por("idtrabalho", h.lista("SELECT r.* FROM parto_registro r JOIN parto_trabalho t ON t.id = r.idtrabalho WHERE t" + dosBams + " ORDER BY r.momento, r.id"));
        return partos.stream().map(t -> partograma(t, regs.getOrDefault(t.get("id"), List.of()))).toList();
    }

    static Map<String, Object> partograma(Map<String, Object> t, List<Map<String, Object>> regs) {
        boolean ativo = "ATIVO".equals(t.get("status"));
        return evento("PARTOGRAMA", ativo ? "Partograma em andamento" : "Partograma: " + nome(t.get("desfecho")), t.get("id"), t, t.get("inicio_fase_ativa"), t.get("criado_por"),
                ativo ? "Em andamento" : "Encerrado", p(
                        "Gestação", "G" + texto(t.get("gestacoes")) + " P" + texto(t.get("partos")) + ", " + texto(t.get("ig_semanas")) + " semanas e " + texto(t.get("ig_dias")) + " dia(s)",
                        "Início do trabalho de parto", nome(t.get("inicio")), "Início da fase ativa", dh(t.get("inicio_fase_ativa")), "Bolsa rota", dh(t.get("bolsa_rota_em")),
                        "Período expulsivo", dh(t.get("expulsivo_em")), "Fatores de risco", t.get("riscos"),
                        "Avaliações", linhas(regs, HospHistoricoService::avaliacao),
                        "Desfecho", nome(t.get("desfecho")), "Nascimento", dh(t.get("nascimento_em")),
                        "Recém-nascido", frase(nome(t.get("sexo_rn")), med("", t.get("peso_rn"), " g"), med("Apgar 1º min ", t.get("apgar1"), ""), med("Apgar 5º min ", t.get("apgar5"), "")),
                        "Perda sanguínea", med("", t.get("perda_sanguinea"), " mL"), "Observação do desfecho", t.get("desfecho_obs"),
                        "Encerrado por", assinado(t.get("encerrado_por"), t.get("encerrado_em"))));
    }

    private static String avaliacao(Map<String, Object> r) {
        String alertas = r.get("alertas") instanceof List<?> a ? a.stream().map(String::valueOf).collect(Collectors.joining(" ")) : "";
        return (r.get("anulado_motivo") == null ? "" : "[ANULADA por " + texto(r.get("anulado_por")) + ": " + r.get("anulado_motivo") + "] ")
                + dh(r.get("momento")) + " - " + frase(med("BCF ", r.get("fcf"), " bpm"), DESACELERACAO.get(texto(r.get("desaceleracao"))),
                        med("", r.get("contracoes"), " contrações em 10 min"), med("duração ", r.get("duracao"), " s"), med("dilatação ", r.get("dilatacao"), " cm"), med("descida ", r.get("descida"), "/5"),
                        med("posição ", POSICAO.get(texto(r.get("posicao_fetal"))), ""), med("líquido ", LIQUIDO.get(texto(r.get("liquido"))), ""),
                        cruzes("bossa ", r.get("bossa")), cruzes("moldagem ", r.get("moldagem")), pa(r.get("pas"), r.get("pad")), med("pulso ", r.get("pulso"), ""), med("", r.get("temperatura"), " °C"),
                        cruzes("proteinúria ", r.get("proteinuria")), cruzes("cetonúria ", r.get("cetonuria")), simNao("acompanhante", r.get("acompanhante")), simNao("alívio da dor", r.get("alivio_dor")),
                        simNao("líquido por via oral", r.get("liquido_oral")), POSTURA.get(texto(r.get("postura"))), med("ocitocina ", r.get("ocitocina"), ""), med("medicação: ", r.get("medicacao"), ""),
                        med("avaliação: ", r.get("avaliacao"), ""), med("plano: ", r.get("plano"), ""), med("ALERTA: ", alertas, ""), med("por ", r.get("registrado_por"), ""));
    }

    // ===== Hemoterapia =====
    private List<Map<String, Object>> hemoterapia(String dosBams) {
        List<Map<String, Object>> r = new ArrayList<>();
        List<Map<String, Object>> pedidos = h.lista("SELECT r.* FROM hemo_requisicao r WHERE r" + dosBams);
        if (pedidos.isEmpty()) return r;
        pedidos.forEach(q -> r.add(requisicao(q)));
        var reacoes = por("idtransfusao", h.lista("SELECT a.* FROM hemo_reacao a JOIN hemo_transfusao t ON t.id = a.idtransfusao JOIN hemo_requisicao r ON r.id = t.idrequisicao WHERE r" + dosBams + " ORDER BY a.ocorrida_em, a.id"));
        h.lista("SELECT t.*, r.bam, b.numero, b.produto, b.abo, b.rh FROM hemo_transfusao t JOIN hemo_requisicao r ON r.id = t.idrequisicao JOIN hemo_bolsa b ON b.id = t.idbolsa WHERE r" + dosBams)
                .forEach(t -> r.add(transfusao(t, reacoes.getOrDefault(t.get("id"), List.of()))));
        return r;
    }

    static Map<String, Object> requisicao(Map<String, Object> q) {
        return evento("HEMOTERAPIA", "Requisição de transfusão: " + nome(q.get("produto")), "requisicao-" + q.get("id"), q, q.get("solicitado_em"), q.get("solicitado_por"), nome(q.get("status")), p(
                "Quantidade", q.get("quantidade"), "Modalidade", nome(q.get("modalidade")), "Programada para", dh(q.get("data_programada")), "Indicação", q.get("indicacao"),
                "Exames", frase(med("hemoglobina ", q.get("hemoglobina"), " g/dL"), med("plaquetas ", q.get("plaquetas"), ""), med("RNI ", q.get("rni"), "")), "Peso", med("", q.get("peso"), " kg"),
                "Antecedentes", frase(sim(q.get("transfusao_previa")) ? "já transfundido" : null, sim(q.get("gestante")) ? "gestante" : null, med("reação anterior: ", q.get("reacao_previa"), "")),
                "Tipagem", frase(q.get("abo") == null ? null : texto(q.get("abo")) + texto(q.get("rh")), med("PAI ", nome(q.get("pai")), "")),
                "Tipagem feita por", assinado(q.get("tipagem_por"), q.get("tipagem_em")), "Motivo", q.get("motivo")));
    }

    static Map<String, Object> transfusao(Map<String, Object> t, List<Map<String, Object>> reacoes) {
        Object quando = t.get("inicio") != null ? t.get("inicio") : t.get("entregue_em") != null ? t.get("entregue_em") : t.get("reservada_em");
        return evento("HEMOTERAPIA", (t.get("inicio") == null ? "Bolsa reservada: " : "Transfusão: ") + nome(t.get("produto")) + (reacoes.isEmpty() ? "" : " (com reação)"), "transfusao-" + t.get("id"), t, quando,
                t.get("instalada_por") != null ? t.get("instalada_por") : t.get("reservada_por"), nome(t.get("status")), p(
                        "Bolsa", frase(texto(t.get("numero")), texto(t.get("abo")) + texto(t.get("rh"))), "Prova de compatibilidade", nome(t.get("compatibilidade")),
                        "Reservada por", assinado(t.get("reservada_por"), t.get("reservada_em")), "Entregue por", assinado(t.get("entregue_por"), t.get("entregue_em")), "Recebida por", t.get("recebida_por"),
                        "Instalada por", assinado(t.get("instalada_por"), t.get("inicio")), "Conferida por", t.get("conferida_por"),
                        "Sinais vitais", linhas(mapas(t.get("sinais")), s -> sinais(s, med("", s.get("temp"), " °C"), med("sat ", s.get("sat"), "%"))),
                        "Encerrada por", assinado(t.get("encerrada_por"), t.get("fim")), "Volume infundido", med("", t.get("volume_ml"), " mL"), "Justificativa", t.get("justificativa"),
                        "Reação transfusional", linhas(reacoes, a -> dh(a.get("ocorrida_em")) + " - " + frase(nome(a.get("tipo")), med("gravidade: ", nome(a.get("gravidade")), ""), med("sinais: ", a.get("sinais"), ""),
                                med("conduta: ", a.get("conduta"), ""), med("Notivisa ", a.get("notivisa"), ""), med("por ", a.get("registrado_por"), "")))));
    }

    // ===== Hemodialise =====
    private List<Map<String, Object>> hemodialise(String dosBams) {
        List<Map<String, Object>> r = new ArrayList<>();
        h.lista("SELECT d.* FROM dial_paciente d WHERE d" + dosBams).forEach(d -> r.add(programaDialise(d)));
        if (r.isEmpty()) return r;
        h.lista("SELECT s.*, d.bam FROM dial_sessao s JOIN dial_paciente d ON d.id = s.iddial WHERE d" + dosBams).forEach(s -> r.add(sessaoDialise(s)));
        return r;
    }

    /** Sorologias (HIV e hepatites) nao sao copiadas: o prontuario e impresso e entregue, e o sigilo delas e protegido pela Lei 14.289/2022. */
    static Map<String, Object> programaDialise(Map<String, Object> d) {
        return evento("HEMODIALISE", "Entrada na hemodiálise", "paciente-" + d.get("id"), d, d.get("criado_em"), d.get("criado_por"), sim(d.get("ativo")) ? "Em hemodiálise" : "Fora da hemodiálise", p(
                "Tipo", nome(d.get("tipo")), "Acesso vascular", frase(nome(d.get("acesso")), texto(d.get("acesso_local")), med("desde ", dh(d.get("acesso_data")), "")), "Peso seco", med("", d.get("peso_seco"), " kg"),
                "Turno", d.get("turno"), "Sorologias", "registradas na tela da Hemodiálise (dado sigiloso)", "Motivo da saída", d.get("motivo_saida")));
    }

    static Map<String, Object> sessaoDialise(Map<String, Object> s) {
        return evento("HEMODIALISE", "Sessão de hemodiálise", "sessao-" + s.get("id"), s, s.get("inicio"), s.get("iniciada_por"), nome(s.get("status")), p(
                "Prescrição", frase(med("", s.get("minutos_previstos"), " min previstos"), med("sangue ", s.get("qb"), " mL/min"), med("dialisato ", s.get("qd"), " mL/min"), med("UF ", s.get("uf_prescrita"), " mL"), med("heparina: ", s.get("heparina"), "")),
                "Máquina e dialisador", frase(med("máquina ", s.get("maquina"), ""), texto(s.get("dialisador")), med("uso nº ", s.get("uso_numero"), "")),
                "Antes", frase(med("peso ", s.get("peso_pre"), " kg"), pa(s.get("pas_pre"), s.get("pad_pre")), med("ureia ", s.get("ureia_pre"), "")),
                "Monitorização", linhas(mapas(s.get("monitor")), m -> sinais(m, med("UF ", m.get("uf"), " mL"), med("linha arterial ", m.get("pa_arterial"), ""), med("linha venosa ", m.get("pa_venosa"), ""), med("INTERCORRÊNCIA: ", m.get("intercorrencia"), ""))),
                "Depois", frase(med("peso ", s.get("peso_pos"), " kg"), pa(s.get("pas_pos"), s.get("pad_pos")), med("ureia ", s.get("ureia_pos"), "")),
                "Adequação", frase(med("Kt/V ", s.get("ktv"), ""), med("URR ", s.get("urr"), "%")), "Observação", s.get("observacao"), "Justificativa", s.get("justificativa"),
                "Encerrada por", assinado(s.get("encerrada_por"), s.get("fim"))));
    }

    // ===== Quimioterapia =====
    private List<Map<String, Object>> quimioterapia(String dosBams) {
        List<Map<String, Object>> r = new ArrayList<>();
        h.lista("SELECT pl.*, pr.nome AS protocolo, pr.ciclos, pr.intervalo_dias FROM onco_plano pl JOIN onco_protocolo pr ON pr.id = pl.idprotocolo WHERE pl" + dosBams).forEach(x -> r.add(planoQuimio(x)));
        if (r.isEmpty()) return r;
        String origem = " JOIN onco_plano pl ON pl.id = c.idplano ";
        var adm = por("idciclo", h.lista("SELECT a.* FROM onco_administracao a JOIN onco_ciclo c ON c.id = a.idciclo" + origem + "WHERE pl" + dosBams + " ORDER BY a.inicio, a.id"));
        h.lista("SELECT c.*, pl.bam, pr.nome AS protocolo FROM onco_ciclo c" + origem + "JOIN onco_protocolo pr ON pr.id = pl.idprotocolo WHERE pl" + dosBams)
                .forEach(c -> r.add(cicloQuimio(c, adm.getOrDefault(c.get("id"), List.of()))));
        return r;
    }

    static Map<String, Object> planoQuimio(Map<String, Object> x) {
        return evento("QUIMIOTERAPIA", "Plano de quimioterapia: " + texto(x.get("protocolo")), "plano-" + x.get("id"), x, x.get("criado_em"), x.get("criado_por"), nome(x.get("status")), p(
                "Protocolo", frase(texto(x.get("protocolo")), med("", x.get("ciclos"), " ciclo(s)"), med("a cada ", x.get("intervalo_dias"), " dia(s)")), "CID", x.get("cid"), "Estadiamento", x.get("estadiamento"),
                "Finalidade", nome(x.get("finalidade")), "ECOG", x.get("ecog"), "Alergias", x.get("alergias"), "APAC", x.get("apac"),
                "Termo de consentimento", sim(x.get("consentimento")) ? "Assinado" : "Não assinado", "Motivo", x.get("motivo")));
    }

    static Map<String, Object> cicloQuimio(Map<String, Object> c, List<Map<String, Object>> adm) {
        return evento("QUIMIOTERAPIA", "Quimioterapia: ciclo " + texto(c.get("numero")) + " de " + texto(c.get("protocolo")), "ciclo-" + c.get("id"), c, c.get("prescrito_em"), c.get("prescrito_por"), nome(c.get("status")), p(
                "Dia 1", dh(c.get("data_d1")), "Dados do cálculo", frase(med("peso ", c.get("peso"), " kg"), med("altura ", c.get("altura"), " cm"), med("superfície ", c.get("superficie"), " m²"), med("creatinina ", c.get("creatinina"), "")),
                "Exames", frase(med("neutrófilos ", c.get("neutrofilos"), ""), med("plaquetas ", c.get("plaquetas"), ""), med("hemoglobina ", c.get("hemoglobina"), " g/dL")),
                "Prescrição", linhas(mapas(c.get("itens")), i -> frase(texto(i.get("farmaco")) + med(" ", i.get("dose"), " mg"), texto(i.get("via")), texto(i.get("diluente")), med("em ", i.get("minutos"), " min"),
                        i.get("dias") instanceof List<?> d ? "dia(s) " + d.stream().map(String::valueOf).collect(Collectors.joining(", ")) : null)),
                "Validado pela farmácia", assinado(c.get("validado_por"), c.get("validado_em")), "Preparado por", assinado(c.get("preparado_por"), c.get("preparado_em")), "Conferido por", c.get("conferido_por"),
                "Administração", linhas(adm, a -> dh(a.get("inicio")) + " - " + frase(texto(a.get("farmaco")) + med(", dia ", a.get("dia"), ""), med("lote ", a.get("lote"), ""), med("acesso ", a.get("acesso"), ""), med("fim ", dh(a.get("fim")), ""),
                        "NENHUMA".equals(a.get("intercorrencia")) ? "sem intercorrência" : med("INTERCORRÊNCIA: ", nome(a.get("intercorrencia")), ""), med("conduta: ", a.get("conduta"), ""),
                        med("por ", a.get("administrado_por"), ""), med("conferido por ", a.get("conferido_por"), ""))),
                "Justificativa", c.get("justificativa"), "Motivo", c.get("motivo")));
    }

    // ===== Regulacao externa e coleta =====
    private List<Map<String, Object>> regulacao(String dosBams) {
        List<Map<String, Object>> l = h.lista("SELECT s.* FROM regx_solicitacao s WHERE s" + dosBams);
        if (l.isEmpty()) return l;
        var passos = por("idsolicitacao", h.lista("SELECT e.* FROM regx_evento e JOIN regx_solicitacao s ON s.id = e.idsolicitacao WHERE s" + dosBams + " ORDER BY e.em, e.id"));
        return l.stream().map(s -> solicitacao(s, passos.getOrDefault(s.get("id"), List.of()))).toList();
    }

    static Map<String, Object> solicitacao(Map<String, Object> s, List<Map<String, Object>> passos) {
        return evento("REGULACAO_EXTERNA", "Regulação externa: " + nome(s.get("tipo")), s.get("id"), s, s.get("criado_em"), s.get("criado_por"), nome(s.get("status")), p(
                "Pedido", s.get("procedimento"), "Sistema", frase(texto(s.get("sistema")), med("código ", s.get("codigo_externo"), "")), "CID", s.get("cid"), "SIGTAP", s.get("sigtap"),
                "Prioridade", nome(s.get("prioridade")), "Quadro clínico e justificativa", s.get("justificativa"), "Agendado para", frase(dh(s.get("agendado_para")), texto(s.get("local_execucao"))),
                "Andamento", linhas(passos, e -> dh(e.get("em")) + " - " + frase(nome(e.get("status")), texto(e.get("texto")), med("por ", e.get("por"), "")))));
    }

    private List<Map<String, Object>> coletas(String dosBams) {
        return h.lista("SELECT a.* FROM labi_amostra a WHERE a" + dosBams).stream().map(HospHistoricoService::coleta).toList();
    }

    static Map<String, Object> coleta(Map<String, Object> a) {
        return evento("COLETA_LAB", "Coleta de amostra: " + texto(a.get("material")), a.get("id"), a, a.get("coletado_em"), a.get("coletado_por"), a.get("recusada_motivo") == null ? "Coletada" : "Recusada", p(
                "Amostra", a.get("codigo"), "Material", a.get("material"), "Setor", a.get("setor"), "Médico solicitante", frase(texto(a.get("medico")), med("CRM ", a.get("crm"), "")), "Motivo da recusa", a.get("recusada_motivo")));
    }

    // ===== Montagem =====
    private static Map<String, Object> evento(String tipo, String titulo, Object id, Map<String, Object> linha, Object quando, Object profissional, String status, Map<String, Object> campos) {
        StringBuilder html = new StringBuilder();
        campos.forEach((rotulo, v) -> {
            String valor = numero(v);
            if (!valor.isBlank()) {
                html.append("<p><strong>").append(rotulo).append(":</strong>").append(valor.contains("\n") ? "<br>" : " ").append(escapar(valor.strip()).replace("\n", "<br>")).append("</p>");
            }
        });
        String q = texto(quando);
        return p("tipo", tipo, "titulo", titulo, "id", id, "bam", linha.get("bam"), "data", q.length() < 10 ? null : q.substring(0, 10), "hora", q.length() < 16 ? null : q.substring(11, 16),
                "profissional", profissional, "local", linha.get("unidade"), "conteudo", html.toString(), "status", status);
    }

    private static String escapar(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Uma linha por registro; a quebra inicial faz a lista comecar abaixo do rotulo. */
    private static String linhas(List<Map<String, Object>> l, java.util.function.Function<Map<String, Object>, String> f) {
        return l.isEmpty() ? null : "\n" + l.stream().map(f).collect(Collectors.joining("\n"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapas(Object v) {
        return v instanceof List<?> l ? l.stream().filter(Map.class::isInstance).map(x -> (Map<String, Object>) x).toList() : List.of();
    }

    private static String sinais(Map<String, Object> s, String... mais) {
        return dh(s.get("em")) + " - " + frase(pa(s.get("pas"), s.get("pad")), med("FC ", s.get("fc"), ""), frase(mais), med("por ", s.get("por"), ""));
    }

    private static String frase(String... partes) {
        return java.util.Arrays.stream(partes).filter(x -> x != null && !x.isBlank()).collect(Collectors.joining(" · "));
    }

    private static String numero(Object v) {
        return v instanceof Number ? texto(v).replace('.', ',') : texto(v);
    }

    /** Medida com rotulo e unidade; vazio quando nao foi informada. */
    private static String med(String antes, Object v, String depois) {
        String s = numero(v);
        return s.isBlank() ? "" : antes + s + depois;
    }

    private static String pa(Object pas, Object pad) {
        return pas == null && pad == null ? "" : "PA " + (pas == null ? "-" : pas) + "x" + (pad == null ? "-" : pad);
    }

    private static String cruzes(String rotulo, Object grau) {
        String g = texto(grau);
        return !g.matches("[0-4]") ? "" : rotulo + ("0".equals(g) ? "ausente" : "+".repeat(Integer.parseInt(g)));
    }

    private static String simNao(String rotulo, Object v) {
        return v == null ? "" : (sim(v) ? "com " : "sem ") + rotulo;
    }

    private static String assinado(Object quem, Object quando) {
        return quem == null ? null : frase(texto(quem), dh(quando));
    }

    static String nome(Object codigo) {
        String c = texto(codigo);
        if (c.isBlank()) return "";
        String conhecido = NOMES.get(c);
        String s = c.replace('_', ' ').toLowerCase();
        return conhecido != null ? conhecido : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** O banco devolve aaaa-MM-dd ou aaaa-MM-ddTHH:mm[:ss], ja em hora local: formata por texto, sem converter fuso. */
    static String dh(Object v) {
        String s = texto(v);
        if (s.length() < 10) return s;
        return s.substring(8, 10) + "/" + s.substring(5, 7) + "/" + s.substring(0, 4) + (s.length() >= 16 ? " " + s.substring(11, 16) : "");
    }
}
