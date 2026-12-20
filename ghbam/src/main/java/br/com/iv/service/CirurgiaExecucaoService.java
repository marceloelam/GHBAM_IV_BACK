package br.com.iv.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaChecklist;
import br.com.iv.entity.CirurgiaContagem;
import br.com.iv.entity.CirurgiaDescricao;
import br.com.iv.entity.CirurgiaEquipe;
import br.com.iv.entity.CirurgiaListaEspera;
import br.com.iv.entity.CirurgiaOpme;
import br.com.iv.entity.CirurgiaProcedimento;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.enums.CirurgiaStatus;
import br.com.iv.enums.MomentoChecklistCirurgico;
import br.com.iv.repository.CirurgiaAgendamentoRepository;
import br.com.iv.security.AuthenticatedUser;

@ApplicationScoped
public class CirurgiaExecucaoService {

    @Inject
    CirurgiaAgendamentoRepository agendamentoRepository;

    @Inject
    CirurgiaFaturamentoService cirurgiaFaturamentoService;

    @Inject
    CirurgiaRastroService rastro;

    @Inject
    CirurgiaPreparoService preparoService;

    @Inject
    FluxoCirurgicoAssistencial fluxoCirurgicoAssistencial;

    private String texto(String valor) {
        return valor == null ? "" : valor.trim();
    }

    private CirurgiaAgendamento buscar(int idcirurgia) {
        CirurgiaAgendamento c = agendamentoRepository.findById((long) idcirurgia);
        if (c == null) {
            throw new IllegalArgumentException("Cirurgia não encontrada.");
        }
        return c;
    }

    private CirurgiaTempo tempos(int idcirurgia) {
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", idcirurgia).firstResult();
        if (t == null) {
            t = new CirurgiaTempo();
            t.setIdcirurgia(idcirurgia);
            t.persist();
        }
        return t;
    }

    private boolean checklistConforme(int idcirurgia, MomentoChecklistCirurgico momento) {
        CirurgiaChecklist ck = CirurgiaChecklist
                .find("idcirurgia = ?1 and momento = ?2", idcirurgia, momento.name()).firstResult();
        return ck != null && ck.isConforme();
    }

    /** Encerrada é documento fechado; suspensa e cancelada não têm ato para registrar. */
    private CirurgiaAgendamento buscarAberta(int idcirurgia) {
        CirurgiaAgendamento c = buscar(idcirurgia);
        if (List.of("ENCERRADA", "SUSPENSA", "CANCELADA").contains(texto(c.getStatus()))) {
            throw new IllegalArgumentException("Cirurgia " + texto(c.getStatus()).toLowerCase(Locale.ROOT) + " não aceita alteração.");
        }
        return c;
    }

    /** Itens de cada momento do checklist e os que nunca admitem "não se aplica" (trecho do texto do item). */
    private static final Map<MomentoChecklistCirurgico, Integer> ITENS_CHECKLIST = Map.of(
            MomentoChecklistCirurgico.SIGN_IN, 7, MomentoChecklistCirurgico.TIME_OUT, 7, MomentoChecklistCirurgico.SIGN_OUT, 5);
    private static final List<String> SEM_NAO_SE_APLICA = List.of("confirmou identidade", "confirmacao verbal de paciente",
            "contagem de instrumentais", "alergia conhecida", "nome do procedimento realizado");

    /** O servidor confere as respostas: "conforme" enviado pela tela não basta para liberar a etapa. */
    static boolean checklistCompleto(MomentoChecklistCirurgico momento, Map<String, Object> respostas) {
        int atendidos = 0;
        for (Map.Entry<String, Object> r : respostas.entrySet()) {
            if (!CirurgiaPreparoService.atendido(r.getValue())) {
                continue;
            }
            String item = r.getKey().toLowerCase(Locale.ROOT);
            if ("NA".equals(r.getValue()) && SEM_NAO_SE_APLICA.stream().anyMatch(item::contains)) {
                throw new IllegalArgumentException("\"" + r.getKey() + "\" não admite \"não se aplica\".");
            }
            atendidos++;
        }
        return atendidos >= ITENS_CHECKLIST.get(momento);
    }

