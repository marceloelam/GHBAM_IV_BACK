package br.com.iv.service;

import java.io.Serializable;
import java.text.Normalizer;
import java.util.Locale;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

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

    @Inject
    SaeEnfermagemRepository repository;

    @Inject
    ObjectMapper mapper;

    public SaeEnfermagemDto buscar(Integer idbam, Integer idpaciente, LocalDate data, String tipoSae) {
        return toDto(repository.buscarRegistro(idbam, idpaciente, data, tipoSae(tipoSae)));
    }

    public List<SaeEnfermagemDto> listarHistorico(Integer idbam, Integer idpaciente) {
        return repository.listarHistorico(idbam, idpaciente).stream()
                .map(this::toDto)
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
                item.setPrescricoesJson(toJson(dto.getPrescricoes(), "[]"));
                item.setAtualizadoPor(safe(usuario.nome()));
                item.setAtualizadoPorMatricula(safe(usuario.matricula()));
                item.persist();
                repository.flush();
                return new ResultadoSalvar(toDto(item), false);
            }
            exigirChecagensPreservadas(item, dto);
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
        item.setPrescricoesJson(toJson(dto.getPrescricoes(), "[]"));
        item.setEvolucoesJson(toJson(dto.getEvolucoes(), "[]"));
        if (criado) {
            item.setCriadoPor(safe(usuario.nome()));
            item.setCriadoPorMatricula(safe(usuario.matricula()));
        }
        item.setAtualizadoPor(safe(usuario.nome()));
        item.setAtualizadoPorMatricula(safe(usuario.matricula()));
        item.persist();
        // Garante que atualizadoEm (PreUpdate) volte ja atualizado para a trava de edicao concorrente.
        repository.flush();

        return new ResultadoSalvar(toDto(item), criado);
    }

    public record ResultadoSalvar(SaeEnfermagemDto sae, boolean criado) { }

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
                continue; // exclusao de item checado e permitida e auditada no frontend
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
            for (String campo : List.of("checado", "checadoPor", "checadoEm", "naoRealizado", "justificativa")) {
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
        return "TEC".equals(cargo) || cargo.contains("TECNICO");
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
        if (item == null) {
            return null;
        }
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
