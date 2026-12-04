package br.com.iv.service;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import br.com.iv.entity.Servidor;
import br.com.iv.repository.ServidorRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;

/**
 * Assinatura ICP-Brasil feita NO SERVIDOR, em nome do profissional autenticado por token:
 * <ul>
 * <li>certificado em nuvem (PSC credenciado no ITI: BirdID, VIDaaS), API OAuth padrao
 * pwd_authorize -> certificate-discovery -> signature (hash em hex, formato RAW/PKCS#1);</li>
 * <li>certificado A1 (PFX) guardado no cadastro do servidor.</li>
 * </ul>
 * A chave privada nunca vai ao navegador. O token da sessao em nuvem fica so em memoria
 * (perde-se num restart: o profissional informa um novo codigo do app).
 *
 * Esquema assinado (igual ao legado ICP_BRASIL_PFX_BANCO, para a verificacao ser uma so):
 * SHA256withRSA sobre os bytes UTF-8 do conteudoHash (hex) do documento.
 */
@ApplicationScoped
public class AssinaturaIcpService {

    private static final Logger LOG = Logger.getLogger(AssinaturaIcpService.class);

    public static final String ALG_PFX_SERVIDOR = "ICP_BRASIL_PFX_SERVIDOR";
    public static final String ALG_NUVEM_PREFIXO = "ICP_BRASIL_NUVEM_";
    private static final String OID_SHA256 = "2.16.840.1.101.3.4.2.1";

    @Inject
    ServidorRepository servidorRepository;

    @ConfigProperty(name = "ghbam.assinatura.nuvem.habilitado", defaultValue = "false")
    boolean nuvemHabilitada;

    @ConfigProperty(name = "ghbam.assinatura.nuvem.sessao-segundos", defaultValue = "43200")
    long sessaoSegundos;

    @ConfigProperty(name = "ghbam.assinatura.nuvem.birdid.url", defaultValue = "https://api.birdid.com.br/v0")
    String birdidUrl;
    @ConfigProperty(name = "ghbam.assinatura.nuvem.birdid.client-id")
    Optional<String> birdidClientId;
    @ConfigProperty(name = "ghbam.assinatura.nuvem.birdid.client-secret")
    Optional<String> birdidClientSecret;

    @ConfigProperty(name = "ghbam.assinatura.nuvem.vidaas.url", defaultValue = "https://certificado.vidaas.com.br/v0")
    String vidaasUrl;
    @ConfigProperty(name = "ghbam.assinatura.nuvem.vidaas.client-id")
    Optional<String> vidaasClientId;
    @ConfigProperty(name = "ghbam.assinatura.nuvem.vidaas.client-secret")
    Optional<String> vidaasClientSecret;

    public record Resultado(String algoritmo, String assinaturaHex, String certificadoBase64, String titular) {
    }

    private record Provedor(String codigo, String nome, String url, String clientId, String clientSecret) {
    }

    private record Sessao(String psc, String token, Instant expira, String alias, String certificadoBase64,
            String titular, Instant validadeCertificado) {
    }

    private final Map<String, Sessao> sessoes = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    // ---------------------------------------------------------------- nuvem: sessao

    private List<Provedor> provedores() {
        if (!nuvemHabilitada) {
            return Collections.emptyList();
        }
        List<Provedor> lista = new ArrayList<>();
        adicionar(lista, "BIRDID", "BirdID (Soluti)", birdidUrl, birdidClientId, birdidClientSecret);
        adicionar(lista, "VIDAAS", "VIDaaS (Valid)", vidaasUrl, vidaasClientId, vidaasClientSecret);
        return lista;
    }

    private void adicionar(List<Provedor> lista, String codigo, String nome, String url, Optional<String> id,
            Optional<String> secret) {
        String cid = id.orElse("").trim();
        String sec = secret.orElse("").trim();
        if (!cid.isEmpty() && !sec.isEmpty() && url != null && !url.isBlank()) {
            lista.add(new Provedor(codigo, nome, url.replaceAll("/+$", ""), cid, sec));
        }
    }