    @Transactional
    public CirurgiaChecklist salvarChecklist(int idcirurgia, String momento, String respostasJson, boolean conforme,
            String pendencias, AuthenticatedUser user) {
        CirurgiaAgendamento c = buscarAberta(idcirurgia);
        MomentoChecklistCirurgico m;
        try {
            m = MomentoChecklistCirurgico.valueOf(texto(momento).toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            throw new IllegalArgumentException("Momento do checklist inválido. Use SIGN_IN, TIME_OUT ou SIGN_OUT.");
        }
        if (m == MomentoChecklistCirurgico.TIME_OUT && !checklistConforme(idcirurgia, MomentoChecklistCirurgico.SIGN_IN)) {
            throw new IllegalArgumentException("Registre o Sign In conforme antes do Time Out.");
        }
        if (m == MomentoChecklistCirurgico.SIGN_OUT && !checklistConforme(idcirurgia, MomentoChecklistCirurgico.TIME_OUT)) {
            throw new IllegalArgumentException("Registre o Time Out conforme antes do Sign Out.");
        }
        Map<String, Object> respostas = preparoService.ler(respostasJson);
        boolean completo = checklistCompleto(m, respostas);
        if (conforme && !completo) {
            throw new IllegalArgumentException("Responda todos os itens antes de concluir o checklist.");
        }
        CirurgiaChecklist ck = CirurgiaChecklist
                .find("idcirurgia = ?1 and momento = ?2", idcirurgia, m.name()).firstResult();
        if (ck == null) {
            ck = new CirurgiaChecklist();
            ck.setIdcirurgia(idcirurgia);
            ck.setMomento(m.name());
        }
        Map<String, Object> anteriores = preparoService.ler(ck.getRespostasJson());
        ck.setRespostasJson(respostasJson);
        ck.setConforme(conforme);
        ck.setPendencias(texto(pendencias));
        ck.setResponsavel(user == null ? null : user.nome());
        ck.setUsuarioRegistro(user == null ? null : user.matricula());
        ck.setRegistradoEm(LocalDateTime.now());
        ck.persist();
        String mudou = CirurgiaRegras.diferencas(anteriores, respostas);
        rastro.registrar(c, "CHECKLIST " + m.name().replace('_', ' ') + (conforme ? " CONCLUÍDO" : " PARCIAL"),
                mudou + (texto(pendencias).isEmpty() ? "" : "; pendências: " + texto(pendencias)), null, user);
        return ck;
    }

    private static Map<String, LocalDateTime> marcos(CirurgiaTempo t) {
        Map<String, LocalDateTime> m = new LinkedHashMap<>();
        m.put("ENTRADA_SALA", t.getEntradaSala());
        m.put("INICIO_ANESTESIA", t.getInicioAnestesia());
        m.put("INICIO_CIRURGIA", t.getInicioCirurgia());
        m.put("FIM_CIRURGIA", t.getFimCirurgia());
        m.put("FIM_ANESTESIA", t.getFimAnestesia());
        m.put("SAIDA_SALA", t.getSaidaSala());
        m.put("INICIO_LIMPEZA", t.getInicioLimpeza());
        m.put("FIM_LIMPEZA", t.getFimLimpeza());
        return m;
    }

    private static void gravarMarco(CirurgiaTempo t, String marco, LocalDateTime h) {
        switch (marco) {
            case "ENTRADA_SALA" -> t.setEntradaSala(h);
            case "INICIO_ANESTESIA" -> t.setInicioAnestesia(h);
            case "INICIO_CIRURGIA" -> t.setInicioCirurgia(h);
            case "FIM_CIRURGIA" -> t.setFimCirurgia(h);
            case "FIM_ANESTESIA" -> t.setFimAnestesia(h);
            case "SAIDA_SALA" -> t.setSaidaSala(h);
            case "INICIO_LIMPEZA" -> t.setInicioLimpeza(h);
            case "FIM_LIMPEZA" -> t.setFimLimpeza(h);
            default -> throw new IllegalArgumentException("Marco de tempo inválido: " + marco);
        }
    }

    private static void exigir(LocalDateTime anterior, String mensagem) {
        if (anterior == null) {
            throw new IllegalArgumentException(mensagem);
        }
    }

    /**
     * Regras de passagem de cada marco. Lança quando não há exceção possível e devolve o que só passa com
     * justificativa escrita, para a emergência nunca ficar travada no sistema.
     */
    private List<String> exigencias(CirurgiaAgendamento c, CirurgiaTempo t, String marco, LocalDateTime horario) {
        int id = c.getIdcirurgia();
        boolean emergencia = "EMERGENCIA".equals(c.getCarater());
        List<String> justificar = new ArrayList<>();
        switch (marco) {
            case "ENTRADA_SALA" -> {
                if (CirurgiaStatus.AGENDADA.name().equals(c.getStatus())) {
                    if (!emergencia) {
                        throw new IllegalArgumentException("Confirme a cirurgia antes de registrar a entrada em sala.");
                    }
                    justificar.add("a cirurgia ainda não foi confirmada");
                }
            }
            case "INICIO_ANESTESIA" -> {
                exigir(t.getEntradaSala(), "Registre a entrada em sala antes do início da anestesia.");
                exigirChecklist(id, MomentoChecklistCirurgico.SIGN_IN, "o checklist antes da anestesia (Sign In)", emergencia, justificar);
                justificar.addAll(preparoService.pendenciasAnestesia(c, horario));
                justificar.addAll(anestesiasSimultaneas(c));
            }
            case "INICIO_CIRURGIA" -> {
                exigir(t.getEntradaSala(), "Registre a entrada em sala antes do início da cirurgia.");
                exigirChecklist(id, MomentoChecklistCirurgico.TIME_OUT, "a pausa cirúrgica (Time Out)", emergencia, justificar);
                if (t.getInicioAnestesia() == null) {
                    justificar.addAll(preparoService.pendenciasAnestesia(c, horario));
                    if (!CirurgiaPreparoService.anestesiaLocal(c)) {
                        justificar.add("o início da anestesia não foi registrado");
                    }
                }
                String liberacoes = fluxoCirurgicoAssistencial.liberacoesPendentes(c);
                if (!liberacoes.isEmpty()) {
                    if (!emergencia) {
                        throw new IllegalArgumentException("A cirurgia não pode iniciar sem liberação de " + liberacoes + ".");
                    }
                    justificar.add("sem liberação de " + liberacoes);
                }
            }
            case "FIM_CIRURGIA" -> exigir(t.getInicioCirurgia(), "Registre o início da cirurgia antes do fim.");
            case "FIM_ANESTESIA" -> exigir(t.getInicioAnestesia(), "Registre o início da anestesia antes do fim.");
            case "SAIDA_SALA" -> {
                exigir(t.getFimCirurgia(), "Registre o fim da cirurgia antes da saída de sala.");
                if (!checklistConforme(id, MomentoChecklistCirurgico.SIGN_OUT)) {
                    justificar.add("o checklist antes da saída (Sign Out) não foi concluído");
                }
                justificar.addAll(CirurgiaRegras.pendenciasContagem(CirurgiaPreparoService.contagens(id)).stream()
                        .map(p -> p.replaceAll("\\.$", "").toLowerCase(Locale.ROOT)).toList());
            }
            case "INICIO_LIMPEZA" -> exigir(t.getSaidaSala(), "Registre a saída de sala antes da limpeza.");
            case "FIM_LIMPEZA" -> exigir(t.getInicioLimpeza(), "Registre o início da limpeza antes do fim.");
            default -> throw new IllegalArgumentException("Marco de tempo inválido: " + marco);
        }
        return justificar;
    }

    private void exigirChecklist(int id, MomentoChecklistCirurgico momento, String nome, boolean emergencia, List<String> justificar) {
        if (checklistConforme(id, momento)) {
            return;
        }
        if (!emergencia) {
            throw new IllegalArgumentException("Conclua " + nome + " antes de continuar.");
        }
        justificar.add("falta concluir " + nome);
    }

    /** Resolução CFM 2.174/2017, art. 1º, IV: o anestesista não conduz duas anestesias ao mesmo tempo. */
    private List<String> anestesiasSimultaneas(CirurgiaAgendamento c) {
        List<String> r = new ArrayList<>();
        List<CirurgiaEquipe> equipe = CirurgiaEquipe.list("idcirurgia = ?1 and funcao = 'ANESTESISTA'", c.getIdcirurgia());
        for (CirurgiaEquipe e : equipe) {
            if (texto(e.getMatricula()).isEmpty()) {
                continue;
            }
            List<CirurgiaEquipe> outras = CirurgiaEquipe.list(
                    "matricula = ?1 and funcao = 'ANESTESISTA' and idcirurgia <> ?2 and idcirurgia in "
                            + "(select t.idcirurgia from CirurgiaTempo t where t.inicioAnestesia is not null and t.fimAnestesia is null "
                            + "and t.saidaSala is null and t.inicioAnestesia > ?3)",
                    e.getMatricula(), c.getIdcirurgia(), LocalDateTime.now().minusHours(12));
            for (CirurgiaEquipe o : outras) {
                CirurgiaAgendamento outra = agendamentoRepository.findById((long) o.getIdcirurgia());
                if (outra != null && List.of("PACIENTE_EM_SALA", "EM_ANDAMENTO").contains(outra.getStatus())) {
                    r.add(texto(e.getNome()) + " está com anestesia aberta na cirurgia " + outra.getNumero());
                }
            }
        }
        return r;
    }

    /**
     * Registra ou corrige um marco de tempo.
     *
     * Sem horário vale o momento do clique. Marco já registrado só muda com horário e justificativa, e a
     * trilha guarda o valor anterior: horário de ato anestésico e cirúrgico é dado de prontuário.
     */
    @Transactional
    public CirurgiaTempo registrarMarco(int idcirurgia, String marco, String horarioInformado, String justificativa,
            AuthenticatedUser user) {
        String chave = texto(marco).toUpperCase(Locale.ROOT);
        CirurgiaAgendamento c = buscar(idcirurgia);
        boolean limpeza = chave.endsWith("_LIMPEZA");
        if (!(limpeza && CirurgiaStatus.ENCERRADA.name().equals(c.getStatus()))) {
            buscarAberta(idcirurgia);
        }
        CirurgiaTempo t = tempos(idcirurgia);
        Map<String, LocalDateTime> marcos = marcos(t);
        if (!marcos.containsKey(chave)) {
            throw new IllegalArgumentException("Marco de tempo inválido: " + marco);
        }
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime anterior = marcos.get(chave);
        LocalDateTime informado = CirurgiaPreparoService.dataHora(horarioInformado);
        String motivo = texto(justificativa);
        if (anterior != null && (informado == null || motivo.isEmpty())) {
            throw new IllegalArgumentException("Este horário já foi registrado (" + CirurgiaRegras.hora(anterior)
                    + "). Para corrigir, informe o novo horário e o motivo.");
        }
        LocalDateTime horario = informado == null ? agora : informado;
        // Horário digitado só tem minutos: compara os marcos no mesmo grão para não recusar o próprio minuto.
        Map<String, LocalDateTime> comparar = new LinkedHashMap<>();
        marcos.forEach((k, v) -> comparar.put(k, v == null || informado == null ? v : v.withSecond(0).withNano(0)));
        comparar.put(chave, null);
        String erro = CirurgiaRegras.erroCronologia(comparar, chave, horario, agora);
        if (erro != null) {
            throw new IllegalArgumentException(erro);
        }
        List<String> pendencias = anterior == null ? exigencias(c, t, chave, horario) : List.of();
        if (!pendencias.isEmpty() && motivo.isEmpty()) {
            throw new PendenciaJustificavelException("Antes de registrar " + CirurgiaRegras.rotuloMarco(chave) + ": "
                    + String.join("; ", pendencias) + ".");
        }
        gravarMarco(t, chave, horario);
        if (anterior == null) {
            preparoService.vincularAtendimento(c, user);
            if ("ENTRADA_SALA".equals(chave)) {
                c.setStatus(CirurgiaStatus.PACIENTE_EM_SALA.name());
            } else if ("INICIO_CIRURGIA".equals(chave)) {
                c.setStatus(CirurgiaStatus.EM_ANDAMENTO.name());
            }
        }
        t.setAtualizadoEm(agora);
        t.setUsuarioRegistro(user == null ? null : user.matricula());
        c.setAtualizadoEm(agora);
        String detalhe = anterior == null
                ? CirurgiaRegras.hora(horario) + (informado == null ? "" : " (horário informado)")
                : CirurgiaRegras.hora(anterior) + " -> " + CirurgiaRegras.hora(horario);
        rastro.registrar(c, (anterior == null ? "TEMPO: " : "TEMPO CORRIGIDO: ") + CirurgiaRegras.rotuloMarco(chave).toUpperCase(Locale.ROOT),
                detalhe + (pendencias.isEmpty() ? "" : "; seguiu com pendências: " + String.join("; ", pendencias)),
                motivo, user);
        return t;
    }

    @Transactional
    public CirurgiaContagem registrarContagem(int idcirurgia, CirurgiaContagem dados, AuthenticatedUser user) {
        CirurgiaAgendamento cirurgia = buscarAberta(idcirurgia);
        if (dados == null || texto(dados.getTipo()).isBlank() || texto(dados.getMomento()).isBlank()) {
            throw new IllegalArgumentException("Tipo e momento da contagem são obrigatórios.");
        }
        CirurgiaContagem c = new CirurgiaContagem();
        c.setIdcirurgia(idcirurgia);
        c.setTipo(texto(dados.getTipo()).toUpperCase());
        c.setMomento(texto(dados.getMomento()).toUpperCase());
        c.setQuantidade(Math.max(dados.getQuantidade(), 0));
        c.setConferente(texto(dados.getConferente()).isBlank() && user != null ? user.nome() : texto(dados.getConferente()));
        c.setSegundoConferente(texto(dados.getSegundoConferente()));
        c.setDivergencia(texto(dados.getDivergencia()));
        c.setConforme(dados.isConforme());
        if (!c.isConforme() && c.getDivergencia().isBlank()) {
            throw new IllegalArgumentException("Descreva a divergência quando a contagem não estiver conforme.");
        }
        if (c.isConforme() && "FINAL".equals(c.getMomento())) {
            int inicial = CirurgiaPreparoService.contagens(idcirurgia).stream()
                    .filter(x -> "INICIAL".equals(x.getMomento()) && c.getTipo().equals(x.getTipo()))
                    .reduce((x, y) -> y).map(CirurgiaContagem::getQuantidade).orElse(0);
            if (c.getQuantidade() < inicial) {
                throw new IllegalArgumentException("Faltam " + (inicial - c.getQuantidade()) + " de " + c.getTipo().toLowerCase(Locale.ROOT)
                        + ": a contagem inicial foi " + inicial + ". Reconte ou registre a divergência antes de fechar o paciente.");
            }
        }
        c.setUsuarioRegistro(user == null ? null : user.matricula());
        c.setRegistradoEm(LocalDateTime.now());
        c.persist();
        rastro.registrar(cirurgia, "CONTAGEM " + c.getMomento(), CirurgiaRegras.descrever(CirurgiaRegras.campos("item", c.getTipo(),
                "quantidade", c.getQuantidade(), "conforme", c.isConforme(), "divergência", c.getDivergencia(),
                "conferente", c.getConferente(), "segundo conferente", c.getSegundoConferente())), null, user);
        return c;
    }

    @Transactional
    public CirurgiaOpme registrarOpme(int idcirurgia, CirurgiaOpme dados, AuthenticatedUser user) {
        CirurgiaAgendamento cirurgia = buscarAberta(idcirurgia);
        if (dados == null || texto(dados.getDescricao()).isBlank()) {
            throw new IllegalArgumentException("Descrição do material OPME é obrigatória.");
        }
        CirurgiaOpme o = new CirurgiaOpme();
        o.setIdcirurgia(idcirurgia);
        o.setCodigo(texto(dados.getCodigo()));
        o.setDescricao(texto(dados.getDescricao()));
        o.setFabricante(texto(dados.getFabricante()));
        o.setFornecedor(texto(dados.getFornecedor()));
        o.setLote(texto(dados.getLote()));
        o.setRegistroAnvisa(texto(dados.getRegistroAnvisa()));
        o.setValidade(texto(dados.getValidade()));
        o.setQuantidade(dados.getQuantidade() < 1 ? 1 : dados.getQuantidade());
        o.setValorUnitario(dados.getValorUnitario());
        o.setUtilizado(dados.isUtilizado());
        o.setDevolvido(dados.isDevolvido());
        if (o.isUtilizado() && o.getLote().isBlank()) {
            throw new IllegalArgumentException("Informe o lote do material OPME utilizado (rastreabilidade obrigatória).");
        }
        o.setUsuarioRegistro(user == null ? null : user.matricula());
        o.persist();
        rastro.registrar(cirurgia, "OPME REGISTRADO", descreverOpme(o), null, user);
        return o;
    }

    private static String descreverOpme(CirurgiaOpme o) {
        return CirurgiaRegras.descrever(CirurgiaRegras.campos("material", o.getDescricao(), "código", o.getCodigo(),
                "quantidade", o.getQuantidade(), "lote", o.getLote(), "validade", o.getValidade(), "registro Anvisa", o.getRegistroAnvisa(),
                "fabricante", o.getFabricante(), "fornecedor", o.getFornecedor(), "valor unitário", o.getValorUnitario(),
                "utilizado", o.isUtilizado(), "devolvido", o.isDevolvido()));
    }

    @Transactional
    public void removerOpme(int idcirurgia, int idopme, AuthenticatedUser user) {
        CirurgiaAgendamento c = buscarAberta(idcirurgia);
        CirurgiaOpme o = CirurgiaOpme.findById((long) idopme);
        if (o == null || o.getIdcirurgia() != idcirurgia) {
            throw new IllegalArgumentException("Material OPME não encontrado nesta cirurgia.");
        }
        if (o.isUtilizado()) {
            throw new IllegalArgumentException("Material já registrado como utilizado não pode ser removido.");
        }
        rastro.registrar(c, "OPME REMOVIDO", descreverOpme(o), null, user);
        o.delete();
    }

    public Map<String, Object> pendenciasParaEncerrar(int idcirurgia) {
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", idcirurgia).firstResult();
        List<String> pendencias = new java.util.ArrayList<>();
        if (t == null || t.getFimCirurgia() == null) {
            pendencias.add("Registrar o fim da cirurgia.");
        }
        if (t == null || t.getSaidaSala() == null) {
            pendencias.add("Registrar a saída de sala.");
        }
        if (!checklistConforme(idcirurgia, MomentoChecklistCirurgico.SIGN_OUT)) {
            pendencias.add("Registrar o Sign Out do checklist de cirurgia segura.");
        }
        pendencias.addAll(CirurgiaRegras.pendenciasContagem(CirurgiaPreparoService.contagens(idcirurgia)));
        if (CirurgiaProcedimento.count("idcirurgia = ?1 and realizado = true", idcirurgia) == 0) {
            pendencias.add("Confirmar quais procedimentos foram realizados.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pode", pendencias.isEmpty());
        m.put("pendencias", pendencias);
        return m;
    }

    /**
     * Confirma quais procedimentos foram de fato realizados.
     *
     * Separado do agendamento de proposito: o que entra no faturamento e o ato
     * executado, nao o planejado. Procedimento cancelado no intraoperatorio fica
     * registrado na cirurgia, mas nao vira producao.
     */
    @Transactional
    public List<CirurgiaProcedimento> confirmarRealizados(int idcirurgia, Map<String, Boolean> realizados,
            AuthenticatedUser user) {

        CirurgiaAgendamento c = buscarAberta(idcirurgia);
        List<CirurgiaProcedimento> procedimentos = CirurgiaProcedimento.list("idcirurgia", idcirurgia);
        if (realizados == null || realizados.isEmpty()) {
            return procedimentos;
        }
        for (CirurgiaProcedimento p : procedimentos) {
            Boolean valor = realizados.get(String.valueOf(p.getIdprocedimento()));
            if (valor != null) {
                p.setRealizado(Boolean.TRUE.equals(valor));
            }
        }
        rastro.registrar(c, "PROCEDIMENTOS REALIZADOS", procedimentos.stream()
                .map(p -> texto(p.getDescricao()) + ": " + (p.isRealizado() ? "realizado" : "não realizado"))
                .collect(java.util.stream.Collectors.joining("; ")), null, user);
        return procedimentos;
    }

    /**
     * Encerra a cirurgia e gera a producao dos procedimentos realizados.
     *
     * Devolve um mapa em vez da entidade porque o encerramento passou a ter dois
     * resultados que a tela precisa mostrar: o registro assistencial e quantas
     * linhas foram para o faturamento.
     *
     * Falha ao gerar a producao nao desfaz o encerramento: o registro do que foi
     * feito no paciente e assistencial e nao pode ficar refem do faturamento,
     * que pode ser refeito depois pela mesma chave de controle.
     */
    @Transactional
    public Map<String, Object> encerrar(int idcirurgia, AuthenticatedUser user) {
        CirurgiaAgendamento c = encerrarRegistro(idcirurgia, user);

        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("cirurgia", c);
        try {
            int linhas = cirurgiaFaturamentoService.gerarProducao(c, user);
            resultado.put("producaoGerada", linhas);
            if (linhas == 0) {
                resultado.put("avisoFaturamento",
                        "Nenhum procedimento marcado como realizado: nada foi enviado ao faturamento.");
            }
        } catch (RuntimeException e) {
            resultado.put("producaoGerada", 0);
            resultado.put("avisoFaturamento",
                    "Cirurgia encerrada, mas a produção não foi gerada: " + e.getMessage());
        }
        return resultado;
    }

    /**
     * Regera a producao de uma cirurgia ja encerrada.
     *
     * Existe porque o encerramento nao desfaz nada quando o faturamento falha: a
     * cirurgia fica ENCERRADA sem linha no afaturar e, sem este caminho, nao havia
     * como recuperar. gerarProducao e reentrante pela chave de controle, entao
     * chamar de novo nao duplica o que ja foi gerado.
     */
    public Map<String, Object> reprocessarProducao(int idcirurgia, AuthenticatedUser user) {
        CirurgiaAgendamento c = buscar(idcirurgia);
        if (!CirurgiaStatus.ENCERRADA.name().equals(c.getStatus())) {
            throw new IllegalArgumentException("Só é possível reprocessar a produção de cirurgia encerrada.");
        }
        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("cirurgia", c);
        try {
            int linhas = cirurgiaFaturamentoService.gerarProducao(c, user);
            resultado.put("producaoGerada", linhas);
            if (linhas == 0) {
                resultado.put("avisoFaturamento",
                        "Nenhum procedimento marcado como realizado: nada foi enviado ao faturamento.");
            }
        } catch (RuntimeException e) {
            resultado.put("producaoGerada", 0);
            resultado.put("avisoFaturamento", "A produção não foi gerada: " + e.getMessage());
        }
        rastro.registrar(c, "FATURAMENTO REPROCESSADO", resultado.get("producaoGerada") + " linha(s) enviada(s)"
                + (resultado.get("avisoFaturamento") == null ? "" : "; " + resultado.get("avisoFaturamento")), null, user);
        return resultado;
    }

    private CirurgiaAgendamento encerrarRegistro(int idcirurgia, AuthenticatedUser user) {
        CirurgiaAgendamento c = buscar(idcirurgia);
        if (CirurgiaStatus.ENCERRADA.name().equals(c.getStatus())) {
            throw new IllegalArgumentException("Cirurgia já encerrada.");
        }
        Map<String, Object> validacao = pendenciasParaEncerrar(idcirurgia);
        if (!Boolean.TRUE.equals(validacao.get("pode"))) {
            @SuppressWarnings("unchecked")
            List<String> pendencias = (List<String>) validacao.get("pendencias");
            throw new IllegalArgumentException("Não é possível encerrar: " + String.join(" ", pendencias));
        }
        c.setStatus(CirurgiaStatus.ENCERRADA.name());
        c.setAtualizadoEm(LocalDateTime.now());
        c.setUsuarioAtualizacao(user == null ? null : user.matricula());

        CirurgiaDescricao descricao = CirurgiaDescricao.find("idcirurgia", idcirurgia).firstResult();
        if (descricao == null) {
            CirurgiaDescricao nova = new CirurgiaDescricao();
            nova.setIdcirurgia(idcirurgia);
            nova.persist();
        }

        // Fecha o ciclo da fila: quem entrou na lista de espera sai dela como
        // realizado, sem depender de alguem lembrar de atualizar as duas telas.
        CirurgiaListaEspera espera = CirurgiaListaEspera.find("idcirurgia", idcirurgia).firstResult();
        if (espera != null && !"REALIZADA".equals(espera.getStatus())) {
            espera.setStatus("REALIZADA");
            espera.setAtualizadoEm(LocalDateTime.now());
            rastro.registrar(espera, "FILA: CIRURGIA REALIZADA", "cirurgia " + c.getNumero(), null, user);
        }
        rastro.registrar(c, "CIRURGIA ENCERRADA", null, null, user);
        return c;
    }
}
