package br.com.iv.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import br.com.iv.entity.LocalCenso;
import br.com.iv.entity.SetorCenso;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

/**
 * Alojamento conjunto: o RN fica no leito de RN ao lado do leito da mae, no padrao que a equipe ja usa
 * no censo: "301K RN" (1o RN), "301K RN2", "301K RN3"... Reaproveita o leito de RN livre de menor numero
 * (aceita as variacoes cadastradas a mao: "201/1RN", "201/5 RN.", "301 B RN2"); so cria quando falta.
 * Nao ha vinculo formal RN-mae: a mae e a paciente internada (sem alta) cujo nome e igual ao campo
 * "mae" do cadastro do RN.
 */
@ApplicationScoped
public class BercoRnService {

    private static final int TAMANHO_LOCAL = 30;

    @Inject
    EntityManager entityManager;

    @Transactional
    public Map<String, Object> obterBercoJuntoDaMae(int bamRn, String unidade, String quem) {
        String maeDoRn = maeDoRn(bamRn);
        if (maeDoRn.isEmpty()) {
            throw recusa(Response.Status.NOT_FOUND, "O cadastro do recém-nascido está sem o nome da mãe.");
        }

        @SuppressWarnings("unchecked")
        List<Object[]> maes = entityManager.createNativeQuery(
                "SELECT l.idsetorlocalcenso, l.local, l.setorcenso_idsetorcenso, l.unidade, p.nome, n.nbam "
                        + "FROM novointernado n "
                        + "JOIN pacientes p ON p.idpaciente = n.pacientes_idpaciente "
                        + "JOIN localcenso l ON l.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "WHERE n.alta = false AND n.nbam <> :bam AND l.excluido = false "
                        + "AND upper(regexp_replace(trim(p.nome), '\\s+', ' ', 'g')) = :mae "
                        + "AND (:unidade = '' OR upper(n.unidade) = upper(:unidade))")
                .setParameter("bam", bamRn)
                .setParameter("mae", maeDoRn)
                .setParameter("unidade", unidade == null ? "" : unidade.trim())
                .getResultList();
        // A mae nunca fica num leito de RN: ignora esses leitos.
        maes = maes.stream().filter(m -> !ehLeitoDeRn(texto(m[1]))).toList();
        if (maes.isEmpty()) {
            throw recusa(Response.Status.NOT_FOUND,
                    "A mãe (" + maeDoRn + ") não está internada no censo desta unidade.");
        }
        long leitosDistintos = maes.stream().map(m -> ((Number) m[0]).intValue()).distinct().count();
        if (leitosDistintos > 1) {
            throw recusa(Response.Status.CONFLICT,
                    "Há mais de uma paciente internada com o nome " + maeDoRn + ". Escolha o leito manualmente.");
        }

        Object[] mae = maes.get(0);
        int leitoMae = ((Number) mae[0]).intValue();
        String nomeLeitoMae = texto(mae[1]);
        int idSetor = ((Number) mae[2]).intValue();

        // Serializa a criacao de leitos de RN do mesmo leito (gemeos alocados ao mesmo tempo).
        entityManager.createNativeQuery(
                "SELECT idsetorlocalcenso FROM localcenso WHERE idsetorlocalcenso = :leito FOR UPDATE")
                .setParameter("leito", leitoMae)
                .getResultList();

        @SuppressWarnings("unchecked")
        List<Object[]> doSetor = entityManager.createNativeQuery(
                "SELECT l.idsetorlocalcenso, l.local, l.disponivel, "
                        + "(SELECT min(n.nbam) FROM novointernado n WHERE n.local_idsetorlocalcenso = l.idsetorlocalcenso AND n.alta = false) "
                        + "FROM localcenso l WHERE l.setorcenso_idsetorcenso = :setor AND l.excluido = false "
                        + "ORDER BY l.idsetorlocalcenso")
                .setParameter("setor", idSetor)
                .getResultList();

        int maiorNumero = 0;
        Object[] livre = null;
        int numeroLivre = Integer.MAX_VALUE;
        for (Object[] leito : doSetor) {
            Integer numero = numeroDoLeitoRn(texto(leito[1]), nomeLeitoMae);
            if (numero == null) {
                continue;
            }
            maiorNumero = Math.max(maiorNumero, numero);
            Integer ocupante = leito[3] == null ? null : ((Number) leito[3]).intValue();
            if (ocupante != null && ocupante == bamRn) {
                return resposta(((Number) leito[0]).intValue(), texto(leito[1]), idSetor, mae, false);
            }
            if (Boolean.TRUE.equals(leito[2]) && ocupante == null && numero < numeroLivre) {
                livre = leito;
                numeroLivre = numero;
            }
        }
        if (livre != null) {
            return resposta(((Number) livre[0]).intValue(), texto(livre[1]), idSetor, mae, false);
        }

        LocalCenso berco = new LocalCenso();
        berco.setLocal(nomeNovoLeitoRn(nomeLeitoMae, maiorNumero + 1));
        berco.setDisponivel(true);
        berco.setExcluido(false);
        berco.setUnidade(texto(mae[3]));
        berco.setSetorCenso(entityManager.find(SetorCenso.class, idSetor));
        berco.persist();
        entityManager.flush();
        Log.infof("Leito de RN '%s' criado no setor %d para o BAM %d (mãe no leito %d) por %s",
                berco.getLocal(), idSetor, bamRn, leitoMae, quem);
        return resposta(berco.getIdsetorlocalcenso(), berco.getLocal(), idSetor, mae, true);
    }