    private Provedor provedor(String codigo) {
        String c = codigo == null ? "" : codigo.trim().toUpperCase();
        return provedores().stream().filter(p -> p.codigo().equals(c)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Provedor de certificado em nuvem nao configurado: " + c));
    }

    private Sessao sessaoAtiva(String matricula) {
        Sessao s = matricula == null ? null : sessoes.get(matricula);
        if (s == null) {
            return null;
        }
        if (Instant.now().isAfter(s.expira())) {
            sessoes.remove(matricula);
            return null;
        }
        return s;
    }

    public Map<String, Object> status(String matricula) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("habilitado", nuvemHabilitada);
        List<Map<String, String>> provs = new ArrayList<>();
        for (Provedor p : provedores()) {
            provs.add(Map.of("codigo", p.codigo(), "nome", p.nome()));
        }
        r.put("provedores", provs);
        Sessao s = sessaoAtiva(matricula);
        r.put("sessaoAtiva", s != null);
        if (s != null) {
            r.put("provedor", s.psc());
            r.put("titular", s.titular());
            r.put("expiraEm", s.expira().toString());
            r.put("certificadoValidoAte", s.validadeCertificado() == null ? null : s.validadeCertificado().toString());
        }
        Servidor servidor = buscarServidor(matricula);
        r.put("possuiCertificadoA1", servidor != null && !vazio(servidor.getCertificadoPfxBase64()));
        return r;
    }

