package br.com.iv.cdss.service;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.cdss.dto.RegistroBeiraLeitoRequest;
import br.com.iv.cdss.entity.RegistroBeiraLeito;
import br.com.iv.entity.SaeEnfermagem;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.EnfermagemLogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Cuidados de enfermagem com horario, hemotransfusao e contencao mecanica.
 * A SAE nao e alterada: as execucoes ficam nesta tabela, uma linha por vez.
 */
@ApplicationScoped
public class RegistroBeiraLeitoService {
    private static final Pattern INTERVALO = Pattern.compile("(\\d{1,2})\\s*/\\s*(\\d{1,2})\\s*h", Pattern.CASE_INSENSITIVE);
    private static final Set<String> HEMOCOMPONENTES = Set.of("CH", "PFC", "CP", "CRIO");
    private static final Set<String> GRUPOS_SANGUINEOS = Set.of("O-", "O+", "A-", "A+", "B-", "B+", "AB-", "AB+");
    private static final List<String> SINAIS = List.of("pa", "fc", "fr", "tax", "spo2");
    static final int HORAS_MAXIMAS_TRANSFUSAO = 4;
    static final int HORAS_REAVALIAR_CONTENCAO = 2;
    static final int HORAS_VALIDADE_CONTENCAO = 24;
    static final int HORAS_VALIDADE_PRESCRICAO = 24;

    @Inject
    PlantaoEnfermagemService plantaoService;

    @Inject
    EntityManager em;

    @Inject
    ObjectMapper mapper;

    @Inject
    EnfermagemLogService logEnfermagem;

    @Transactional
    public Map<String, Object> registrar(RegistroBeiraLeitoRequest request, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        if (request == null || request.getIdbam() == null) {
            throw new IllegalArgumentException("Informe o leito (BAM).");
        }
        Integer idpaciente = plantaoService.internadoNaUnidade(request.getIdbam(), usuario.unidade());
        if (idpaciente == null) {
            throw new IllegalArgumentException("Este BAM nao esta internado na sua unidade.");
        }
        String tipo = codigo(request.getTipo());
        String etapa = codigo(request.getEtapa());
        Map<String, String> dados = limpar(request.getDados());
        String grupo = request.getGrupo() == null ? "" : request.getGrupo().trim();

        grupo = switch (tipo) {
            case "CUIDADO" -> validarCuidado(request.getIdbam(), usuario, etapa, grupo, dados);
            case "TRANSFUSAO" -> validarTransfusao(request.getIdbam(), usuario, etapa, grupo, dados);
            case "CONTENCAO" -> validarContencao(request.getIdbam(), usuario, etapa, grupo, dados);
            default -> throw new IllegalArgumentException("Tipo de registro invalido.");
        };

        RegistroBeiraLeito r = new RegistroBeiraLeito();
        r.setTipo(tipo);
        r.setGrupo(grupo);
        r.setEtapa(etapa);
        r.setUnidade(usuario.unidade().trim());
        r.setIdbam(request.getIdbam());
        r.setIdpaciente(idpaciente);
        r.setDados(json(dados));
        r.setRegistradoPor(usuario.nome());
        r.setRegistradoPorMatricula(usuario.matricula());
        r.persist();
        logEnfermagem.registrar(usuario, "Beira do leito", r.getIdbam(), "", textoLog(tipo, etapa, dados));
        return mapa(r);
    }

    public List<Map<String, Object>> historico(int idbam, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        return RegistroBeiraLeito.<RegistroBeiraLeito>list(
                        "idbam = ?1 and unidade = ?2 order by id desc", idbam, usuario.unidade().trim())
                .stream().map(this::mapa).toList();
    }

    /** Segundo profissional de uma dupla checagem: existe e e diferente de quem registra. */
    public Map<String, Object> conferente(String matricula, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        String informada = matricula == null ? "" : matricula.trim();
        if (informada.isEmpty() || informada.equalsIgnoreCase(usuario.matricula().trim())) {
            throw new IllegalArgumentException("A dupla checagem exige a matricula de outro profissional.");
        }
        List<?> nomes = em.createQuery(
                        "select s.nome from Servidor s where s.matricula = :m and coalesce(s.ativo, true) = true")
                .setParameter("m", informada)
                .setMaxResults(1)
                .getResultList();
        if (nomes.isEmpty()) {
            throw new IllegalArgumentException("Matricula do segundo conferente nao encontrada.");
        }
        return Map.of("matricula", informada, "nome", String.valueOf(nomes.get(0)));
    }

