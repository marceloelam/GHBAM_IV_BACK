package br.com.iv.service;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;

import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1Set;
import org.bouncycastle.asn1.ASN1TaggedObject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;

/**
 * Assinatura eletronica AVANCADA gov.br (API do ITI), feita no servidor em nome do profissional
 * autenticado por token. Nao e ICP-Brasil qualificada (Lei 14.063/2020, art. 14): nao serve para
 * receita de controle especial nem atestado (art. 13) — quem chama decide o tipo de documento.
 *
 * Fluxo OAuth com redirecionamento: autorizar (URL do gov.br com state) -> o gov.br devolve
 * ?code&state na rota do front /assinatura-govbr/retorno -> retorno troca o code pelo token
 * e busca o certificado -> assinar envia o SHA-256 do conteudoHash e recebe PKCS#7 destacado.
 * Token e state ficam so em memoria. Endpoints configuraveis: conferir no manual do ITI.
 */
@ApplicationScoped
public class AssinaturaGovBrService {

    private static final Logger LOG = Logger.getLogger(AssinaturaGovBrService.class);

    public static final String ALGORITMO = "GOVBR_AVANCADA_PKCS7";
    public static final String CODIGO = "GOVBR";

    @ConfigProperty(name = "ghbam.assinatura.govbr.habilitado", defaultValue = "false")
    boolean habilitado;
    @ConfigProperty(name = "ghbam.assinatura.govbr.oauth-url", defaultValue = "https://cas.staging.iti.br/oauth2.0")
    String oauthUrl;
    @ConfigProperty(name = "ghbam.assinatura.govbr.api-url", defaultValue = "https://assinatura-api.staging.iti.br/externo/v2")
    String apiUrl;
    @ConfigProperty(name = "ghbam.assinatura.govbr.escopo", defaultValue = "sign")
    String escopo;
    @ConfigProperty(name = "ghbam.assinatura.govbr.redirect-uri")
    Optional<String> redirectUri;
    @ConfigProperty(name = "ghbam.assinatura.govbr.client-id")
    Optional<String> clientId;
    @ConfigProperty(name = "ghbam.assinatura.govbr.client-secret")
    Optional<String> clientSecret;

    private record Pendente(String matricula, Instant expira) {
    }

    private record Sessao(String token, Instant expira, String certificadoBase64, String titular) {
    }

    public record Resultado(String algoritmo, String assinaturaHex, String certificadoBase64, String titular) {
    }

    private final Map<String, Pendente> pendentes = new ConcurrentHashMap<>();
    private final Map<String, Sessao> sessoes = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** Ligado E com credenciais e endereco de retorno: so assim aparece para o profissional. */
    public boolean disponivel() {
        return habilitado && !texto(clientId).isEmpty() && !texto(clientSecret).isEmpty() && !texto(redirectUri).isEmpty();
    }