    public Map<String, Object> abrirSessao(String matricula, String psc, String otp) {
        if (!nuvemHabilitada) {
            throw new IllegalStateException("Assinatura com certificado em nuvem esta desligada neste servidor.");
        }
        Provedor p = provedor(psc);
        String codigo = otp == null ? "" : otp.replaceAll("\\s+", "");
        if (!codigo.matches("\\d{4,10}")) {
            throw new IllegalArgumentException("Informe o codigo numerico gerado no app do certificado.");
        }
        Servidor servidor = buscarServidor(matricula);
        String cpf = servidor == null || servidor.getCpf() == null ? "" : servidor.getCpf().replaceAll("\\D", "");
        if (cpf.length() != 11) {
            throw new IllegalStateException("CPF do profissional ausente ou invalido no cadastro de servidores.");
        }

        long lifetime = Math.max(300, Math.min(sessaoSegundos, 7L * 24 * 3600));
        JsonObject corpo = Json.createObjectBuilder()
                .add("client_id", p.clientId())
                .add("client_secret", p.clientSecret())
                .add("username", cpf)
                .add("password", codigo)
                .add("grant_type", "password")
                .add("scope", "signature_session")
                .add("lifetime", lifetime)
                .build();
        HttpResponse<String> resp = enviar(HttpRequest.newBuilder(URI.create(p.url() + "/oauth/pwd_authorize"))
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corpo.toString())));
        if (resp.statusCode() == 400 || resp.statusCode() == 401 || resp.statusCode() == 403) {
            throw new IllegalArgumentException("O provedor recusou o codigo. Gere um novo codigo no app " + p.nome() + " e tente de novo.");
        }
        exigirSucesso(resp, "autorizar a sessao");
        JsonObject auth = lerJson(resp.body());
        String token = auth.getString("access_token", "");
        if (token.isBlank()) {
            throw new IllegalStateException("O provedor nao devolveu o token da sessao.");
        }
        long expiraEm = auth.containsKey("expires_in") && auth.get("expires_in").getValueType() == JsonValue.ValueType.NUMBER
                ? auth.getJsonNumber("expires_in").longValue() : lifetime;
        if (expiraEm <= 0) {
            expiraEm = lifetime;
        }

        HttpResponse<String> certResp = enviar(HttpRequest.newBuilder(URI.create(p.url() + "/oauth/certificate-discovery"))
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").GET());
        exigirSucesso(certResp, "localizar o certificado");
        JsonArray certs = lerJson(certResp.body()).getJsonArray("certificates");
        if (certs == null || certs.isEmpty()) {
            throw new IllegalStateException("Nenhum certificado encontrado na conta " + p.nome() + " deste CPF.");
        }
        Sessao escolhida = null;
        for (JsonValue v : certs) {
            JsonObject c = v.asJsonObject();
            try {
                X509Certificate x = certificadoDePem(c.getString("certificate", ""));
                x.checkValidity();
                escolhida = new Sessao(p.codigo(), token, Instant.now().plusSeconds(Math.min(expiraEm, lifetime)),
                        c.getString("alias", ""), Base64.getEncoder().encodeToString(x.getEncoded()),
                        nomeComum(x), x.getNotAfter().toInstant());
                break;
            } catch (Exception e) {
                // vencido ou ilegivel: tenta o proximo
            }
        }
        if (escolhida == null) {
            throw new IllegalStateException("Os certificados da conta " + p.nome() + " estao vencidos ou ilegiveis.");
        }
        sessoes.put(matricula, escolhida);
        LOG.infof("Sessao de assinatura em nuvem aberta: matricula=%s provedor=%s ate=%s", matricula, p.codigo(), escolhida.expira());
        return status(matricula);
    }

    public void encerrarSessao(String matricula) {
        Sessao s = matricula == null ? null : sessoes.remove(matricula);
        if (s == null) {
            return;
        }
        try {
            Provedor p = provedor(s.psc());
            enviar(HttpRequest.newBuilder(URI.create(p.url() + "/oauth/revoke"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.createObjectBuilder().add("token", s.token()).build().toString())));
        } catch (RuntimeException e) {
            // revogar e cortesia: a sessao ja saiu da memoria
        }
    }

    // ---------------------------------------------------------------- assinar

    /**
     * Assina conteudoHash com o melhor certificado ICP-Brasil do profissional: sessao em nuvem
     * ativa, senao A1 do cadastro. Devolve null quando ele nao tem nenhum.
     * Falha da nuvem com sessao aberta e erro (nao rebaixa calado para outro metodo).
     */
    public Resultado assinar(String matricula, String conteudoHash) {
        if (vazio(matricula) || vazio(conteudoHash)) {
            return null;
        }
        Sessao s = sessaoAtiva(matricula);
        if (s != null) {
            return assinarNuvem(matricula, s, conteudoHash);
        }
        return assinarPfx(matricula, conteudoHash);
    }

    private Resultado assinarNuvem(String matricula, Sessao s, String conteudoHash) {
        Provedor p = provedor(s.psc());
        byte[] digest = sha256(conteudoHash.getBytes(StandardCharsets.UTF_8));
        JsonObject corpo = Json.createObjectBuilder()
                .add("certificate_alias", s.alias())
                .add("hashes", Json.createArrayBuilder().add(Json.createObjectBuilder()
                        .add("id", "1")
                        .add("alias", "Documento clinico")
                        .add("hash", HexFormat.of().formatHex(digest))
                        .add("hash_algorithm", OID_SHA256)
                        .add("signature_format", "RAW")))
                .build();
        HttpResponse<String> resp = enviar(HttpRequest.newBuilder(URI.create(p.url() + "/oauth/signature"))
                .header("Authorization", "Bearer " + s.token())
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corpo.toString())));
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            sessoes.remove(matricula);
            throw new IllegalStateException("A sessao do certificado em nuvem expirou. Informe um novo codigo do app " + p.nome() + ".");
        }
        exigirSucesso(resp, "assinar");
        JsonArray assinaturas = lerJson(resp.body()).getJsonArray("signatures");
        String raw = assinaturas == null || assinaturas.isEmpty() ? "" : assinaturas.getJsonObject(0).getString("raw_signature", "");
        if (raw.isBlank()) {
            throw new IllegalStateException("O provedor " + p.nome() + " nao devolveu a assinatura.");
        }
        String assinaturaHex = HexFormat.of().formatHex(Base64.getDecoder().decode(raw.replaceAll("\\s+", "")));
        if (!verificarComCertificado(assinaturaHex, conteudoHash, s.certificadoBase64())) {
            throw new IllegalStateException("A assinatura devolvida pelo provedor " + p.nome() + " nao confere com o certificado. Documento nao assinado.");
        }
        return new Resultado(ALG_NUVEM_PREFIXO + s.psc(), assinaturaHex, s.certificadoBase64(), s.titular());
    }

    private Resultado assinarPfx(String matricula, String conteudoHash) {
        Servidor servidor = buscarServidor(matricula);
        if (servidor == null || vazio(servidor.getCertificadoPfxBase64())) {
            return null;
        }
        try {
            char[] senha = vazio(servidor.getCertificadoPfxSenha()) ? new char[0] : servidor.getCertificadoPfxSenha().toCharArray();
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(new ByteArrayInputStream(Base64.getDecoder().decode(servidor.getCertificadoPfxBase64().replaceAll("\\s+", ""))), senha);
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!ks.isKeyEntry(alias)) {
                    continue;
                }
                X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
                try {
                    cert.checkValidity();
                } catch (Exception vencido) {
                    LOG.warnf("Certificado A1 vencido no cadastro: matricula=%s", matricula);
                    return null;
                }
                PrivateKey chave = (PrivateKey) ks.getKey(alias, senha);
                Signature sig = Signature.getInstance(algoritmoAssinatura(cert.getPublicKey()));
                sig.initSign(chave);
                sig.update(conteudoHash.getBytes(StandardCharsets.UTF_8));
                return new Resultado(ALG_PFX_SERVIDOR, HexFormat.of().formatHex(sig.sign()),
                        Base64.getEncoder().encodeToString(cert.getEncoded()), nomeComum(cert));
            }
            return null;
        } catch (Exception e) {
            LOG.warnf("Nao foi possivel assinar com o A1 do cadastro (matricula=%s): %s", matricula, e.getClass().getSimpleName());
            return null;
        }
    }

    // ---------------------------------------------------------------- verificar

    /** Verifica com o certificado gravado na propria assinatura (nao depende do cadastro atual). */
    public boolean verificarComCertificado(String assinaturaHex, String conteudoHash, String certificadoBase64) {
        try {
            if (vazio(assinaturaHex) || vazio(conteudoHash) || vazio(certificadoBase64)) {
                return false;
            }
            X509Certificate cert = certificadoDeDer(Base64.getDecoder().decode(certificadoBase64));
            PublicKey chave = cert.getPublicKey();
            byte[] assinatura = HexFormat.of().parseHex(assinaturaHex);
            byte[] dados = conteudoHash.getBytes(StandardCharsets.UTF_8);

            Signature sig = Signature.getInstance(algoritmoAssinatura(chave));
            sig.initVerify(chave);
            sig.update(dados);
            if (sig.verify(assinatura)) {
                return true;
            }
            // Alguns PSCs devolvem RAW sem o DigestInfo: PKCS#1 v1.5 direto sobre o digest.
            if ("RSA".equalsIgnoreCase(chave.getAlgorithm())) {
                Signature semDigestInfo = Signature.getInstance("NONEwithRSA");
                semDigestInfo.initVerify(chave);
                semDigestInfo.update(sha256(dados));
                return semDigestInfo.verify(assinatura);
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, String> dadosCertificado(String certificadoBase64) {
        Map<String, String> r = new LinkedHashMap<>();
        try {
            X509Certificate cert = certificadoDeDer(Base64.getDecoder().decode(certificadoBase64));
            r.put("titular", nomeComum(cert));
            r.put("emissor", cert.getIssuerX500Principal().getName());
            r.put("validoDe", cert.getNotBefore().toInstant().toString());
            r.put("validoAte", cert.getNotAfter().toInstant().toString());
            r.put("serial", cert.getSerialNumber().toString(16));
        } catch (Exception e) {
            // sem dados do certificado
        }
        return r;
    }

    // ---------------------------------------------------------------- utilitarios

    private Servidor buscarServidor(String matricula) {
        return vazio(matricula) ? null : servidorRepository.find("matricula", matricula.trim()).firstResult();
    }

    private HttpResponse<String> enviar(HttpRequest.Builder builder) {
        try {
            return http.send(builder.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Provedor de certificado em nuvem nao respondeu.");
        } catch (Exception e) {
            throw new IllegalStateException("Provedor de certificado em nuvem inacessivel: " + e.getClass().getSimpleName());
        }
    }

    private void exigirSucesso(HttpResponse<String> resp, String etapa) {
        if (resp.statusCode() / 100 != 2) {
            // corpo nao vai para o log nem para a tela: pode ecoar dados da conta
            throw new IllegalStateException("Provedor de certificado em nuvem falhou ao " + etapa + " (HTTP " + resp.statusCode() + ").");
        }
    }

    private JsonObject lerJson(String body) {
        try (var reader = Json.createReader(new StringReader(body == null ? "{}" : body))) {
            return reader.readObject();
        } catch (RuntimeException e) {
            throw new IllegalStateException("Resposta invalida do provedor de certificado em nuvem.");
        }
    }

    private static String algoritmoAssinatura(PublicKey chave) {
        return "EC".equalsIgnoreCase(chave.getAlgorithm()) ? "SHA256withECDSA" : "SHA256withRSA";
    }

    private static byte[] sha256(byte[] dados) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(dados);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static X509Certificate certificadoDePem(String pem) throws Exception {
        // PEM pode vir com quebras reais ou com "\n" literal escapado
        String base64 = pem.replace("\\n", "")
                .replaceAll("-----BEGIN CERTIFICATE-----|-----END CERTIFICATE-----|\\s+", "");
        return certificadoDeDer(Base64.getDecoder().decode(base64));
    }

    private static X509Certificate certificadoDeDer(byte[] der) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    private static String nomeComum(X509Certificate cert) {
        try {
            for (Rdn rdn : new LdapName(cert.getSubjectX500Principal().getName()).getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType())) {
                    return String.valueOf(rdn.getValue());
                }
            }
        } catch (Exception e) {
            // sem CN
        }
        return cert.getSubjectX500Principal().getName();
    }

    private static boolean vazio(String v) {
        return v == null || v.trim().isEmpty();
    }
}