    /** Pendencias de beira de leito por BAM, para o painel do plantao. */
    public Map<Integer, Map<String, Object>> pendenciasPorBam(List<Integer> bams, String unidade) {
        Map<Integer, Map<String, Object>> porBam = new HashMap<>();
        if (bams == null || bams.isEmpty()) return porBam;
        LocalDateTime agora = LocalDateTime.now();
        Map<Integer, List<RegistroBeiraLeito>> registros = new HashMap<>();
        for (RegistroBeiraLeito r : RegistroBeiraLeito.<RegistroBeiraLeito>list("idbam in ?1 order by id", bams)) {
            registros.computeIfAbsent(r.getIdbam(), k -> new ArrayList<>()).add(r);
        }
        Map<Integer, List<SaeEnfermagem>> saes = saesVigentes(bams, unidade);
        for (Integer bam : bams) {
            List<RegistroBeiraLeito> doLeito = registros.getOrDefault(bam, List.of());
            Map<String, Object> m = new LinkedHashMap<>();
            List<SaeEnfermagem> vigentes = saes.getOrDefault(bam, List.of());
            boolean vencida = vigentes.stream().anyMatch(sae -> sae.getCriadoEm() != null
                    && sae.getCriadoEm().plusHours(HORAS_VALIDADE_PRESCRICAO).isBefore(agora));
            m.put("prescricaoVencida", vencida);
            m.put("cuidados", vigentes.stream().flatMap(sae -> cuidados(sae, doLeito, agora).stream()).toList());
            m.put("transfusoes", abertas(doLeito, "TRANSFUSAO").stream().map(g -> resumoTransfusao(g, agora)).toList());
            m.put("contencoes", abertas(doLeito, "CONTENCAO").stream().map(g -> resumoContencao(g, agora)).toList());
            porBam.put(bam, m);
        }
        return porBam;
    }

