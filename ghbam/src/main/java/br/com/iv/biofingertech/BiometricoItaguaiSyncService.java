package br.com.iv.biofingertech;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.entity.Servidor;
import br.com.iv.repository.ServidorRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Preenche biometria/fir dos servidores a partir do biometrico da Prefeitura de Itaguai
 * (GET /funcionarios/cpf/{cpf}, campo funcionario.id_biometrico). Regras:
 * - so Itaguai (a rotina e recusada em qualquer outro municipio);
 * - so quem NAO tem biometria nem fir no GHBAM: cadastro existente nunca e sobrescrito;
 * - retorno vazio/erro da API nao altera nada. Token vem de configuracao, nunca do codigo.
 */
@ApplicationScoped
public class BiometricoItaguaiSyncService {

    public static final String MUNICIPIO_ITAGUAI = "330200";
    private static final Logger LOG = Logger.getLogger(BiometricoItaguaiSyncService.class);

    @ConfigProperty(name = "ghbam.biometrico.itaguai.url", defaultValue = "https://biometrico.itaguai.rj.gov.br/api/v1")
    String baseUrl;

    // Opcional: vazio/ausente = recurso desligado (a aplicacao sobe normalmente sem o token).
    @ConfigProperty(name = "ghbam.biometrico.itaguai.token")
    java.util.Optional<String> tokenConfig;

    private String token() {
        return tokenConfig.map(String::trim).orElse("");
    }

    @Inject
    ServidorRepository servidorRepository;

    @Inject
    ObjectMapper mapper;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public boolean configurado() {
        return !token().isEmpty();
    }

