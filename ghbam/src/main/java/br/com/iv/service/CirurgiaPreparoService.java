package br.com.iv.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.cme.CmePacote;
import br.com.iv.cme.CmeService;
import br.com.iv.entity.Bam;
import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaChecklist;
import br.com.iv.entity.CirurgiaContagem;
import br.com.iv.entity.CirurgiaDescricao;
import br.com.iv.entity.CirurgiaEquipe;
import br.com.iv.entity.CirurgiaOpme;
import br.com.iv.entity.CirurgiaPreparo;
import br.com.iv.entity.CirurgiaProcedimento;
import br.com.iv.entity.CirurgiaSrpa;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.entity.EvidenciaAssistencial;
import br.com.iv.entity.Pacientes;
import br.com.iv.entity.ProntuarioClinicoItem;
import br.com.iv.security.AuthenticatedUser;

/** Preparo pré-operatório, prontidão da cirurgia (o que falta e qual é o próximo passo) e material da CME. */
@ApplicationScoped
public class CirurgiaPreparoService {

    static final Map<String, String> ITENS = new LinkedHashMap<>();
    static {
        ITENS.put("CONSENT_CIRURGICO", "Consentimento cirúrgico assinado");
        ITENS.put("CONSENT_ANESTESICO", "Consentimento anestésico assinado");
        ITENS.put("AVALIACAO_PRE_ANESTESICA", "Avaliação pré-anestésica realizada");
        ITENS.put("EXAMES", "Exames e imagens conferidos");
        ITENS.put("DEMARCACAO", "Sítio cirúrgico demarcado");
        ITENS.put("PULSEIRA", "Pulseira de identificação conferida");
        ITENS.put("ADORNOS_PROTESES", "Adornos, próteses e esmalte retirados");
        ITENS.put("PREPARO_PELE", "Banho e preparo da pele");
        ITENS.put("ACESSO_VENOSO", "Acesso venoso pérvio");
        ITENS.put("MEDICACOES_USO", "Medicações em uso revisadas");
    }
    /** Exigidos antes da anestesia em cirurgia eletiva (Resolução CFM 2.174/2017, art. 1º). */
    static final List<String> OBRIGATORIOS = List.of("CONSENT_CIRURGICO", "CONSENT_ANESTESICO",
            "AVALIACAO_PRE_ANESTESICA");

    public record Item(String chave, String rotulo, String estado, String orientacao, String aba) {
    }

    @Inject
    ObjectMapper json;

    @Inject
    CirurgiaRastroService rastro;

    @Inject
    FluxoCirurgicoAssistencial fluxo;

    @Inject
    CmeService cmeService;

    @Inject
    LeitoReservaService reservas;

    CirurgiaAgendamento cirurgia(int id) {
        CirurgiaAgendamento c = CirurgiaAgendamento.findById((long) id);
        if (c == null) {
            throw new IllegalArgumentException("Cirurgia não encontrada.");
        }
        return c;
    }

    CirurgiaAgendamento cirurgiaAberta(int id) {
        CirurgiaAgendamento c = cirurgia(id);
        if (List.of("ENCERRADA", "CANCELADA", "SUSPENSA").contains(c.getStatus())) {
            throw new IllegalArgumentException("Cirurgia " + c.getStatus().toLowerCase(Locale.ROOT)
                    + " não aceita novos registros.");
        }
        return c;
    }

    /**
     * Liga a cirurgia ao atendimento (BAM) aberto do paciente nesta unidade. O agendamento eletivo nasce antes
     * da internação, por isso o vínculo é feito quando o paciente entra em sala. Sem ele não há balanço hídrico,
     * ficha anestésica completa nem histórico pelo atendimento.
     */
    void vincularAtendimento(CirurgiaAgendamento c, AuthenticatedUser user) {
        if (c.getIdbam() != null && c.getIdbam() > 0) {
            return;
        }
        Date limite = Date.from(LocalDateTime.now().minusDays(90).atZone(ZoneId.systemDefault()).toInstant());
        Bam bam = Bam.find("paciente.idpaciente = ?1 and upper(unidade) = ?2 and darAlta = false and data >= ?3 order by idbam desc",
                c.getIdpaciente(), String.valueOf(c.getUnidade()).toUpperCase(Locale.ROOT), limite).firstResult();
        if (bam != null) {
            c.setIdbam(bam.getIdbam());
            rastro.registrar(c, "ATENDIMENTO VINCULADO", "BAM " + bam.getIdbam(), null, user);
        }
    }