    /** Pacientes internados por setor e grau Fugulin da ultima avaliacao. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dimensionamento(AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        List<Object[]> linhas = em.createNativeQuery(
                        "select distinct on (n.nbam) n.nbam, s.setor from novointernado n "
                                + "left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso "
                                + "where n.unidade = :unidade and coalesce(n.alta, false) = false order by n.nbam")
                .setParameter("unidade", usuario.unidade().trim())
                .getResultList();
        Map<String, String> graus = new HashMap<>();
        if (!linhas.isEmpty()) {
            List<String> bams = linhas.stream().map(l -> String.valueOf(((Number) l[0]).intValue())).toList();
            List<Object[]> escalas = em.createQuery(
                            "select e.bam, e.fugulinGrau from escaladeenfermagem e where e.bam in :bams"
                                    + " and e.fugulinGrau is not null and e.fugulinGrau <> '' order by e.data desc, e.id desc",
                            Object[].class)
                    .setParameter("bams", bams)
                    .getResultList();
            escalas.forEach(e -> graus.putIfAbsent((String) e[0], (String) e[1]));
        }
        Map<String, Map<String, Integer>> setores = new LinkedHashMap<>();
        for (Object[] l : linhas) {
            String setor = l[1] == null ? "Sem setor" : String.valueOf(l[1]);
            String grau = graus.getOrDefault(String.valueOf(((Number) l[0]).intValue()), "SEM_CLASSIFICACAO");
            setores.computeIfAbsent(setor, k -> new LinkedHashMap<>()).merge(grau, 1, Integer::sum);
        }
        return Map.of("setores", setores.entrySet().stream()
                .map(e -> Map.of("setor", e.getKey(), "graus", e.getValue())).toList());
    }

    // ---- validacao ----

    private String validarCuidado(int idbam, AuthenticatedUser usuario, String etapa, String grupo,
            Map<String, String> dados) {
        if (!"FEITO".equals(etapa) && !"NAO_REALIZADO".equals(etapa)) {
            throw new IllegalArgumentException("Etapa invalida para cuidado.");
        }
        if ("NAO_REALIZADO".equals(etapa)) {
            exigir(dados, "justificativa", "Informe por que o cuidado nao foi realizado.");
        }
        JsonNode item = saesVigentes(List.of(idbam), usuario.unidade()).getOrDefault(idbam, List.of()).stream()
                .map(sae -> itemDaSae(sae, grupo)).filter(Objects::nonNull).findFirst().orElse(null);
        if (item == null) {
            throw new IllegalArgumentException("Cuidado nao encontrado na prescricao de enfermagem vigente.");
        }
        dados.put("descricao", item.path("descricao").asText(""));
        return grupo;
    }

    private String validarTransfusao(int idbam, AuthenticatedUser usuario, String etapa, String grupo,
            Map<String, String> dados) {
        if ("INICIO".equals(etapa)) {
            exigirNaoTecnico(usuario, "A instalacao de hemocomponente e registrada pelo enfermeiro ou medico.");
            String componente = codigo(dados.get("hemocomponente"));
            if (!HEMOCOMPONENTES.contains(componente)) {
                throw new IllegalArgumentException("Hemocomponente invalido.");
            }
            exigir(dados, "bolsa", "Informe o numero da bolsa.");
            String bolsa = codigo(dados.get("aboBolsa"));
            String paciente = codigo(dados.get("aboPaciente"));
            if (!GRUPOS_SANGUINEOS.contains(bolsa) || !GRUPOS_SANGUINEOS.contains(paciente)) {
                throw new IllegalArgumentException("Informe ABO/Rh da bolsa e do paciente.");
            }
            String incompativel = incompatibilidade(componente, bolsa, paciente);
            if (incompativel != null) {
                throw new IllegalArgumentException(incompativel);
            }
            if ("CH".equals(componente) && paciente.endsWith("-") && bolsa.endsWith("+")) {
                exigir(dados, "justificativa", "Bolsa Rh positivo para paciente Rh negativo exige justificativa medica.");
            }
            try {
                if (LocalDate.parse(dados.getOrDefault("validade", "")).isBefore(LocalDate.now())) {
                    throw new IllegalArgumentException("Bolsa vencida: nao instale.");
                }
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Informe a validade da bolsa.");
            }
            exigirSinais(dados);
            Map<String, Object> segundo = conferente(dados.get("conferente"), usuario);
            dados.put("conferenteNome", String.valueOf(segundo.get("nome")));
            return UUID.randomUUID().toString();
        }
        if (!Set.of("QUINZE_MIN", "SINAIS", "TERMINO", "REACAO").contains(etapa)) {
            throw new IllegalArgumentException("Etapa invalida para transfusao.");
        }
        List<RegistroBeiraLeito> etapas = doGrupo(idbam, usuario, "TRANSFUSAO", grupo);
        // Reacao tardia pode ser registrada depois do termino.
        if (encerrado(etapas) && !"REACAO".equals(etapa)) {
            throw new IllegalArgumentException("Esta transfusao ja foi encerrada.");
        }
        if ("REACAO".equals(etapa)) {
            exigir(dados, "descricao", "Descreva a reacao transfusional.");
        } else {
            exigirSinais(dados);
        }
        return grupo;
    }

    private String validarContencao(int idbam, AuthenticatedUser usuario, String etapa, String grupo,
            Map<String, String> dados) {
        if ("INICIO".equals(etapa)) {
            exigirNaoTecnico(usuario, "O inicio da contencao e registrado pelo enfermeiro ou medico.");
            exigir(dados, "motivo", "Informe o motivo da contencao.");
            exigir(dados, "local", "Informe os membros ou regioes contidos.");
            exigir(dados, "prescritor", "Informe o medico que prescreveu a contencao.");
            return UUID.randomUUID().toString();
        }
        if (!"REAVALIACAO".equals(etapa) && !"RETIRADA".equals(etapa)) {
            throw new IllegalArgumentException("Etapa invalida para contencao.");
        }
        if (encerrado(doGrupo(idbam, usuario, "CONTENCAO", grupo))) {
            throw new IllegalArgumentException("Esta contencao ja foi retirada.");
        }
        if ("REAVALIACAO".equals(etapa)) {
            exigir(dados, "avaliacao", "Registre circulacao, pele e necessidade de manter.");
        }
        return grupo;
    }

    private List<RegistroBeiraLeito> doGrupo(int idbam, AuthenticatedUser usuario, String tipo, String grupo) {
        List<RegistroBeiraLeito> etapas = RegistroBeiraLeito.list(
                "grupo = ?1 and tipo = ?2 and idbam = ?3 and unidade = ?4 order by id",
                grupo, tipo, idbam, usuario.unidade().trim());
        if (etapas.isEmpty()) {
            throw new IllegalArgumentException("Registro nao encontrado neste leito.");
        }
        return etapas;
    }

    private static void exigirNaoTecnico(AuthenticatedUser usuario, String mensagem) {
        String cargo = Normalizer.normalize(usuario.cargo() == null ? "" : usuario.cargo(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").trim().toUpperCase(Locale.ROOT);
        if ("TEC".equals(cargo) || cargo.contains("TECNICO") || cargo.contains("AUXILIAR")) {
            throw new IllegalArgumentException(mensagem);
        }
    }

    /** Compatibilidade ABO; null quando compativel. Plaquetas e crio nao sao bloqueados. */
    static String incompatibilidade(String componente, String bolsa, String paciente) {
        String doador = bolsa.substring(0, bolsa.length() - 1);
        String receptor = paciente.substring(0, paciente.length() - 1);
        boolean compativel = switch (componente) {
            case "CH" -> "O".equals(doador) || doador.equals(receptor) || "AB".equals(receptor);
            case "PFC" -> "AB".equals(doador) || doador.equals(receptor) || "O".equals(receptor);
            default -> true;
        };
        return compativel ? null : "ABO incompativel (bolsa " + bolsa + ", paciente " + paciente + "): nao instale.";
    }

