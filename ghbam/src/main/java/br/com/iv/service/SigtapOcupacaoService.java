package br.com.iv.service;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.jboss.logging.Logger;

import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * CBOs que podem executar cada procedimento (rl_procedimento_ocupacao.txt da Tabela
 * Unificada do DATASUS), por competencia, na tabela sigtap_procedimento_ocupacao (V278).
 *
 * Mesmo molde do SigtapCidService. Procedimento sem nenhuma linha na tabela = o SIGTAP
 * nao restringe ocupacao para ele (ou a competencia nao foi carregada): nada e criticado.
 */
@ApplicationScoped
public class SigtapOcupacaoService {

    private static final Logger LOG = Logger.getLogger(SigtapOcupacaoService.class);
    static final String ARQUIVO = "rl_procedimento_ocupacao.txt";
    private static final Pattern PROC = Pattern.compile("\\d{10}");
    private static final Pattern CBO = Pattern.compile("\\d{6}");
    private static final int LOTE = 1000;

    public record Linha(String procedimento, String ocupacao) {
    }

    @Inject
    EntityManager em;

    /** competencia|procedimento9 -> CBOs. Invalidado ao gravar/remover competencia. */
    private final Map<String, Set<String>> cache = new ConcurrentHashMap<>();
    private volatile List<String> competencias;

    // ---------------------------------------------------------------- importacao

    /** Layout: CO_PROCEDIMENTO 1-10, CO_OCUPACAO 11-16, DT_COMPETENCIA 17-22. */
    public List<Linha> lerDoZip(byte[] zipBytes, String competencia) throws IOException {
        List<Linha> linhas = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.ISO_8859_1)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (ARQUIVO.equalsIgnoreCase(entry.getName())) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(zip, StandardCharsets.ISO_8859_1));
                    String l;
                    while ((l = reader.readLine()) != null) {
                        Linha linha = interpretar(l, competencia);
                        if (linha != null) linhas.add(linha);
                    }
                }
                zip.closeEntry();
            }
        }
        return linhas;
    }

    static Linha interpretar(String l, String competencia) {
        if (l == null || l.length() < 22) return null;
        if (competencia != null && !competencia.equals(l.substring(16, 22))) return null;
        String proc = l.substring(0, 10).trim();
        String cbo = l.substring(10, 16).trim();
        if (!PROC.matcher(proc).matches() || !CBO.matcher(cbo).matches()) return null;
        return new Linha(proc, cbo);
    }

    /** Substitui as ocupacoes da competencia, em transacao propria. */
    public int gravar(String competencia, List<Linha> linhas) {
        if (competencia == null || !competencia.matches("\\d{6}")) {
            throw new IllegalArgumentException("Competencia deve estar no formato AAAAMM.");
        }
        int total = QuarkusTransaction.requiringNew().call(() -> {
            em.createNativeQuery("DELETE FROM sigtap_procedimento_ocupacao WHERE competencia = :c")
                    .setParameter("c", competencia).executeUpdate();
            Set<String> vistos = new LinkedHashSet<>();
            StringBuilder sql = new StringBuilder();
            int n = 0;
            int gravados = 0;
            for (Linha l : linhas) {
                // valores ja validados por regex: seguros para o VALUES
                if (!PROC.matcher(l.procedimento()).matches() || !CBO.matcher(l.ocupacao()).matches()) continue;
                if (!vistos.add(l.procedimento() + l.ocupacao())) continue;
                sql.append(n == 0 ? "" : ",").append("('").append(competencia).append("','")
                        .append(l.procedimento()).append("','").append(l.ocupacao()).append("')");
                if (++n == LOTE) {
                    gravados += inserir(sql);
                    sql.setLength(0);
                    n = 0;
                }
            }
            if (n > 0) gravados += inserir(sql);
            return gravados;
        });
        invalidar();
        LOG.infof("SIGTAP %s: %d ocupacoes (CBO x procedimento) gravadas", competencia, total);
        return total;
    }

    private int inserir(StringBuilder valores) {
        return em.createNativeQuery("INSERT INTO sigtap_procedimento_ocupacao (competencia, co_procedimento, co_ocupacao) VALUES "
                + valores + " ON CONFLICT DO NOTHING").executeUpdate();
    }

    public long remover(String competencia) {
        long n = QuarkusTransaction.requiringNew().call(() -> (long) em
                .createNativeQuery("DELETE FROM sigtap_procedimento_ocupacao WHERE competencia = :c")
                .setParameter("c", competencia).executeUpdate());
        invalidar();
        return n;
    }

    public void invalidar() {
        cache.clear();
        competencias = null;
    }

    // ---------------------------------------------------------------- consulta

    /** Competencia carregada mais recente que nao passa da pedida (ou a mais recente). */
    public String competenciaVigente(String competencia) {
        List<String> lista = competencias;
        if (lista == null) {
            @SuppressWarnings("unchecked")
            List<Object> r = em.createNativeQuery(
                    "SELECT DISTINCT competencia FROM sigtap_procedimento_ocupacao ORDER BY competencia DESC").getResultList();
            lista = r.stream().map(String::valueOf).toList();
            competencias = lista;
        }
        if (lista.isEmpty()) return null;
        if (competencia != null && competencia.matches("\\d{6}")) {
            for (String c : lista) {
                if (c.compareTo(competencia) <= 0) return c;
            }
        }
        return lista.get(0);
    }

    /** CBOs aceitos. Vazio = SIGTAP nao restringe ou tabela nao carregada. */
    public Set<String> cbosAceitos(String procedimento, String competencia) {
        String p9 = SigtapCidService.chave(procedimento);
        String cmp = competenciaVigente(competencia);
        if (p9.isEmpty() || cmp == null) return Set.of();
        return cache.computeIfAbsent(cmp + "|" + p9, k -> {
            @SuppressWarnings("unchecked")
            List<Object> r = em.createNativeQuery("SELECT co_ocupacao FROM sigtap_procedimento_ocupacao "
                    + "WHERE competencia = :c AND co_procedimento LIKE :p")
                    .setParameter("c", cmp).setParameter("p", p9 + "%").getResultList();
            Set<String> s = new LinkedHashSet<>();
            r.forEach(o -> s.add(String.valueOf(o).trim()));
            return Set.copyOf(s);
        });
    }

    /** "2251-25", "225125 - MEDICO CLINICO" -> "225125". Menos de 6 digitos -> "". */
    public static String normalizarCbo(String cbo) {
        String d = cbo == null ? "" : cbo.replaceAll("\\D", "");
        return d.length() >= 6 ? d.substring(0, 6) : "";
    }
}
