package br.com.iv.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Populacao estimada pelo IBGE (arquivo no jar, sem internet) para a taxa por 100 mil habitantes.
 * Atualizar uma vez por ano: tabela SIDRA 6579, variavel 9324, com o ano na primeira linha.
 */
public final class PopulacaoMunicipio {

    private PopulacaoMunicipio() {}

    public record Municipio(long habitantes, String nome, String uf) {}

    private static final String ARQUIVO = "/geocodificacao/populacao-municipios.csv";
    private static final Map<String, Municipio> MUNICIPIOS = new HashMap<>();
    private static int ano;

    static {
        try (InputStream in = PopulacaoMunicipio.class.getResourceAsStream(ARQUIVO)) {
            if (in != null) {
                BufferedReader leitor = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String linha = leitor.readLine(); linha != null; linha = leitor.readLine()) {
                    if (linha.startsWith("#")) {
                        ano = Integer.parseInt(linha.substring(linha.indexOf("ano=") + 4).trim());
                        continue;
                    }
                    String[] c = linha.split(";");
                    if (c.length == 4) MUNICIPIOS.put(c[0], new Municipio(Long.parseLong(c[1]), c[2], c[3]));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static int ano() {
        return ano;
    }

    /** Codigo IBGE de 6 ou 7 digitos; null quando desconhecido. */
    public static Municipio de(String codigoIbge) {
        String codigo = codigoIbge == null ? "" : codigoIbge.trim();
        return codigo.length() < 6 ? null : MUNICIPIOS.get(codigo.substring(0, 6));
    }

    /** So sai da taxa quem tem outro municipio no cadastro; sem municipio informado conta como morador. */
    public static boolean ehMorador(String municipioDoPaciente, Municipio municipio) {
        String informado = normalizar(municipioDoPaciente);
        if (informado.isEmpty()) return true;
        String nome = normalizar(municipio.nome());
        return informado.equals(nome) || informado.equals(nome + " " + municipio.uf().toLowerCase(Locale.ROOT));
    }

    /** Casos por 100 mil habitantes, com uma casa decimal. */
    public static double taxa100mil(long casos, Municipio municipio) {
        return Math.round(casos * 1_000_000d / municipio.habitantes()) / 10d;
    }

    private static String normalizar(String valor) {
        String semAcento = Normalizer.normalize(valor == null ? "" : valor, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return semAcento.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }
}