    private static void exigirSinais(Map<String, String> dados) {
        for (String sinal : SINAIS) {
            exigir(dados, sinal, "Registre os sinais vitais completos (PA, FC, FR, temperatura e SpO2).");
        }
    }

    private static void exigir(Map<String, String> dados, String chave, String mensagem) {
        if (!dados.containsKey(chave)) {
            throw new IllegalArgumentException(mensagem);
        }
    }

    private static Map<String, String> limpar(Map<String, String> entrada) {
        Map<String, String> saida = new LinkedHashMap<>();
        if (entrada == null) return saida;
        if (entrada.size() > 20) {
            throw new IllegalArgumentException("Registro com campos demais.");
        }
        entrada.forEach((k, v) -> {
            if (v == null || v.isBlank()) return;
            if (v.length() > 500) {
                throw new IllegalArgumentException("O campo " + k + " excede 500 caracteres.");
            }
            saida.put(k, v.trim());
        });
        return saida;
    }

    // ---- cuidados e pendencias ----

    private Map<Integer, List<SaeEnfermagem>> saesVigentes(List<Integer> bams, String unidade) {
        Map<Integer, List<SaeEnfermagem>> porBam = new HashMap<>();
        em.createQuery("from SaeEnfermagem s where s.idbam in :bams and s.unidade = :unidade"
                        + " order by s.data desc, s.versao desc, s.id desc",
                        SaeEnfermagem.class)
                .setParameter("bams", bams)
                .setParameter("unidade", unidade.trim())
                .getResultList()
                .forEach(s -> porBam.computeIfAbsent(s.getIdbam(), k -> new ArrayList<>()).add(s));
        porBam.replaceAll((bam, saes) -> vigentes(saes));
        return porBam;
    }