    /**
     * @param cpfUnico  se informado, sincroniza so o servidor com esse CPF
     * @param simular   true = consulta a API mas nao grava
     * @param limite    maximo de servidores consultados na chamada
     */
    public Map<String, Object> sincronizar(String cpfUnico, boolean simular, int limite) {
        String filtro = somenteDigitos(cpfUnico);
        List<Servidor> candidatos = servidorRepository.listarSemBiometriaComCpf();
        int atualizados = 0, semBiometria = 0, naoEncontrados = 0, erros = 0, consultados = 0, ignoradosCpf = 0;
        List<String> matriculasAtualizadas = new ArrayList<>();
        List<String> matriculasComErro = new ArrayList<>();

        for (Servidor s : candidatos) {
            String cpf = somenteDigitos(s.getCpf());
            if (cpf.length() != 11) { ignoradosCpf++; continue; }
            if (!filtro.isEmpty() && !filtro.equals(cpf)) continue;
            if (consultados >= limite) break;
            consultados++;
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/funcionarios/cpf/" + cpf))
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + token())
                        .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 404) { naoEncontrados++; continue; }
                if (r.statusCode() != 200) {
                    erros++; matriculasComErro.add(s.getMatricula());
                    LOG.warnf("Biometrico Itaguai: HTTP %d para a matricula %s", r.statusCode(), s.getMatricula());
                    continue;
                }
                JsonNode idBio = mapper.readTree(r.body()).path("funcionario").path("id_biometrico");
                String template = idBio.isTextual() ? idBio.asText().trim() : "";
                if (template.isEmpty()) { semBiometria++; continue; }
                if (simular) { atualizados++; matriculasAtualizadas.add(s.getMatricula()); continue; }
                if (servidorRepository.salvarBiometriaSeAusente(s.getIdservidor(), template) > 0) {
                    atualizados++; matriculasAtualizadas.add(s.getMatricula());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                erros++; matriculasComErro.add(s.getMatricula());
                break;
            } catch (Exception e) {
                erros++; matriculasComErro.add(s.getMatricula());
                LOG.warnf("Biometrico Itaguai: falha na matricula %s (%s)", s.getMatricula(), e.getClass().getSimpleName());
            }
        }
        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("simulacao", simular);
        resumo.put("servidoresSemBiometriaComCpf", candidatos.size());
        resumo.put("consultados", consultados);
        resumo.put("atualizados", atualizados);
        resumo.put("apiSemBiometria", semBiometria);
        resumo.put("naoEncontradosNaApi", naoEncontrados);
        resumo.put("cpfInvalidoIgnorados", ignoradosCpf);
        resumo.put("erros", erros);
        resumo.put("matriculasAtualizadas", matriculasAtualizadas);
        resumo.put("matriculasComErro", matriculasComErro);
        return resumo;
    }

    // ---- Gatilhos automaticos (cadastro, alteracao e login). Nunca lancam excecao nem travam o fluxo. ----

    private static final Duration INTERVALO_LOGIN = Duration.ofHours(6);
    private final Map<String, java.time.Instant> ultimaBuscaLogin = new java.util.concurrent.ConcurrentHashMap<>();

    @Inject
    br.com.iv.plataforma.municipio.MunicipioRoteamento municipios;

    private boolean ehItaguai() {
        try {
            return MUNICIPIO_ITAGUAI.equals(municipios.atual());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean semBiometria(Servidor s) {
        return (s.getBiometria() == null || s.getBiometria().isBlank()) && (s.getFir() == null || s.getFir().isBlank());
    }

    /**
     * id_biometrico do CPF. "" = a API respondeu e nao ha biometria (404 ou vazio);
     * null = nao foi possivel consultar (erro, timeout, token invalido): pode tentar de novo.
     */
    private String buscarTemplate(String cpf, int segundos) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/funcionarios/cpf/" + cpf))
                    .timeout(Duration.ofSeconds(segundos))
                    .header("Authorization", "Bearer " + token())
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 404) return "";
            if (r.statusCode() != 200) {
                LOG.warnf("Biometrico Itaguai: a API respondeu HTTP %d", r.statusCode());
                return null;
            }
            JsonNode idBio = mapper.readTree(r.body()).path("funcionario").path("id_biometrico");
            return idBio.isTextual() ? idBio.asText().trim() : "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            LOG.warnf("Biometrico Itaguai: consulta falhou (%s)", e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Cadastro novo / alteracao: se o servidor (ainda gerenciado, antes do persist) esta sem biometria,
     * busca pelo CPF e preenche biometria/fir na propria entidade. Limpa o modelo SourceAFIS antigo.
     * Retorna true se preencheu. Limite curto (4 s): falha da API nunca impede salvar o cadastro.
     */
    public boolean preencherSeAusente(Servidor s) {
        if (s == null || !configurado() || !semBiometria(s) || !ehItaguai()) return false;
        String cpf = somenteDigitos(s.getCpf());
        if (cpf.length() != 11) return false;
        String template = buscarTemplate(cpf, 4);
        if (template == null || template.isEmpty()) return false;
        s.setBiometria(template);
        s.setFir(template);
        s.setBiometriaSourceafis(null);
        LOG.infof("Biometrico Itaguai: biometria preenchida no cadastro da matricula %s", s.getMatricula());
        return true;
    }

    /**
     * Login: em thread propria e sem esperar (nao atrasa a entrada). So se o servidor estiver sem
     * biometria e com CPF; no maximo uma consulta a cada 6 h por matricula quando a API respondeu
     * (falha de comunicacao nao conta, para tentar no proximo login).
     */
    public void buscarNoLogin(String matricula) {
        try {
            if (matricula == null || matricula.isBlank()) return;
            if (!configurado()) { LOG.infof("Biometrico Itaguai (login %s): ignorado, token nao configurado", matricula); return; }
            if (!ehItaguai()) return;
            java.time.Instant ultima = ultimaBuscaLogin.get(matricula);
            if (ultima != null && Duration.between(ultima, java.time.Instant.now()).compareTo(INTERVALO_LOGIN) < 0) {
                LOG.infof("Biometrico Itaguai (login %s): ignorado, consultado ha menos de 6 h", matricula);
                return;
            }
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            Thread t = new Thread(() -> {
                Thread.currentThread().setContextClassLoader(cl);
                try {
                    municipios.executarEm(MUNICIPIO_ITAGUAI, () -> buscarNoLoginAgora(matricula));
                } catch (RuntimeException e) {
                    LOG.warnf("Biometrico Itaguai (login %s): falhou (%s)", matricula, e.getClass().getSimpleName());
                }
            }, "biometrico-itaguai-login");
            t.setDaemon(true);
            t.start();
        } catch (RuntimeException e) {
            LOG.warnf("Biometrico Itaguai (login %s): gatilho ignorado (%s)", matricula, e.getClass().getSimpleName());
        }
    }

    private void buscarNoLoginAgora(String matricula) {
        Servidor s = io.quarkus.narayana.jta.QuarkusTransaction.requiringNew()
                .call(() -> servidorRepository.find("matricula", matricula).firstResult());
        if (s == null) { LOG.infof("Biometrico Itaguai (login %s): servidor nao encontrado", matricula); return; }
        if (!semBiometria(s)) return; // ja tem biometria: nada a fazer (caso comum, sem log)
        String cpf = somenteDigitos(s.getCpf());
        if (cpf.length() != 11) { LOG.infof("Biometrico Itaguai (login %s): sem CPF valido no cadastro, nao busca", matricula); return; }
        String template = buscarTemplate(cpf, 10);
        if (template == null) return; // erro de comunicacao: tenta de novo no proximo login
        if (template.isEmpty()) {
            // So quem nao tem biometria na API entra no intervalo de 6 h (evita consulta a cada login).
            ultimaBuscaLogin.put(matricula, java.time.Instant.now());
            LOG.infof("Biometrico Itaguai (login %s): sem biometria na API", matricula);
            return;
        }
        ultimaBuscaLogin.remove(matricula); // achou: se o cadastro ficar sem biometria de novo, busca no proximo login
        int gravou = servidorRepository.salvarBiometriaSeAusente(s.getIdservidor(), template);
        LOG.infof("Biometrico Itaguai (login %s): %s", matricula, gravou > 0 ? "biometria preenchida" : "nao gravou (ja havia biometria)");
    }

    private static String somenteDigitos(String v) {
        return v == null ? "" : v.replaceAll("\\D", "");
    }
}