    public CirurgiaPreparo obter(int id) {
        return CirurgiaPreparo.find("idcirurgia", id).firstResult();
    }

    Map<String, Object> ler(String texto) {
        if (vazio(texto)) {
            return new LinkedHashMap<>();
        }
        try {
            return json.readValue(texto, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /** Itens marcados no preparo, com a palavra final dos documentos (termo e avaliação) quando eles existem. */
    private Map<String, Object> itensEfetivos(CirurgiaPreparo p, Map<String, String> documentos) {
        Map<String, Object> itens = p == null ? new LinkedHashMap<>() : ler(p.itensJson);
        documentos.forEach((chave, problema) -> {
            if (problema.isEmpty()) {
                itens.put(chave, true);
            } else {
                itens.remove(chave);
            }
        });
        return itens;
    }

    /** Recusa ou não liberação. Documento só iniciado não trava a urgência. */
    private static boolean veto(String problema) {
        return !problema.isEmpty() && !problema.startsWith("Avaliação iniciada");
    }

    static boolean atendido(Object valor) {
        return Boolean.TRUE.equals(valor) || "NA".equals(valor);
    }

    @Transactional
    public CirurgiaPreparo salvar(int id, Map<String, Object> corpo, AuthenticatedUser user) {
        CirurgiaAgendamento c = cirurgiaAberta(id);
        if (corpo == null) {
            throw new IllegalArgumentException("Informe o preparo.");
        }
        CirurgiaPreparo p = obter(id);
        if (p == null) {
            p = new CirurgiaPreparo();
            p.idcirurgia = id;
        }
        Map<String, Object> antes = retrato(p);
        if (corpo.get("itens") instanceof Map<?, ?> itens) {
            Map<String, Object> novos = new LinkedHashMap<>();
            for (String chave : ITENS.keySet()) {
                Object v = itens.get(chave);
                if (!atendido(v)) {
                    continue;
                }
                if ("NA".equals(v) && exigido(c, chave)) {
                    throw new IllegalArgumentException("\"" + ITENS.get(chave)
                            + "\" é obrigatório nesta cirurgia e não pode ser marcado como não se aplica.");
                }
                novos.put(chave, v);
            }
            try {
                p.itensJson = json.writeValueAsString(novos);
            } catch (Exception e) {
                throw new IllegalArgumentException("Itens do preparo inválidos.");
            }
        }
        LocalDateTime agora = LocalDateTime.now();
        if (corpo.containsKey("ultimoAlimentoEm")) {
            p.ultimoAlimentoEm = passado(corpo.get("ultimoAlimentoEm"), "Última refeição", agora);
        }
        if (corpo.containsKey("ultimoAlimentoTipo")) {
            p.ultimoAlimentoTipo = texto(corpo.get("ultimoAlimentoTipo"), 20);
        }
        if (corpo.containsKey("ultimoLiquidoEm")) {
            p.ultimoLiquidoEm = passado(corpo.get("ultimoLiquidoEm"), "Último líquido", agora);
        }
        if (corpo.containsKey("antibioticoIndicado")) {
            p.antibioticoIndicado = corpo.get("antibioticoIndicado") instanceof Boolean b ? b : null;
        }
        if (corpo.containsKey("antibioticoNome")) {
            p.antibioticoNome = texto(corpo.get("antibioticoNome"), 120);
        }
        if (corpo.containsKey("antibioticoEm")) {
            p.antibioticoEm = passado(corpo.get("antibioticoEm"), "Horário do antibiótico", agora);
        }
        if (p.antibioticoEm != null && vazio(p.antibioticoNome)) {
            throw new IllegalArgumentException("Informe qual antibiótico foi administrado.");
        }
        if (corpo.containsKey("leitoUti")) {
            p.leitoUti = texto(corpo.get("leitoUti"), 60);
        }
        if (corpo.containsKey("observacao")) {
            p.observacao = texto(corpo.get("observacao"), 2000);
        }
        p.atualizadoEm = agora;
        p.usuarioRegistro = user == null ? null : user.matricula();
        p.persist();
        String mudou = CirurgiaRegras.diferencas(antes, retrato(p));
        if (!mudou.isEmpty()) {
            rastro.registrar(c, "PREPARO PRÉ-OPERATÓRIO", mudou, null, user);
        }
        return p;
    }

    private Map<String, Object> retrato(CirurgiaPreparo p) {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> itens = ler(p.itensJson);
        ITENS.forEach((chave, rotulo) -> m.put(rotulo,
                "NA".equals(itens.get(chave)) ? "não se aplica" : Boolean.TRUE.equals(itens.get(chave)) ? "sim" : ""));
        m.put("última refeição", p.ultimoAlimentoEm);
        m.put("tipo da refeição", p.ultimoAlimentoTipo);
        m.put("último líquido claro", p.ultimoLiquidoEm);
        m.put("antibiótico indicado", p.antibioticoIndicado);
        m.put("antibiótico", p.antibioticoNome);
        m.put("antibiótico administrado em", p.antibioticoEm);
        m.put("leito de UTI", p.leitoUti);
        m.put("observação", p.observacao);
        return m;
    }

    static boolean anestesiaLocal(CirurgiaAgendamento c) {
        return c.getTipoAnestesia() != null && "LOCAL".equalsIgnoreCase(c.getTipoAnestesia().trim());
    }

    /** Na urgência a norma dispensa; na anestesia local do cirurgião não há ato anestésico a consentir. */
    static boolean exigido(CirurgiaAgendamento c, String chave) {
        return OBRIGATORIOS.contains(chave) && "ELETIVA".equals(c.getCarater())
                && (!anestesiaLocal(c) || "CONSENT_CIRURGICO".equals(chave));
    }

    /** O que falta para iniciar a anestesia ou a cirurgia. Só passa com justificativa. */
    List<String> pendenciasAnestesia(CirurgiaAgendamento c, LocalDateTime referencia) {
        List<String> faltas = new ArrayList<>();
        CirurgiaPreparo p = obter(c.getIdcirurgia());
        Map<String, String> documentos = CirurgiaAnestesiaService.situacaoDocumentos(c.getIdcirurgia());
        Map<String, Object> itens = itensEfetivos(p, documentos);
        for (String chave : OBRIGATORIOS) {
            String problema = documentos.getOrDefault(chave, "");
            // Recusa do paciente e veto do anestesista valem também na urgência.
            if (!atendido(itens.get(chave)) && (exigido(c, chave) || veto(problema))) {
                faltas.add(ITENS.get(chave).toLowerCase(Locale.ROOT) + ": "
                        + (problema.isEmpty() ? "sem registro" : problema.substring(0, problema.length() - 1).toLowerCase(Locale.ROOT)));
            }
        }
        if ("ELETIVA".equals(c.getCarater()) && !anestesiaLocal(c)) {
            String jejum = jejum(p, referencia);
            if (jejum == null) {
                faltas.add("jejum não informado");
            } else if (!jejum.isEmpty()) {
                faltas.add("jejum insuficiente (" + jejum + ")");
            }
        }
        return faltas;
    }

    private static String jejum(CirurgiaPreparo p, LocalDateTime referencia) {
        return p == null ? null
                : CirurgiaRegras.avaliarJejum(p.ultimoAlimentoEm, p.ultimoAlimentoTipo, p.ultimoLiquidoEm, referencia);
    }

    public Map<String, Object> prontidao(int id) {
        CirurgiaAgendamento c = cirurgia(id);
        CirurgiaPreparo p = obter(id);
        Map<String, String> documentos = CirurgiaAnestesiaService.situacaoDocumentos(id);
        Map<String, Object> itens = itensEfetivos(p, documentos);
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", id).firstResult();
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime referencia = t != null && t.getInicioAnestesia() != null ? t.getInicioAnestesia()
                : c.getDataPrevista().isAfter(agora) ? c.getDataPrevista() : agora;
        List<Item> r = new ArrayList<>();

        boolean confirmada = !List.of("AGENDADA", "SUSPENSA", "CANCELADA").contains(c.getStatus());
        r.add(new Item("CONFIRMACAO", "Cirurgia confirmada", confirmada ? "OK" : "PENDENTE",
                confirmada ? "" : "Confirme a cirurgia antes de chamar o paciente.", "RESUMO"));

        List<CirurgiaEquipe> equipe = CirurgiaEquipe.list("idcirurgia", id);
        boolean cirurgiao = equipe.stream().anyMatch(e -> "CIRURGIAO".equals(e.getFuncao()));
        boolean anestesista = anestesiaLocal(c) || equipe.stream().anyMatch(e -> "ANESTESISTA".equals(e.getFuncao()));
        r.add(new Item("EQUIPE", "Equipe definida", cirurgiao && anestesista ? "OK" : "PENDENTE",
                cirurgiao && anestesista ? "" : "Falta " + (cirurgiao ? "o anestesista" : "o cirurgião")
                        + ". Use Editar no mapa para completar a equipe.", "RESUMO"));

        String lado = lado(c);
        if (!lado.isEmpty()) {
            boolean ok = Boolean.TRUE.equals(itens.get("DEMARCACAO"));
            r.add(new Item("LATERALIDADE", "Lado demarcado (" + lado.toLowerCase(Locale.ROOT) + ")",
                    ok ? "OK" : "PENDENTE",
                    ok ? "" : "Demarque com o paciente acordado, antes de ir para a sala.", "PREPARO"));
        }

        List<String> alergias = alergias(c.getIdpaciente());
        String risco = p == null ? null : alergiaAoAntibiotico(alergias, p.antibioticoNome);
        r.add(new Item("ALERGIAS", "Alergias", risco != null || alergias.isEmpty() ? "ATENCAO" : "OK",
                risco != null ? risco
                        : alergias.isEmpty() ? "Nenhuma alergia registrada. Pergunte ao paciente e registre no prontuário."
                                : String.join(", ", alergias),
                "PREPARO"));

        for (String chave : OBRIGATORIOS) {
            boolean ok = atendido(itens.get(chave));
            boolean exigido = exigido(c, chave);
            String problema = documentos.getOrDefault(chave, "");
            r.add(new Item(chave, ITENS.get(chave), ok ? "OK" : exigido || !problema.isEmpty() ? "PENDENTE" : "NA",
                    ok ? "" : !problema.isEmpty() ? problema
                            : exigido ? "Preencha na aba Documentos." : "Dispensável neste caso. Registre se for possível.",
                    "DOCUMENTOS"));
        }

        if (!anestesiaLocal(c)) {
            String jejum = jejum(p, referencia);
            r.add(new Item("JEJUM", "Jejum", jejum == null ? "PENDENTE" : jejum.isEmpty() ? "OK" : "ATENCAO",
                    jejum == null ? "Informe a última refeição e o último líquido."
                            : jejum.isEmpty() ? "Cumprido para o horário." : jejum,
                    "PREPARO"));
        }

        r.add(antibiotico(p, t));

        Map<String, EvidenciaAssistencial> demandas = new LinkedHashMap<>();
        fluxo.listarDemandas(c).forEach(d -> demandas.putIfAbsent(d.modulo, d));
        boolean cme = concluida(demandas.get("CME"));
        r.add(new Item("CME", "Material esterilizado", cme ? "OK" : "PENDENTE",
                cme ? "" : "Leia a etiqueta das caixas e libere o material.", "MATERIAL"));
        if (c.isNecessitaHemocomponente()) {
            boolean ok = concluida(demandas.get("HEMOTERAPIA"));
            r.add(new Item("HEMOTERAPIA", "Reserva de sangue", ok ? "OK" : "PENDENTE",
                    ok ? "" : "Aguardando a liberação da agência transfusional.", "PREPARO"));
        }
        String reservaNir = null;
        if (c.isNecessitaUti()) {
            reservaNir = reservaDoNir(c);
            boolean informado = p != null && !vazio(p.leitoUti);
            boolean ok = informado || reservaNir != null;
            r.add(new Item("UTI", "Leito de UTI", ok ? "OK" : "PENDENTE",
                    ok ? (reservaNir != null ? "Reservado pelo NIR: " + reservaNir : p.leitoUti)
                            : "Reserve com o NIR e informe o leito na aba Preparo.",
                    "PREPARO"));
        }
        long opme = CirurgiaOpme.count("idcirurgia", id);
        if (opme > 0) {
            long semLote = CirurgiaOpme.count("idcirurgia = ?1 and utilizado = true and (lote is null or lote = '')", id);
            r.add(new Item("OPME", "OPME (" + opme + ")", semLote == 0 ? "OK" : "PENDENTE",
                    semLote == 0 ? "" : "Há implante usado sem lote informado.", "MATERIAL"));
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("itens", r);
        m.put("pendentes", r.stream().filter(i -> "PENDENTE".equals(i.estado())).count());
        m.put("alergias", alergias);
        m.put("reservaNir", reservaNir);
        m.put("semVagaUti", c.isNecessitaUti() && reservaNir == null ? reservas.semVagaUti(c.getIdcirurgia()) : null);
        m.put("proximoPasso", proximoPasso(c, t, r));
        return m;
    }

    /** Leito reservado pelo NIR para o BAM da cirurgia e ainda dentro da validade. */
    private String reservaDoNir(CirurgiaAgendamento c) {
        if (c.getIdbam() == null || c.getIdbam() <= 0) {
            return null;
        }
        return reservas.listarAtivas(c.getUnidade()).stream()
                .filter(r -> c.getIdbam().equals(r.get("bam")) && LeitoReservaService.setorDeUti((String) r.get("setor")))
                .map(r -> r.get("leito") + " - " + r.get("setor"))
                .findFirst()
                .orElse(null);
    }

    private String lado(CirurgiaAgendamento c) {
        List<String> lados = List.of("DIREITA", "ESQUERDA", "BILATERAL", "DIREITO", "ESQUERDO");
        String geral = c.getLateralidade() == null ? "" : c.getLateralidade().trim().toUpperCase(Locale.ROOT);
        if (lados.contains(geral)) {
            return geral;
        }
        List<CirurgiaProcedimento> procedimentos = CirurgiaProcedimento.list("idcirurgia", c.getIdcirurgia());
        return procedimentos.stream().map(CirurgiaProcedimento::getLateralidade)
                .map(l -> l == null ? "" : l.trim().toUpperCase(Locale.ROOT)).filter(lados::contains).findFirst().orElse("");
    }

    private Item antibiotico(CirurgiaPreparo p, CirurgiaTempo t) {
        String rotulo = "Antibiótico profilático";
        if (p == null || p.antibioticoIndicado == null) {
            return new Item("ANTIBIOTICO", rotulo, "PENDENTE", "Informe se há indicação.", "PREPARO");
        }
        if (!p.antibioticoIndicado) {
            return new Item("ANTIBIOTICO", rotulo, "NA", "Sem indicação.", "PREPARO");
        }
        int janela = CirurgiaRegras.janelaAntibiotico(p.antibioticoNome);
        if (p.antibioticoEm == null) {
            // Dose é dada na sala: antes disso é lembrete, não pendência que trave a chamada do paciente.
            return new Item("ANTIBIOTICO", rotulo, "ATENCAO",
                    "Administrar até " + janela + " minutos antes da incisão.", "PREPARO");
        }
        LocalDateTime incisao = t == null || t.getInicioCirurgia() == null ? LocalDateTime.now() : t.getInicioCirurgia();
        if (CirurgiaRegras.antibioticoNoTempo(p.antibioticoNome, p.antibioticoEm, incisao)) {
            return new Item("ANTIBIOTICO", rotulo, "OK",
                    p.antibioticoNome + ", " + CirurgiaRegras.hora(p.antibioticoEm), "PREPARO");
        }
        return new Item("ANTIBIOTICO", rotulo, "ATENCAO", "Dose fora da janela de " + janela
                + " minutos antes da incisão. Avalie nova dose com o anestesista.", "PREPARO");
    }

    private Map<String, Object> proximoPasso(CirurgiaAgendamento c, CirurgiaTempo t, List<Item> itens) {
        String status = c.getStatus();
        int id = c.getIdcirurgia();
        boolean local = anestesiaLocal(c);
        if ("SUSPENSA".equals(status) || "CANCELADA".equals(status)) {
            return passo("Cirurgia " + status.toLowerCase(Locale.ROOT) + ".", "RESUMO", null);
        }
        if ("AGENDADA".equals(status)) {
            return passo("Confirmar a cirurgia.", "RESUMO", "CONFIRMAR");
        }
        if (t == null || t.getEntradaSala() == null) {
            Item falta = itens.stream().filter(i -> "PENDENTE".equals(i.estado())).findFirst().orElse(null);
            return falta != null ? passo("Resolver: " + falta.rotulo() + ".", falta.aba(), null)
                    : passo("Tudo pronto. Registrar a entrada em sala.", "TEMPOS", "ENTRADA_SALA");
        }
        if (t.getInicioCirurgia() == null) {
            if (!conforme(id, "SIGN_IN")) {
                return passo("Fazer o checklist antes da anestesia (Sign In).", "CHECKLIST", null);
            }
            if (!local && t.getInicioAnestesia() == null) {
                return passo("Registrar o início da anestesia.", "TEMPOS", "INICIO_ANESTESIA");
            }
            if (!conforme(id, "TIME_OUT")) {
                return passo("Fazer a pausa cirúrgica (Time Out) com toda a equipe.", "CHECKLIST", null);
            }
            return passo("Registrar a incisão.", "TEMPOS", "INICIO_CIRURGIA");
        }
        if (t.getFimCirurgia() == null) {
            return passo("Cirurgia em andamento. Registrar o fim ao terminar.", "TEMPOS", "FIM_CIRURGIA");
        }
        if (t.getSaidaSala() == null) {
            if (!CirurgiaRegras.pendenciasContagem(contagens(id)).isEmpty()) {
                return passo("Conferir a contagem final de compressas e instrumentais.", "CONTAGEM", null);
            }
            if (!conforme(id, "SIGN_OUT")) {
                return passo("Fazer o checklist antes da saída (Sign Out).", "CHECKLIST", null);
            }
            if (t.getInicioAnestesia() != null && t.getFimAnestesia() == null) {
                return passo("Registrar o fim da anestesia.", "TEMPOS", "FIM_ANESTESIA");
            }
            return passo("Registrar a saída de sala.", "TEMPOS", "SAIDA_SALA");
        }
        CirurgiaSrpa srpa = CirurgiaSrpa.find("idcirurgia", id).firstResult();
        if (srpa == null && !local && !"ENCERRADA".equals(status)) {
            return passo("Receber o paciente na recuperação anestésica.", "SRPA", null);
        }
        if (srpa != null && srpa.saidaEm == null) {
            return passo("Paciente em recuperação. Avaliar e dar alta quando atingir os critérios.", "SRPA", null);
        }
        CirurgiaDescricao d = CirurgiaDescricao.find("idcirurgia", id).firstResult();
        if (d == null || !d.isAssinado()) {
            return passo("Assinar a descrição cirúrgica.", "DOCUMENTACAO", null);
        }
        if (!"ENCERRADA".equals(status)) {
            return passo("Encerrar a cirurgia.", "ENCERRAMENTO", null);
        }
        if (t.getFimLimpeza() == null) {
            return passo("Registrar a limpeza da sala.", "TEMPOS",
                    t.getInicioLimpeza() == null ? "INICIO_LIMPEZA" : "FIM_LIMPEZA");
        }
        return passo("Cirurgia concluída.", "RESUMO", null);
    }

    static List<CirurgiaContagem> contagens(int id) {
        return CirurgiaContagem.list("idcirurgia = ?1 order by idcontagem", id);
    }

    private static boolean conforme(int id, String momento) {
        return CirurgiaChecklist.count("idcirurgia = ?1 and momento = ?2 and conforme = true", id, momento) > 0;
    }

    private static Map<String, Object> passo(String texto, String aba, String acao) {
        return CirurgiaRegras.campos("texto", texto, "aba", aba, "acao", acao);
    }

    private static boolean concluida(EvidenciaAssistencial e) {
        return e != null && "CONCLUIDO".equals(e.status);
    }

    public List<String> alergias(int idpaciente) {
        List<ProntuarioClinicoItem> itens = ProntuarioClinicoItem
                .list("idpaciente = ?1 and tipo = 'ALERGIA' and status = 'ATIVO'", idpaciente);
        return itens.stream().map(ProntuarioClinicoItem::getTitulo).filter(a -> !vazio(a)).distinct().toList();
    }

    /** Alerta por nome e por família dos betalactâmicos. Não substitui a avaliação do médico. */
    static String alergiaAoAntibiotico(List<String> alergias, String antibiotico) {
        if (vazio(antibiotico)) {
            return null;
        }
        String ab = antibiotico.toLowerCase(Locale.ROOT);
        boolean betalactamico = ab.contains("cef") || ab.contains("cilina") || ab.contains("penem");
        for (String a : alergias) {
            String al = a.toLowerCase(Locale.ROOT);
            boolean mesma = Arrays.stream(al.split("[^\\p{L}]+")).anyMatch(p -> p.length() >= 6 && ab.contains(p));
            boolean familia = betalactamico && (al.contains("cilina") || al.contains("cef") || al.contains("betalact"));
            if (mesma || familia) {
                return "Alergia a " + a + " e antibiótico " + antibiotico
                        + ": confirme com o médico antes de administrar.";
            }
        }
        return null;
    }

    public List<CmePacote> pacotesCme(CirurgiaAgendamento c) {
        return CmePacote.list("referenciaUso = ?1 and idpaciente = ?2", c.getNumero(), c.getIdpaciente());
    }

    @Transactional
    public CmePacote usarPacote(int id, String codigo, AuthenticatedUser user) {
        CirurgiaAgendamento c = cirurgiaAberta(id);
        Pacientes paciente = Pacientes.findById(c.getIdpaciente());
        Map<String, Object> dados = CirurgiaRegras.campos("idpaciente", c.getIdpaciente(),
                "nomepaciente", c.getNomepaciente(), "prontuario", paciente == null ? "" : paciente.getProntuario(),
                "referencia", c.getNumero());
        CmePacote pacote;
        try {
            pacote = cmeService.utilizar(String.valueOf(c.getUnidade()).toUpperCase(Locale.ROOT),
                    codigo.trim().toUpperCase(Locale.ROOT), dados, user == null ? null : user.matricula());
        } catch (IllegalStateException | NotFoundException e) {
            throw new IllegalArgumentException(
                    e instanceof NotFoundException ? "Pacote " + codigo + " não encontrado nesta unidade." : e.getMessage());
        }
        rastro.registrar(c, "MATERIAL DA CME USADO", "pacote " + pacote.codigo + " - " + pacote.descricao
                + ", validade " + pacote.validade, null, user);
        return pacote;
    }

    /** Conferência do material pela equipe da sala. Sem etiqueta lida, só com justificativa. */
    @Transactional
    public Map<String, Object> liberarCme(int id, String justificativa, AuthenticatedUser user) {
        CirurgiaAgendamento c = cirurgiaAberta(id);
        int pacotes = pacotesCme(c).size();
        if (pacotes == 0 && vazio(justificativa)) {
            throw new PendenciaJustificavelException("Nenhuma etiqueta da CME foi lida para esta cirurgia.");
        }
        fluxo.concluirDemanda(c, "CME", pacotes + " pacote(s) conferido(s) na sala", user);
        rastro.registrar(c, "MATERIAL DA CME LIBERADO", pacotes + " pacote(s) rastreado(s)", justificativa, user);
        return prontidao(id);
    }

    @Transactional
    public void registrarImpressao(int id, String documento, AuthenticatedUser user) {
        rastro.registrar(cirurgia(id), "DOCUMENTO IMPRESSO", texto(documento, 120), null, user);
    }

    static LocalDateTime passado(Object valor, String rotulo, LocalDateTime agora) {
        LocalDateTime d = dataHora(valor);
        if (d != null && d.isAfter(agora.plusMinutes(1))) {
            throw new IllegalArgumentException(rotulo + ": o horário não pode estar no futuro.");
        }
        return d;
    }

    static LocalDateTime dataHora(Object valor) {
        String v = valor == null ? "" : String.valueOf(valor).trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(v.length() > 19 ? v.substring(0, 19) : v);
        } catch (Exception e) {
            throw new IllegalArgumentException("Data inválida: " + v);
        }
    }

    static String texto(Object valor, int limite) {
        String v = valor == null ? "" : String.valueOf(valor).trim();
        return v.length() <= limite ? v : v.substring(0, limite);
    }

    static boolean vazio(String v) {
        return v == null || v.isBlank();
    }
}