    /**
     * Prescricao que vale agora, a partir das SAEs da mais nova para a mais antiga: as do dia mais
     * recente que tenha prescricao, uma por tipo (geral, pediatrica, CTI). Um rascunho ainda sem
     * prescricao nao apaga do plantao os cuidados da SAE anterior.
     */
    static List<SaeEnfermagem> vigentes(List<SaeEnfermagem> maisNovasPrimeiro) {
        Map<String, SaeEnfermagem> porTipo = new LinkedHashMap<>();
        LocalDate dia = null;
        for (SaeEnfermagem s : maisNovasPrimeiro) {
            String prescricoes = s.getPrescricoesJson() == null ? "" : s.getPrescricoesJson().trim();
            if (prescricoes.isEmpty() || "[]".equals(prescricoes)) continue;
            if (dia == null) dia = s.getData();
            if (!Objects.equals(dia, s.getData())) break;
            porTipo.putIfAbsent(s.getTipoSae(), s);
        }
        return List.copyOf(porTipo.values());
    }

    static String textoLog(String tipo, String etapa, Map<String, String> dados) {
        if ("CUIDADO".equals(tipo)) {
            String cuidado = "\"" + dados.getOrDefault("descricao", "") + "\"";
            return "FEITO".equals(etapa) ? "registrou como realizado o cuidado " + cuidado
                    : "registrou como NÃO REALIZADO o cuidado " + cuidado + ", justificativa: \""
                            + dados.getOrDefault("justificativa", "") + "\"";
        }
        List<String> detalhes = new ArrayList<>();
        dados.forEach((campo, valor) -> detalhes.add(campo + " " + valor));
        return ("TRANSFUSAO".equals(tipo) ? "registrou hemotransfusão" : "registrou contenção mecânica")
                + ", etapa " + etapa + (detalhes.isEmpty() ? "" : ": " + String.join("; ", detalhes));
    }

    private JsonNode itensDaSae(SaeEnfermagem sae) {
        try {
            String texto = sae.getPrescricoesJson();
            return mapper.readTree(texto == null || texto.isBlank() ? "[]" : texto);
        } catch (JsonProcessingException e) {
            return mapper.createArrayNode();
        }
    }

    private JsonNode itemDaSae(SaeEnfermagem sae, String uuid) {
        for (JsonNode item : itensDaSae(sae)) {
            if (!uuid.isEmpty() && uuid.equals(item.path("uuid").asText(""))) return item;
        }
        return null;
    }

    private List<Map<String, Object>> cuidados(SaeEnfermagem sae, List<RegistroBeiraLeito> doLeito,
            LocalDateTime agora) {
        List<Map<String, Object>> lista = new ArrayList<>();
        for (JsonNode item : itensDaSae(sae)) {
            Integer horas = intervaloHoras(item.path("frequencia").asText(""));
            String uuid = item.path("uuid").asText("");
            if (horas == null || uuid.isEmpty()) continue;
            // Item trazido da SAE anterior: o horario continua contando da ultima execucao dela.
            String origem = item.path("origemUuid").asText("");
            LocalDateTime ultima = horario(item, "checadoEm");
            LocalDateTime herdada = horario(item, "ultimaExecucaoEm");
            if (herdada != null && !herdada.isAfter(agora) && (ultima == null || herdada.isAfter(ultima))) {
                ultima = herdada;
            }
            for (RegistroBeiraLeito r : doLeito) {
                if ("CUIDADO".equals(r.getTipo())
                        && (uuid.equals(r.getGrupo()) || (!origem.isEmpty() && origem.equals(r.getGrupo())))
                        && (ultima == null || r.getRegistradoEm().isAfter(ultima))) {
                    ultima = r.getRegistradoEm();
                }
            }
            LocalDateTime base = ultima != null ? ultima : sae.getCriadoEm();
            if (base == null) continue;
            LocalDateTime previsto = base.plusHours(horas);
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("item", uuid);
            c.put("descricao", item.path("descricao").asText(""));
            c.put("frequencia", item.path("frequencia").asText(""));
            c.put("ultima", ultima);
            c.put("previsto", previsto);
            c.put("atrasado", previsto.isBefore(agora));
            lista.add(c);
        }
        return lista;
    }