    private String maeDoRn(int bamRn) {
        @SuppressWarnings("unchecked")
        List<Object> resultado = entityManager.createNativeQuery(
                "SELECT p.mae FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente WHERE b.idbam = :bam")
                .setParameter("bam", bamRn)
                .getResultList();
        return resultado.isEmpty() ? "" : normalizarNome(texto(resultado.get(0)));
    }

    /** "301K" + 1 = "301K RN"; + 2 = "301K RN2". Corta o nome do leito para caber nos 30 caracteres. */
    static String nomeNovoLeitoRn(String leitoMae, int numero) {
        String base = leitoMae.trim();
        int maximo = TAMANHO_LOCAL - " RN".length() - 2;
        if (base.length() > maximo) {
            base = base.substring(0, maximo).trim();
        }
        return base + " RN" + (numero <= 1 ? "" : String.valueOf(numero));
    }

    /**
     * Numero do leito de RN do leito da mae, ou null se nao for dele. Compara sem espacos e pontuacao:
     * "301K RN" = 1, "301K RN2" = 2, "201/1RN" = 1, "201/5 RN." = 1, "301 B RN2" (mae "301B") = 2.
     */
    static Integer numeroDoLeitoRn(String local, String leitoMae) {
        String base = compactar(leitoMae);
        String nome = compactar(local);
        if (base.isEmpty() || !nome.startsWith(base + "RN")) {
            return null;
        }
        String resto = nome.substring(base.length() + 2);
        if (resto.isEmpty()) {
            return 1;
        }
        return resto.matches("\\d{1,2}") ? Integer.valueOf(resto) : null;
    }

    static boolean ehLeitoDeRn(String local) {
        return compactar(local).matches(".*RN\\d{0,2}");
    }

    /** Maiusculas, so letras, digitos e barra: "301 b rn2." vira "301BRN2". */
    private static String compactar(String texto) {
        return texto == null ? "" : texto.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9/]", "");
    }

    private static Map<String, Object> resposta(int idLeito, String local, int idSetor, Object[] mae, boolean criado) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("idsetorlocalcenso", idLeito);
        corpo.put("local", local);
        corpo.put("idsetorcenso", idSetor);
        corpo.put("leitoMae", texto(mae[1]));
        corpo.put("nomeMae", texto(mae[4]));
        corpo.put("bamMae", ((Number) mae[5]).intValue());
        corpo.put("criado", criado);
        return corpo;
    }

    private static WebApplicationException recusa(Response.Status status, String mensagem) {
        return new WebApplicationException(Response.status(status).entity(Map.of("erro", mensagem)).build());
    }

    private static String normalizarNome(String nome) {
        return nome.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    private static String texto(Object valor) {
        return valor == null ? "" : valor.toString().trim();
    }
}
