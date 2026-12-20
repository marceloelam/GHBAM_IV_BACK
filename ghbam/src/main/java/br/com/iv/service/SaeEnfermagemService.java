package br.com.iv.service;

import java.io.Serializable;
import java.text.Normalizer;
import java.util.Locale;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import br.com.iv.cdss.entity.RegistroBeiraLeito;
import br.com.iv.dto.SaeEnfermagemDto;
import br.com.iv.entity.SaeEnfermagem;
import br.com.iv.repository.SaeEnfermagemRepository;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

@ApplicationScoped
public class SaeEnfermagemService implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final List<String> CAMPOS_CHECAGEM = List.of("checado", "checadoPor", "checadoEm", "naoRealizado", "justificativa");
    private static final Set<String> ESCALAS = Set.of("riscoQueda", "morseEscore", "morseItens",
            "riscoLesaoPressao", "bradenEscore", "bradenItens");

    @Inject
    SaeEnfermagemRepository repository;

    @Inject
    ObjectMapper mapper;

    @Inject
    AssinaturaClinicaService assinaturas;

    @Inject
    EnfermagemLogService logEnfermagem;

    public SaeEnfermagemDto buscar(Integer idbam, Integer idpaciente, LocalDate data, String tipoSae) {
        return toDto(repository.buscarRegistro(idbam, idpaciente, data, tipoSae(tipoSae)));
    }

    public List<SaeEnfermagemDto> listarHistorico(Integer idbam, Integer idpaciente) {
        Map<Integer, List<RegistroBeiraLeito>> execucoes = new HashMap<>();
        return repository.listarHistorico(idbam, idpaciente).stream()
                .map(item -> toDto(item, execucoes.computeIfAbsent(item.getIdbam() == null ? 0 : item.getIdbam(),
                        repository::listarExecucoes)))
                .toList();
    }

    @Transactional
    public ResultadoSalvar salvar(SaeEnfermagemDto dto, AuthenticatedUser usuario) {
        if (dto == null || dto.getPaciente() == null || dto.getPaciente().isNull()) {
            throw new IllegalArgumentException("Paciente obrigatorio");
        }
        String uuid = safe(dto.getUuid());
        SaeEnfermagem item = uuid.isBlank() ? null : repository.buscarPorUuid(uuid);
        JsonNode paciente = dto.getPaciente();
        Integer idPaciente = intNode(paciente, "idpaciente", "idPaciente", "pacienteId");
        Integer idBam = intNode(paciente, "bam", "idbam", "nbam");
        if ((idPaciente == null || idPaciente <= 0) && (idBam == null || idBam <= 0)) {
            throw new IllegalArgumentException("Informe identificador valido do paciente ou BAM");
        }
        // Mesma regra da tela: enfermeiro monta o processo; tecnico so checa a prescricao (Lei 7.498/86).
        boolean enfermeiro = ehEnfermeiro(usuario);
        if (!enfermeiro && !ehTecnicoEnfermagem(usuario)) {
            throw new SecurityException("Somente enfermeiros podem montar, alterar ou concluir o Processo de Enfermagem.");
        }
        boolean criado = item == null;
        if (item == null && !enfermeiro) {
            throw new SecurityException("Somente enfermeiros podem iniciar a SAE. Tecnicos de enfermagem realizam a checagem dos itens prescritos.");
        }
        if (item == null) {
            LocalDate dataNova = dto.getData() == null ? LocalDate.now() : dto.getData();
            if (repository.buscarRegistro(idBam, idPaciente, dataNova, tipoSae(dto.getTipoSae())) != null) {
                throw new IllegalStateException("Ja existe SAE deste tipo para o paciente nesta data, registrada por outro profissional ou em outra aba. Selecione o paciente novamente para carregar a versao atual.");
            }
            uuid = UUID.randomUUID().toString();
            item = new SaeEnfermagem();
            item.setUuid(uuid);
        } else {
            if (!mesmoPaciente(item, idPaciente, idBam)) {
                throw new IllegalStateException("UUID da SAE nao pertence ao paciente informado");
            }
            exigirVersaoAtual(item, dto);
            boolean concluida = "CONCLUIDA".equals(item.getStatus());
            if (concluida || !enfermeiro) {
                // Concluida ou tecnico: so aceita a checagem de itens da prescricao (implementacao ao longo do dia).
                if (!somenteChecagemDePrescricao(item, dto)) {
                    if (concluida) {
                        throw new IllegalStateException("SAE concluida nao pode ser alterada; crie uma retificacao formal");
                    }
                    throw new SecurityException("Tecnico de enfermagem pode apenas checar itens da prescricao; as demais etapas sao do enfermeiro.");
                }
                SaeEnfermagem vigente = repository.buscarRegistro(item.getIdbam(), item.getIdpaciente(), item.getData(), item.getTipoSae());
                if (vigente != null && !item.getUuid().equals(vigente.getUuid())) {
                    throw new IllegalStateException("Esta versao da SAE foi retificada. Abra a versao mais recente para checar a prescricao.");
                }
                JsonNode antesDaChecagem = fromJson(item.getPrescricoesJson(), "[]");
                JsonNode checadas = carimbarChecagens(antesDaChecagem, dto.getPrescricoes(), usuario);
                item.setPrescricoesJson(toJson(checadas, "[]"));
                item.setAtualizadoPor(safe(usuario.nome()));
                item.setAtualizadoPorMatricula(safe(usuario.matricula()));
                item.persist();
                repository.flush();
                registrarLog(item, usuario, SaeAlteracoes.prescricoes(antesDaChecagem, checadas));
                return new ResultadoSalvar(toDto(item), false);
            }
            exigirChecagensPreservadas(item, dto);
            exigirEvolucoesPreservadas(item, dto);
            exigirConteudoNaoAssinado(item, dto);
        }

        JsonNode prescricoesAntes = fromJson(item.getPrescricoesJson(), "[]");
        JsonNode prescricoes = carimbarChecagens(prescricoesAntes, dto.getPrescricoes(), usuario);
        JsonNode evolucoesAntes = fromJson(item.getEvolucoesJson(), "[]");
        JsonNode evolucoes = carimbarEvolucoes(evolucoesAntes, dto.getEvolucoes(), usuario);
        boolean concluindo = "CONCLUIDA".equals(status(dto.getStatus()));
        if (concluindo) {
            exigirProntaParaConcluir(item, dto, criado);
        }
        List<String> alteracoes = new ArrayList<>();
        if (criado) {
            alteracoes.add("iniciou a SAE");
        }
        alteracoes.addAll(SaeAlteracoes.historico(fromJson(item.getHistoricoJson(), "{}"), ouVazio(dto.getHistorico(), "{}")));
        alteracoes.addAll(SaeAlteracoes.diagnosticos(fromJson(item.getDiagnosticosJson(), "[]"), ouVazio(dto.getDiagnosticos(), "[]")));
        alteracoes.addAll(SaeAlteracoes.cuidados(fromJson(item.getCuidadosJson(), "[]"), ouVazio(dto.getCuidados(), "[]")));
        alteracoes.addAll(SaeAlteracoes.prescricoes(prescricoesAntes, prescricoes));
        alteracoes.addAll(SaeAlteracoes.evolucoes(evolucoesAntes, evolucoes));
        if (concluindo) {
            alteracoes.add("concluiu e assinou a SAE");
        }

        item.setStatus(status(dto.getStatus()));
        if (criado) {
            // Data e tipo identificam o registro; uma SAE existente nao muda de dia nem de tipo.
            item.setTipoSae(tipoSae(dto.getTipoSae()));
            item.setData(dto.getData() == null ? LocalDate.now() : dto.getData());
        }
        item.setIdpaciente(idPaciente);
        item.setIdbam(idBam);
        item.setProntuario(textNode(paciente, "prontuario", "nprontuario"));
        item.setNomepaciente(textNode(paciente, "nome", "paciente", "nomepaciente"));
        item.setUnidade(safe(usuario.unidade()));
        item.setPacienteJson(toJson(dto.getPaciente(), "{}"));
        item.setHistoricoJson(toJson(dto.getHistorico(), "{}"));
        item.setDiagnosticosJson(toJson(dto.getDiagnosticos(), "[]"));
        item.setCuidadosJson(toJson(dto.getCuidados(), "[]"));
        item.setPrescricoesJson(toJson(prescricoes, "[]"));
        item.setEvolucoesJson(toJson(evolucoes, "[]"));
        if (criado) {
            item.setCriadoPor(safe(usuario.nome()));
            item.setCriadoPorMatricula(safe(usuario.matricula()));
        }
        item.setAtualizadoPor(safe(usuario.nome()));
        item.setAtualizadoPorMatricula(safe(usuario.matricula()));
        item.persist();
        // Garante que atualizadoEm (PreUpdate) volte ja atualizado para a trava de edicao concorrente.
        repository.flush();
        registrarLog(item, usuario, alteracoes);

        return new ResultadoSalvar(toDto(item), criado);
    }

    public record ResultadoSalvar(SaeEnfermagemDto sae, boolean criado) { }

    /** Uma linha no log por alteracao: quem, para qual paciente e o que mudou. */
    private void registrarLog(SaeEnfermagem item, AuthenticatedUser usuario, List<String> alteracoes) {
        String referencia = " (SAE " + item.getTipoSae() + " de " + item.getData().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                + ", versão " + (item.getVersao() == null ? 1 : item.getVersao()) + ")";
        for (String alteracao : alteracoes) {
            logEnfermagem.registrar(usuario, "SAE Enfermagem", item.getIdbam(), item.getNomepaciente(), alteracao + referencia);
        }
    }

    private JsonNode ouVazio(JsonNode node, String padrao) {
        return node == null || node.isNull() ? fromJson(padrao, padrao) : node;
    }

    // Autor e hora da checagem saem da sessao e do relogio do servidor, nunca do que a tela enviou.
    private JsonNode carimbarChecagens(JsonNode antigos, JsonNode novos, AuthenticatedUser usuario) {
        Map<String, JsonNode> porUuid = porUuid(antigos);
        ArrayNode resultado = mapper.createArrayNode();
        for (JsonNode novo : ouVazio(novos, "[]")) {
            JsonNode antigo = porUuid.get(novo.path("uuid").asText(""));
            boolean checagemNova = novo.path("checado").asBoolean(false)
                    && (antigo == null || !antigo.path("checado").asBoolean(false));
            if (checagemNova) {
                ObjectNode carimbado = novo.deepCopy();
                carimbado.put("checadoPor", assinaturaProfissional(usuario));
                carimbado.put("checadoEm", agoraIso());
                resultado.add(carimbado);
            } else {
                resultado.add(novo);
            }
        }
        return resultado;
    }

    private JsonNode carimbarEvolucoes(JsonNode antigas, JsonNode novas, AuthenticatedUser usuario) {
        Map<String, JsonNode> porUuid = porUuid(antigas);
        ArrayNode resultado = mapper.createArrayNode();
        for (JsonNode nova : ouVazio(novas, "[]")) {
            if (nova.isObject() && !porUuid.containsKey(nova.path("uuid").asText(""))) {
                ObjectNode carimbada = nova.deepCopy();
                carimbada.put("criadoEm", agoraIso());
                carimbada.putObject("profissional")
                        .put("nome", safe(usuario.nome()))
                        .put("matricula", safe(usuario.matricula()))
                        .put("coren", safe(usuario.corem()))
                        .put("categoria", categoria(usuario));
                resultado.add(carimbada);
            } else {
                resultado.add(nova);
            }
        }
        return resultado;
    }

    private static String agoraIso() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    // Nome + categoria + COREN, como a tela ja exibia; sem COREN no cadastro, usa a matricula.
    private String assinaturaProfissional(AuthenticatedUser usuario) {
        String coren = safe(usuario.corem());
        return safe(usuario.nome()) + " - " + categoria(usuario)
                + (coren.isEmpty() ? " - Mat. " + safe(usuario.matricula()) : " - COREN: " + coren);
    }

    private String categoria(AuthenticatedUser usuario) {
        if (ehEnfermeiro(usuario)) {
            return "ENF";
        }
        return cargoNormalizado(usuario).contains("AUXILIAR") ? "AE" : "TE";
    }

    private void exigirEvolucoesPreservadas(SaeEnfermagem item, SaeEnfermagemDto dto) {
        Map<String, JsonNode> novas = porUuid(dto.getEvolucoes());
        for (JsonNode antiga : fromJson(item.getEvolucoesJson(), "[]")) {
            if (!antiga.equals(novas.get(antiga.path("uuid").asText("")))) {
                throw new IllegalStateException("Evolução já registrada não pode ser alterada nem excluída. Registre uma nova evolução.");
            }
        }
    }

    // Assinada e ainda nao concluida (queda de rede entre as duas chamadas): o conteudo tem que ser o assinado.
    private void exigirConteudoNaoAssinado(SaeEnfermagem item, SaeEnfermagemDto dto) {
        if (assinaturas.assinaturaAtivaPorDocumento(AssinaturaClinicaService.SAE_ENFERMAGEM, item.getId()) == null) {
            return;
        }
        if (!mesmoJson(item.getHistoricoJson(), dto.getHistorico(), "{}")
                || !mesmoJson(item.getDiagnosticosJson(), dto.getDiagnosticos(), "[]")
                || !mesmoJson(item.getCuidadosJson(), dto.getCuidados(), "[]")
                || !mesmoJson(item.getEvolucoesJson(), dto.getEvolucoes(), "[]")
                || !semChecagem(fromJson(item.getPrescricoesJson(), "[]")).equals(semChecagem(dto.getPrescricoes()))) {
            throw new IllegalStateException("Esta SAE já foi assinada. Selecione o paciente novamente, conclua a SAE e, para corrigir, crie uma retificação.");
        }
    }

    private List<JsonNode> semChecagem(JsonNode prescricoes) {
        List<JsonNode> itens = new ArrayList<>();
        for (JsonNode item : ouVazio(prescricoes, "[]")) {
            JsonNode copia = item.deepCopy();
            if (copia instanceof ObjectNode objeto) {
                objeto.remove(CAMPOS_CHECAGEM);
            }
            itens.add(copia);
        }
        return itens;
    }

    // Mesmas exigencias da tela (Res. COFEN 736/2024, art. 4o), agora tambem no servidor.
    private void exigirProntaParaConcluir(SaeEnfermagem item, SaeEnfermagemDto dto, boolean criado) {
        List<String> faltas = new ArrayList<>();
        JsonNode historico = ouVazio(dto.getHistorico(), "{}");
        if (!avaliacaoPreenchida(historico)) {
            faltas.add("avaliação");
        }
        String tipo = criado ? tipoSae(dto.getTipoSae()) : item.getTipoSae();
        if ("PEDIATRICA".equals(tipo) && (algumVazio(historico, "responsavelPediatrico", "escalaDorPediatrica", "medidasQuedaPediatrica")
                || historico.path("humptyDumptyItens").size() < 7)) {
            faltas.add("avaliação pediátrica");
        }
        if ("CTI".equals(tipo) && algumVazio(historico, "glasgow", "rass", "camIcu", "dorSedacaoCti", "suporteCti", "bundlesCti")) {
            faltas.add("avaliação da CTI");
        }
        JsonNode diagnosticos = ouVazio(dto.getDiagnosticos(), "[]");
        if (diagnosticos.isEmpty()) {
            faltas.add("diagnóstico");
        }
        for (JsonNode diagnostico : diagnosticos) {
            if (algumVazio(diagnostico, "prioridade", "resultadoEsperado")) {
                faltas.add("prioridade e resultado esperado de cada diagnóstico");
                break;
            }
        }
        if (ouVazio(dto.getCuidados(), "[]").isEmpty()) {
            faltas.add("plano de cuidados");
        }
        if (ouVazio(dto.getPrescricoes(), "[]").isEmpty()) {
            faltas.add("prescrição");
        }
        if (ouVazio(dto.getEvolucoes(), "[]").isEmpty()) {
            faltas.add("evolução");
        }
        if (!faltas.isEmpty()) {
            throw new IllegalArgumentException("Para concluir a SAE falta registrar: " + String.join(", ", faltas) + ".");
        }
        if (criado || assinaturas.assinaturaAtivaPorDocumento(AssinaturaClinicaService.SAE_ENFERMAGEM, item.getId()) == null) {
            throw new IllegalStateException("A SAE precisa ser assinada pelo enfermeiro antes de ser concluída.");
        }
    }

    private boolean avaliacaoPreenchida(JsonNode historico) {
        Iterator<String> campos = historico.fieldNames();
        while (campos.hasNext()) {
            String campo = campos.next();
            JsonNode valor = historico.path(campo);
            if (valor.isValueNode() && !ESCALAS.contains(campo) && !SaeAlteracoes.valor(valor).isEmpty()) {
                return true;
            }
        }
        for (String escala : List.of("morseItens", "bradenItens")) {
            for (JsonNode marcado : historico.path(escala)) {
                if (!SaeAlteracoes.valor(marcado).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean algumVazio(JsonNode node, String... campos) {
        for (String campo : campos) {
            if (SaeAlteracoes.valor(node.path(campo)).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // Trava otimista: quem abriu a SAE antes de outro profissional salvar nao sobrescreve o trabalho dele.
    private void exigirVersaoAtual(SaeEnfermagem item, SaeEnfermagemDto dto) {
        LocalDateTime lido = dto.getAtualizadoEmLido();
        LocalDateTime atual = item.getAtualizadoEm();
        if (lido == null || atual == null) {
            return;
        }
        if (!lido.truncatedTo(ChronoUnit.MILLIS).equals(atual.truncatedTo(ChronoUnit.MILLIS))) {
            throw new IllegalStateException("Esta SAE foi alterada por " + safe(item.getAtualizadoPor())
                    + " depois que voce a abriu. Selecione o paciente novamente para carregar a versao atual antes de salvar.");
        }
    }

    // Item ja checado nao pode ser "deschecado" nem ter autor/horario da checagem alterados.
    private void exigirChecagensPreservadas(SaeEnfermagem item, SaeEnfermagemDto dto) {
        Map<String, JsonNode> novos = porUuid(dto.getPrescricoes());
        for (JsonNode antigo : fromJson(item.getPrescricoesJson(), "[]")) {
            if (!antigo.path("checado").asBoolean(false)) {
                continue;
            }
            JsonNode novo = novos.get(antigo.path("uuid").asText(""));
            if (novo == null) {
                continue; // exclusao de item checado e permitida e vai para o log com autor e hora da checagem
            }
            if (!novo.path("checado").asBoolean(false)
                    || !antigo.path("checadoPor").equals(novo.path("checadoPor"))
                    || !antigo.path("checadoEm").equals(novo.path("checadoEm"))
                    || !antigo.path("naoRealizado").equals(novo.path("naoRealizado"))
                    || !antigo.path("justificativa").equals(novo.path("justificativa"))) {
                throw new IllegalStateException("A checagem de um item da prescricao nao pode ser desfeita nem alterada.");
            }
        }
    }

    private boolean somenteChecagemDePrescricao(SaeEnfermagem item, SaeEnfermagemDto dto) {
        if (!status(dto.getStatus()).equals(item.getStatus())
                || !mesmoJson(item.getHistoricoJson(), dto.getHistorico(), "{}")
                || !mesmoJson(item.getDiagnosticosJson(), dto.getDiagnosticos(), "[]")
                || !mesmoJson(item.getCuidadosJson(), dto.getCuidados(), "[]")
                || !mesmoJson(item.getEvolucoesJson(), dto.getEvolucoes(), "[]")) {
            return false;
        }
        JsonNode antigos = fromJson(item.getPrescricoesJson(), "[]");
        JsonNode novos = dto.getPrescricoes() == null ? mapper.createArrayNode() : dto.getPrescricoes();
        if (!antigos.isArray() || !novos.isArray() || antigos.size() != novos.size()) {
            return false;
        }
        boolean houveChecagem = false;
        for (int i = 0; i < antigos.size(); i++) {
            JsonNode antigo = antigos.get(i);
            JsonNode novo = novos.get(i);
            if (antigo.equals(novo)) {
                continue;
            }
            if (antigo.path("checado").asBoolean(false) || !novo.path("checado").asBoolean(false)
                    || safe(novo.path("checadoPor").asText("")).isBlank()) {
                return false;
            }
            // Item nao realizado exige justificativa (guia COREN-SP do Processo de Enfermagem, p. 53).
            if (novo.path("naoRealizado").asBoolean(false) && safe(novo.path("justificativa").asText("")).isBlank()) {
                return false;
            }
            ObjectNode semChecagemAntigo = antigo.deepCopy();
            ObjectNode semChecagemNovo = novo.deepCopy();
            for (String campo : CAMPOS_CHECAGEM) {
                semChecagemAntigo.remove(campo);
                semChecagemNovo.remove(campo);
            }
            if (!semChecagemAntigo.equals(semChecagemNovo)) {
                return false;
            }
            houveChecagem = true;
        }
        return houveChecagem;
    }

    // Espelha normalizarCargo do frontend (sem acento, maiusculo).
    private String cargoNormalizado(AuthenticatedUser usuario) {
        String cargo = usuario == null ? "" : safe(usuario.cargo());
        return Normalizer.normalize(cargo, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }

    private boolean ehEnfermeiro(AuthenticatedUser usuario) {
        return cargoNormalizado(usuario).contains("ENFERMEIRO");
    }

    private boolean ehTecnicoEnfermagem(AuthenticatedUser usuario) {
        String cargo = cargoNormalizado(usuario);
        // Auxiliar tambem implementa e checa os cuidados prescritos (Res. COFEN 736/2024, art. 7o).
        return "TEC".equals(cargo) || cargo.contains("TECNICO")
                || (cargo.contains("AUXILIAR") && cargo.contains("ENFERMAGEM"));
    }

    private boolean mesmoJson(String armazenado, JsonNode recebido, String fallback) {
        JsonNode atual = fromJson(armazenado, fallback);
        JsonNode novo = recebido == null || recebido.isNull() ? fromJson(fallback, fallback) : recebido;
        return atual.equals(novo);
    }

    private Map<String, JsonNode> porUuid(JsonNode lista) {
        Map<String, JsonNode> mapa = new HashMap<>();
        if (lista != null && lista.isArray()) {
            lista.forEach(node -> mapa.put(node.path("uuid").asText(""), node));
        }
        return mapa;
    }

    private boolean mesmoPaciente(SaeEnfermagem item, Integer idPaciente, Integer idBam) {
        boolean pacienteDivergente = idPaciente != null && item.getIdpaciente() != null
                && !idPaciente.equals(item.getIdpaciente());
        boolean bamDivergente = idBam != null && item.getIdbam() != null
                && !idBam.equals(item.getIdbam());
        if (pacienteDivergente || bamDivergente) {
            return false;
        }
        return (idPaciente != null && idPaciente.equals(item.getIdpaciente()))
                || (idBam != null && idBam.equals(item.getIdbam()));
    }

    private SaeEnfermagemDto toDto(SaeEnfermagem item) {
        return item == null ? null : toDto(item, repository.listarExecucoes(item.getIdbam()));
    }

    private JsonNode execucoesDosItens(JsonNode prescricoes, List<RegistroBeiraLeito> registros) {
        Set<String> itens = porUuid(prescricoes).keySet();
        ArrayNode lista = mapper.createArrayNode();
        for (RegistroBeiraLeito r : registros) {
            if (!itens.contains(r.getGrupo())) {
                continue;
            }
            lista.addObject()
                    .put("item", r.getGrupo())
                    .put("etapa", r.getEtapa())
                    .put("justificativa", fromJson(r.getDados(), "{}").path("justificativa").asText(""))
                    .put("por", safe(r.getRegistradoPor()) + " - Mat. " + safe(r.getRegistradoPorMatricula()))
                    .put("em", String.valueOf(r.getRegistradoEm()));
        }
        return lista;
    }

    private SaeEnfermagemDto toDto(SaeEnfermagem item, List<RegistroBeiraLeito> registros) {
        SaeEnfermagemDto dto = new SaeEnfermagemDto();
        dto.setId(item.getId());
        dto.setUuid(item.getUuid());
        dto.setStatus(item.getStatus());
        dto.setTipoSae(item.getTipoSae());
        dto.setVersao(item.getVersao());
        dto.setUuidOrigem(item.getUuidOrigem());
        dto.setMotivoRetificacao(item.getMotivoRetificacao());
        dto.setData(item.getData());
        dto.setPaciente(fromJson(item.getPacienteJson(), "{}"));
        dto.setHistorico(fromJson(item.getHistoricoJson(), "{}"));
        dto.setDiagnosticos(fromJson(item.getDiagnosticosJson(), "[]"));
        dto.setCuidados(fromJson(item.getCuidadosJson(), "[]"));
        dto.setPrescricoes(fromJson(item.getPrescricoesJson(), "[]"));
        dto.setEvolucoes(fromJson(item.getEvolucoesJson(), "[]"));
        dto.setCriadoPor(mapper.createObjectNode()
                .put("nome", safe(item.getCriadoPor()))
                .put("matricula", safe(item.getCriadoPorMatricula())));
        dto.setAtualizadoPor(mapper.createObjectNode()
                .put("nome", safe(item.getAtualizadoPor()))
                .put("matricula", safe(item.getAtualizadoPorMatricula())));
        dto.setCriadoEm(item.getCriadoEm());
        dto.setAtualizadoEm(item.getAtualizadoEm());
        dto.setGravado(true);
        dto.setExecucoes(execucoesDosItens(dto.getPrescricoes(), registros));
        return dto;
    }

    @Transactional
    public SaeEnfermagemDto retificar(String uuid, String motivo, AuthenticatedUser usuario) {
        if (!ehEnfermeiro(usuario)) {
            throw new SecurityException("Somente enfermeiros podem retificar o Processo de Enfermagem.");
        }
        SaeEnfermagem original = repository.buscarPorUuid(uuid);
        if (original == null) {
            throw new IllegalArgumentException("SAE original nao encontrada");
        }
        if (!"CONCLUIDA".equals(original.getStatus())) {
            throw new IllegalStateException("Somente SAE concluida pode ser retificada");
        }
        SaeEnfermagem maisRecente = repository.buscarRegistro(original.getIdbam(), original.getIdpaciente(),
                original.getData(), original.getTipoSae());
        if (maisRecente != null && !original.getUuid().equals(maisRecente.getUuid())) {
            throw new IllegalStateException("Esta versao ja foi retificada (versao " + maisRecente.getVersao()
                    + " existe). Abra a versao mais recente no historico.");
        }
        String motivoSeguro = safe(motivo);
        if (motivoSeguro.isBlank()) {
            throw new IllegalArgumentException("Motivo da retificacao obrigatorio");
        }

        SaeEnfermagem nova = new SaeEnfermagem();
        nova.setUuid(UUID.randomUUID().toString());
        nova.setUuidOrigem(original.getUuid());
        nova.setMotivoRetificacao(motivoSeguro);
        nova.setVersao((original.getVersao() == null ? 1 : original.getVersao()) + 1);
        nova.setStatus("EM_ANDAMENTO");
        nova.setTipoSae(original.getTipoSae());
        nova.setData(original.getData());
        nova.setIdpaciente(original.getIdpaciente());
        nova.setIdbam(original.getIdbam());
        nova.setProntuario(original.getProntuario());
        nova.setNomepaciente(original.getNomepaciente());
        nova.setUnidade(safe(usuario.unidade()));
        nova.setPacienteJson(original.getPacienteJson());
        nova.setHistoricoJson(original.getHistoricoJson());
        nova.setDiagnosticosJson(original.getDiagnosticosJson());
        nova.setCuidadosJson(original.getCuidadosJson());
        nova.setPrescricoesJson(original.getPrescricoesJson());
        nova.setEvolucoesJson(original.getEvolucoesJson());
        nova.setCriadoPor(safe(usuario.nome()));
        nova.setCriadoPorMatricula(safe(usuario.matricula()));
        nova.setAtualizadoPor(safe(usuario.nome()));
        nova.setAtualizadoPorMatricula(safe(usuario.matricula()));
        nova.persist();
        registrarLog(nova, usuario, List.of("abriu retificação da SAE concluída, motivo: \"" + motivoSeguro + "\""));
        return toDto(nova);
    }

    private String toJson(JsonNode node, String fallback) {
        return node == null || node.isNull() ? fallback : node.toString();
    }

    private JsonNode fromJson(String json, String fallback) {
        try {
            return mapper.readTree(safe(json).isBlank() ? fallback : json);
        } catch (Exception e) {
            try {
                return mapper.readTree(fallback);
            } catch (Exception ignored) {
                return mapper.createObjectNode();
            }
        }
    }

    private String status(String value) {
        return "CONCLUIDA".equals(safe(value).toUpperCase()) ? "CONCLUIDA" : "EM_ANDAMENTO";
    }

    private String tipoSae(String value) {
        String tipo = safe(value).toUpperCase();
        return switch (tipo) {
            case "PEDIATRICA", "CTI", "GERAL" -> tipo;
            default -> "GERAL";
        };
    }

    private String textNode(JsonNode node, String... names) {
        if (node == null || node.isNull()) {
            return "";
        }
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && !value.isNull()) {
                return safe(value.asText());
            }
        }
        return "";
    }

    private Integer intNode(JsonNode node, String... names) {
        String value = textNode(node, names).replaceAll("\\D+", "");
        if (value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String safe(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n]+", " ").trim();
    }
}