    private static LocalDateTime horario(JsonNode item, String campo) {
        String em = item.path(campo).asText("");
        if (em.isBlank()) return null;
        try {
            return LocalDateTime.ofInstant(Instant.parse(em), ZoneId.systemDefault());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** "2/2h" = 2, "Diario" = 24. Plantao, Continuo e SOS nao tem horario. */
    static Integer intervaloHoras(String frequencia) {
        String f = frequencia == null ? "" : frequencia.trim();
        Matcher m = INTERVALO.matcher(f);
        if (m.find()) {
            int horas = Integer.parseInt(m.group(1));
            return horas > 0 ? horas : null;
        }
        return f.toLowerCase(Locale.ROOT).startsWith("di") ? 24 : null;
    }

    private static boolean encerrado(List<RegistroBeiraLeito> etapas) {
        return etapas.stream().anyMatch(r -> "TERMINO".equals(r.getEtapa()) || "RETIRADA".equals(r.getEtapa())
                || ("REACAO".equals(r.getEtapa()) && r.getDados() != null
                        && r.getDados().contains("\"interrompida\":\"sim\"")));
    }

    static List<List<RegistroBeiraLeito>> abertas(List<RegistroBeiraLeito> emOrdem, String tipo) {
        Map<String, List<RegistroBeiraLeito>> grupos = new LinkedHashMap<>();
        emOrdem.stream().filter(r -> tipo.equals(r.getTipo()))
                .forEach(r -> grupos.computeIfAbsent(r.getGrupo(), k -> new ArrayList<>()).add(r));
        return grupos.values().stream().filter(g -> !encerrado(g)).toList();
    }

    private Map<String, Object> resumoTransfusao(List<RegistroBeiraLeito> etapas, LocalDateTime agora) {
        RegistroBeiraLeito inicio = etapas.get(0);
        JsonNode dados = ler(inicio.getDados());
        List<String> alertas = new ArrayList<>();
        long minutos = Duration.between(inicio.getRegistradoEm(), agora).toMinutes();
        if (minutos >= 15 && etapas.stream().noneMatch(r -> "QUINZE_MIN".equals(r.getEtapa()))) {
            alertas.add("Sinais de 15 minutos pendentes");
        }
        if (minutos >= HORAS_MAXIMAS_TRANSFUSAO * 60L) {
            alertas.add("Passou de " + HORAS_MAXIMAS_TRANSFUSAO + " horas");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("grupo", inicio.getGrupo());
        m.put("hemocomponente", dados.path("hemocomponente").asText(""));
        m.put("bolsa", dados.path("bolsa").asText(""));
        m.put("inicio", inicio.getRegistradoEm());
        m.put("alertas", alertas);
        return m;
    }

    private Map<String, Object> resumoContencao(List<RegistroBeiraLeito> etapas, LocalDateTime agora) {
        RegistroBeiraLeito inicio = etapas.get(0);
        JsonNode dados = ler(inicio.getDados());
        LocalDateTime ultima = etapas.get(etapas.size() - 1).getRegistradoEm();
        List<String> alertas = new ArrayList<>();
        if (ultima.plusHours(HORAS_REAVALIAR_CONTENCAO).isBefore(agora)) {
            alertas.add("Reavaliacao atrasada");
        }
        if (inicio.getRegistradoEm().plusHours(HORAS_VALIDADE_CONTENCAO).isBefore(agora)) {
            alertas.add("Prescricao com mais de 24h");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("grupo", inicio.getGrupo());
        m.put("local", dados.path("local").asText(""));
        m.put("inicio", inicio.getRegistradoEm());
        m.put("ultima", ultima);
        m.put("alertas", alertas);
        return m;
    }

    private JsonNode ler(String texto) {
        try {
            return mapper.readTree(texto == null ? "{}" : texto);
        } catch (JsonProcessingException e) {
            return mapper.createObjectNode();
        }
    }

    private String json(Map<String, String> dados) {
        try {
            return mapper.writeValueAsString(dados);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Nao foi possivel gravar o registro.");
        }
    }

    private Map<String, Object> mapa(RegistroBeiraLeito r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("tipo", r.getTipo());
        m.put("grupo", r.getGrupo());
        m.put("etapa", r.getEtapa());
        m.put("dados", ler(r.getDados()));
        m.put("registradoPor", r.getRegistradoPor());
        m.put("registradoEm", r.getRegistradoEm());
        return m;
    }

    private static String codigo(String valor) {
        return valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
    }
}