    public Map<String, Object> sessao(String matricula) {
        Sessao s = sessaoAtiva(matricula);
        if (s == null) {
            return null;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("provedor", CODIGO);
        r.put("titular", s.titular());
        r.put("expiraEm", s.expira().toString());
        return r;
    }

    /** URL do gov.br para o navegador abrir; o state amarra o retorno a este profissional. */
    public String urlAutorizacao(String matricula) {
        exigirDisponivel();
        limparPendentes();
        byte[] b = new byte[24];
        random.nextBytes(b);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        pendentes.put(state, new Pendente(matricula, Instant.now().plusSeconds(600)));
        return base(oauthUrl) + "/authorize?response_type=code"
                + "&client_id=" + enc(texto(clientId))
                + "&scope=" + enc(escopo == null || escopo.isBlank() ? "sign" : escopo.trim())
                + "&redirect_uri=" + enc(texto(redirectUri))
                + "&state=" + enc(state);
    }

    public Map<String, Object> concluirAutorizacao(String matricula, String code, String state) {
        exigirDisponivel();
        Pendente p = state == null ? null : pendentes.remove(state);
        if (p == null || Instant.now().isAfter(p.expira()) || !p.matricula().equals(matricula)) {
            throw new IllegalArgumentException("Autorizacao gov.br expirada ou de outra sessao. Tente assinar de novo.");
        }
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("O gov.br nao devolveu a autorizacao.");
        }
        String form = "grant_type=authorization_code"
                + "&code=" + enc(code.trim())
                + "&client_id=" + enc(texto(clientId))
                + "&client_secret=" + enc(texto(clientSecret))
                + "&redirect_uri=" + enc(texto(redirectUri));
        HttpResponse<String> resp = enviarTexto(HttpRequest.newBuilder(URI.create(base(oauthUrl) + "/token"))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        if (resp.statusCode() / 100 != 2) {
            throw new IllegalStateException("O gov.br recusou a autorizacao (HTTP " + resp.statusCode() + "). Tente de novo.");
        }
        JsonObject auth = lerJson(resp.body());
        String token = auth.getString("access_token", "");
        if (token.isBlank()) {
            throw new IllegalStateException("O gov.br nao devolveu o token de assinatura.");
        }
        long expiraEm = auth.containsKey("expires_in") && auth.get("expires_in").getValueType() == JsonValue.ValueType.NUMBER
                ? auth.getJsonNumber("expires_in").longValue() : 600;

        HttpResponse<String> certResp = enviarTexto(HttpRequest.newBuilder(URI.create(base(apiUrl) + "/certificadoPublico"))
                .header("Authorization", "Bearer " + token).GET());
        if (certResp.statusCode() / 100 != 2) {
            throw new IllegalStateException("Nao foi possivel obter o certificado gov.br (HTTP " + certResp.statusCode() + ").");
        }
        try {
            X509Certificate cert = certificadoDePem(certResp.body());
            sessoes.put(matricula, new Sessao(token, Instant.now().plusSeconds(Math.max(60, expiraEm)),
                    Base64.getEncoder().encodeToString(cert.getEncoded()), nomeComum(cert)));
        } catch (Exception e) {
            throw new IllegalStateException("Certificado gov.br ilegivel.");
        }
        LOG.infof("Assinatura gov.br autorizada: matricula=%s", matricula);
        return sessao(matricula);
    }

    public void encerrar(String matricula) {
        if (matricula != null) {
            sessoes.remove(matricula);
        }
    }

    /** Null quando o profissional nao tem autorizacao gov.br ativa. */
    public Resultado assinar(String matricula, String conteudoHash) {
        Sessao s = sessaoAtiva(matricula);
        if (s == null || conteudoHash == null || conteudoHash.isBlank()) {
            return null;
        }
        byte[] digest = sha256(conteudoHash.getBytes(StandardCharsets.UTF_8));
        String corpo = Json.createObjectBuilder().add("hashBase64", Base64.getEncoder().encodeToString(digest)).build().toString();
        HttpResponse<byte[]> resp;
        try {
            resp = http.send(HttpRequest.newBuilder(URI.create(base(apiUrl) + "/assinarPKCS7"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + s.token())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(corpo)).build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("O gov.br nao respondeu a assinatura.");
        } catch (Exception e) {
            throw new IllegalStateException("Servico de assinatura gov.br inacessivel: " + e.getClass().getSimpleName());
        }
        if ("sign".equalsIgnoreCase(String.valueOf(escopo).trim())) {
            sessoes.remove(matricula); // escopo "sign" vale para uma assinatura so
        }
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            sessoes.remove(matricula);
            throw new IllegalStateException("A autorizacao gov.br expirou. Assine de novo para autorizar.");
        }
        if (resp.statusCode() / 100 != 2 || resp.body() == null || resp.body().length == 0) {
            throw new IllegalStateException("O gov.br nao assinou o documento (HTTP " + resp.statusCode() + ").");
        }
        String assinaturaHex = HexFormat.of().formatHex(resp.body());
        if (!verificar(assinaturaHex, conteudoHash, s.certificadoBase64())) {
            throw new IllegalStateException("A assinatura devolvida pelo gov.br nao confere. Documento nao assinado.");
        }
        return new Resultado(ALGORITMO, assinaturaHex, s.certificadoBase64(), s.titular());
    }

    /**
     * PKCS#7/CMS destacado sobre os bytes UTF-8 do conteudoHash, conferido com o certificado gravado.
     * Feito so com o ASN.1 basico do bcprov: o bcpkix (CMS) do projeto esta em versao diferente do
     * bcutil trazido pelo Quarkus e quebra em tempo de execucao (NoSuchFieldError).
     */
    public boolean verificar(String assinaturaHex, String conteudoHash, String certificadoBase64) {
        try {
            if (assinaturaHex == null || assinaturaHex.isBlank() || conteudoHash == null || certificadoBase64 == null) {
                return false;
            }
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(certificadoBase64)));
            byte[] conteudo = conteudoHash.getBytes(StandardCharsets.UTF_8);

            ASN1Sequence contentInfo = ASN1Sequence.getInstance(HexFormat.of().parseHex(assinaturaHex));
            ASN1Sequence signedData = ASN1Sequence.getInstance(
                    ASN1TaggedObject.getInstance(contentInfo.getObjectAt(1)).getExplicitBaseObject());
            ASN1Set signerInfos = ASN1Set.getInstance(signedData.getObjectAt(signedData.size() - 1));
            for (int i = 0; i < signerInfos.size(); i++) {
                if (verificarSigner(ASN1Sequence.getInstance(signerInfos.getObjectAt(i)), conteudo, cert)) {
                    return true;
                }
            }
            return false;
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private static boolean verificarSigner(ASN1Sequence si, byte[] conteudo, X509Certificate cert) throws Exception {
        // SignerInfo ::= version, sid, digestAlgorithm, [0] signedAttrs OPCIONAL, signatureAlgorithm, signature, ...
        String digestOid = ASN1ObjectIdentifier.getInstance(ASN1Sequence.getInstance(si.getObjectAt(2)).getObjectAt(0)).getId();
        String digestJca = switch (digestOid) {
            case "2.16.840.1.101.3.4.2.1" -> "SHA-256";
            case "2.16.840.1.101.3.4.2.2" -> "SHA-384";
            case "2.16.840.1.101.3.4.2.3" -> "SHA-512";
            default -> null;
        };
        if (digestJca == null) {
            return false;
        }
        int idx = 3;
        byte[] dadosAssinados;
        if (si.getObjectAt(idx) instanceof ASN1TaggedObject attrs && attrs.getTagNo() == 0) {
            ASN1Set signedAttrs = ASN1Set.getInstance(attrs, false);
            byte[] esperado = MessageDigest.getInstance(digestJca).digest(conteudo);
            boolean digestConfere = false;
            for (int i = 0; i < signedAttrs.size(); i++) {
                ASN1Sequence attr = ASN1Sequence.getInstance(signedAttrs.getObjectAt(i));
                if ("1.2.840.113549.1.9.4".equals(ASN1ObjectIdentifier.getInstance(attr.getObjectAt(0)).getId())) {
                    byte[] md = ASN1OctetString.getInstance(ASN1Set.getInstance(attr.getObjectAt(1)).getObjectAt(0)).getOctets();
                    digestConfere = MessageDigest.isEqual(md, esperado);
                }
            }
            if (!digestConfere) {
                return false;
            }
            dadosAssinados = signedAttrs.getEncoded(ASN1Encoding.DER); // assinado como SET OF (tag 0x31)
            idx++;
        } else {
            dadosAssinados = conteudo;
        }
        byte[] assinatura = ASN1OctetString.getInstance(si.getObjectAt(idx + 1)).getOctets();
        String alg = digestJca.replace("-", "") + ("EC".equalsIgnoreCase(cert.getPublicKey().getAlgorithm()) ? "withECDSA" : "withRSA");
        Signature sig = Signature.getInstance(alg);
        sig.initVerify(cert.getPublicKey());
        sig.update(dadosAssinados);
        return sig.verify(assinatura);
    }

    // ---------------------------------------------------------------- utilitarios

    private Sessao sessaoAtiva(String matricula) {
        Sessao s = matricula == null ? null : sessoes.get(matricula);
        if (s != null && Instant.now().isAfter(s.expira())) {
            sessoes.remove(matricula);
            return null;
        }
        return s;
    }

    private void exigirDisponivel() {
        if (!disponivel()) {
            throw new IllegalStateException("Assinatura gov.br nao esta configurada neste servidor.");
        }
    }

    private void limparPendentes() {
        Instant agora = Instant.now();
        pendentes.entrySet().removeIf(e -> agora.isAfter(e.getValue().expira()));
    }

    private HttpResponse<String> enviarTexto(HttpRequest.Builder builder) {
        try {
            return http.send(builder.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("O gov.br nao respondeu.");
        } catch (Exception e) {
            throw new IllegalStateException("Servico de assinatura gov.br inacessivel: " + e.getClass().getSimpleName());
        }
    }

    private static JsonObject lerJson(String body) {
        try (var reader = Json.createReader(new StringReader(body == null ? "{}" : body))) {
            return reader.readObject();
        } catch (RuntimeException e) {
            throw new IllegalStateException("Resposta invalida do gov.br.");
        }
    }

    private static X509Certificate certificadoDePem(String pem) throws Exception {
        String base64 = String.valueOf(pem).replace("\\n", "")
                .replaceAll("-----BEGIN CERTIFICATE-----|-----END CERTIFICATE-----|\\s+|\"", "");
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(base64)));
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

    private static byte[] sha256(byte[] dados) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(dados);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String base(String url) {
        return url == null ? "" : url.trim().replaceAll("/+$", "");
    }

    private static String texto(Optional<String> v) {
        return v == null ? "" : v.orElse("").trim();
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }
}
