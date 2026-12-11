package br.com.iv.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jboss.logging.Logger;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Consulta de apoio ao cadastro de produto da farmacia quando o medicamento nao
 * esta no bulario do GHBAM: casa o nome com a lista publica de bulas da
 * bulas.med.br e le o titulo da bula (principio ativo, forma e concentracao).
 * Nenhum dado de paciente sai do servidor: so a lista publica e a pagina da bula
 * (o slug vem da propria lista, nunca do texto digitado). Nunca lanca para fora.
 */
@ApplicationScoped
public class BularioInternetService {

    private static final Logger LOG = Logger.getLogger(BularioInternetService.class);
    private static final String BASE = "https://www.bulas.med.br";
    private static final Duration VALIDADE_LISTA = Duration.ofHours(24);
    private static final Pattern LOC = Pattern.compile("<loc>https://www\\.bulas\\.med\\.br/bula/([^<]+)</loc>");
    private static final Pattern LOC_SUBSTANCIA = Pattern.compile("<loc>https://www\\.bulas\\.med\\.br/substancia/([^<]+)</loc>");
    private static final Pattern LINK_BULA = Pattern.compile("href=\"/bula/([a-z0-9-]+)\"");
    private static final Pattern TITULO = Pattern.compile("<h1[^>]*id=\"bula-titulo\"[^>]*>([\\s\\S]*?)</h1>");
    private static final Set<String> IGNORADAS = Set.of("de", "da", "do", "das", "dos", "com", "e", "sodica", "sodico",
            "cloridrato", "sulfato", "acetato", "fosfato", "citrato", "mg", "ml", "mcg", "comprimido", "comprimidos",
            "capsula", "capsulas", "injetavel", "solucao", "oral", "gotas", "xarope", "suspensao", "creme", "pomada", "gel");

    public record Resultado(String nome, String principioAtivo, String forma, String concentracao, String fonte) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private volatile List<String> slugs = List.of();
    private volatile Instant slugsEm = Instant.EPOCH;
    private volatile List<String> substancias = List.of();
    private volatile Instant substanciasEm = Instant.EPOCH;

    public Optional<Resultado> buscar(String termo) {
        try {
            List<String> tokens = tokens(termo);
            if (tokens.isEmpty()) return Optional.empty();
            String primeiro = tokens.get(0);
            List<String> candidatos = listaDeSlugs().stream()
                    .filter(s -> contemTodos(s, tokens))
                    .sorted(Comparator.comparing((String s) -> !s.startsWith(primeiro)).thenComparingInt(String::length))
                    .limit(4).toList();
            for (String slug : candidatos) {
                String html = baixar(BASE + "/bula/" + slug);
                Resultado r = html == null ? null : extrair(html, BASE + "/bula/" + slug);
                if (r != null) return Optional.of(r);
            }
            // Sem bula com esse nome: a pagina da substancia lista as bulas (marcas) dela.
            List<String> substancias = listaDeSubstancias().stream()
                    .filter(s -> contemTodos(s, tokens))
                    .sorted(Comparator.comparing((String s) -> !s.startsWith(primeiro)).thenComparingInt(String::length))
                    .limit(2).toList();
            for (String sub : substancias) {
                String pagina = baixar(BASE + "/substancia/" + sub);
                if (pagina == null) continue;
                Matcher m = LINK_BULA.matcher(pagina);
                int tentativas = 0;
                while (m.find() && tentativas++ < 3) {
                    String slug = m.group(1);
                    String html = baixar(BASE + "/bula/" + slug);
                    Resultado r = html == null ? null : extrair(html, BASE + "/bula/" + slug);
                    if (r != null) return Optional.of(r);
                }
            }
        } catch (Exception e) {
            LOG.warn("Consulta de bula na internet falhou: " + e.getMessage());
        }
        return Optional.empty();
    }

    static List<String> tokens(String termo) {
        String limpo = semAcento(termo).replaceAll("\\d+([.,]\\d+)?", " ").replaceAll("[^a-z\\s]", " ");
        List<String> out = new ArrayList<>();
        for (String t : limpo.split("\\s+")) {
            if (t.length() > 2 && !IGNORADAS.contains(t) && !out.contains(t)) out.add(t);
        }
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private static boolean contemTodos(String slug, List<String> tokens) {
        List<String> partes = List.of(slug.split("-"));
        return tokens.stream().allMatch(partes::contains);
    }

    private static String semAcento(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }

    private List<String> listaDeSubstancias() {
        if (!substancias.isEmpty() && Duration.between(substanciasEm, Instant.now()).compareTo(VALIDADE_LISTA) < 0) return substancias;
        String xml = baixar(BASE + "/sitemaps/substancias.xml");
        if (xml != null) {
            List<String> novos = new ArrayList<>();
            Matcher m = LOC_SUBSTANCIA.matcher(xml);
            while (m.find()) novos.add(m.group(1));
            if (!novos.isEmpty()) {
                substancias = List.copyOf(novos);
                substanciasEm = Instant.now();
            }
        }
        return substancias;
    }

    private List<String> listaDeSlugs() {
        if (!slugs.isEmpty() && Duration.between(slugsEm, Instant.now()).compareTo(VALIDADE_LISTA) < 0) return slugs;
        List<String> novos = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            String xml = baixar(BASE + "/sitemaps/bulas-" + i + ".xml");
            if (xml == null) continue;
            Matcher m = LOC.matcher(xml);
            while (m.find()) novos.add(m.group(1));
        }
        if (!novos.isEmpty()) { // se a internet falhar, mantem a lista anterior
            slugs = List.copyOf(novos);
            slugsEm = Instant.now();
        }
        return slugs;
    }

    private String baixar(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "Mozilla/5.0 (compatible; bulario-interno/1.0)").GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.statusCode() == 200 ? resp.body() : null;
        } catch (Exception e) {
            LOG.debug("Falha ao baixar " + url + ": " + e.getMessage());
            return null;
        }
    }

    /** Titulo no formato "Dipirona + Cafeina (Comprimido 500 mg + 65 mg)". */
    static Resultado extrair(String html, String fonte) {
        Matcher t = TITULO.matcher(html);
        if (!t.find()) return null;
        String titulo = t.group(1).replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&#39;", "'")
                .replace("&quot;", "\"").replaceAll("\\s+", " ").trim();
        if (titulo.isEmpty()) return null;
        String principio = titulo, forma = "", concentracao = "";
        Matcher p = Pattern.compile("^(.*?)\\s*\\((.*)\\)\\s*$").matcher(titulo);
        if (p.find()) {
            principio = p.group(1).trim();
            String dentro = p.group(2).trim();
            Matcher c = Pattern.compile("^(.*?)\\s*(\\d.*)$").matcher(dentro);
            if (c.find()) { forma = c.group(1).trim(); concentracao = c.group(2).trim(); } else forma = dentro;
        }
        return new Resultado(titulo, principio, forma, concentracao, fonte);
    }
}
