package br.com.iv.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/** Paciente citado no bate-papo: busca e cartao do atendimento, sempre na unidade da sessao. */
@ApplicationScoped
public class ChatPacienteService {
    private static final int DIAS_BUSCA_POR_NOME = 90;
    private static final int LIMITE = 10;
    /** Mesmas permissoes da rota "bam": o chat nao abre dado de paciente para quem nao o ve no resto do sistema. */
    private static final List<String> PERMISSOES = List.of("krecepcao", "ktriagem", "kmedico", "kdentista",
            "kenfermagem", "kfaturamento", "kadm", "pnsp", "pnspgestao");
    private static final String CAMPOS = "select b.idbam, p.idpaciente, p.nome, p.nascimento, b.data"
            + " from Bam b join b.paciente p where lower(b.unidade) = lower(:unidade)";

    @Inject
    EntityManager em;

    @Inject
    SituacaoPacienteService situacaoPacienteService;

    public static boolean podeVerPaciente(AuthenticatedUser user) {
        return user != null && user.hasAnyPermission(PERMISSOES);
    }

    public boolean existe(int idbam, String unidade) {
        return em.createQuery("select count(b) from Bam b where b.idbam = :id and lower(b.unidade) = lower(:unidade)", Long.class)
                .setParameter("id", idbam).setParameter("unidade", unidade).getSingleResult() > 0;
    }

    /** Numero do BAM ou parte do nome (3 letras ou mais); um resultado por paciente, o BAM mais recente. */
    public List<Map<String, Object>> buscar(String termo, String unidade) {
        String t = termo == null ? "" : termo.trim();
        if (t.matches("\\d{1,9}")) {
            return linhas(CAMPOS + " and b.idbam = :id", Map.of("unidade", unidade, "id", Integer.parseInt(t)));
        }
        if (t.length() < 3) return List.of();
        return linhas(CAMPOS + " and b.data >= :desde and upper(p.nome) like :nome escape '!' order by b.idbam desc",
                Map.of("unidade", unidade, "nome", "%" + escapar(t.toUpperCase(Locale.ROOT)) + "%", "desde",
                        Date.from(LocalDate.now().minusDays(DIAS_BUSCA_POR_NOME).atStartOfDay(ZoneId.systemDefault()).toInstant())));
    }

    /** Cartao do paciente: identificacao, risco e etapa atual; null quando o BAM nao e da unidade. */
    public Map<String, Object> cartao(int idbam, String unidade) {
        List<Map<String, Object>> achados = linhas(CAMPOS + " and b.idbam = :id", Map.of("unidade", unidade, "id", idbam));
        if (achados.isEmpty()) return null;
        Map<String, Object> r = achados.get(0);
        Map<String, Object> situacao = situacaoPacienteService.situacao((Integer) r.get("idpaciente"), unidade);
        Object atual = situacao.get("idbam");
        if (Integer.valueOf(idbam).equals(atual)) {
            r.put("risco", situacao.get("risco"));
            r.put("situacao", situacao.get("titulo"));
        } else {
            // Paciente voltou: a conversa e do atendimento anterior.
            r.put("situacao", "Atendimento anterior" + (atual == null ? "" : " (o atual é o BAM " + atual + ")"));
        }
        return r;
    }

    static String escapar(String texto) {
        return texto.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private List<Map<String, Object>> linhas(String hql, Map<String, Object> parametros) {
        var consulta = em.createQuery(hql, Object[].class);
        parametros.forEach(consulta::setParameter);
        List<Map<String, Object>> lista = new ArrayList<>();
        Set<Object> pacientes = new HashSet<>();
        for (Object[] c : consulta.setMaxResults(LIMITE * 3).getResultList()) {
            if (lista.size() == LIMITE || !pacientes.add(c[1])) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idbam", c[0]);
            m.put("idpaciente", c[1]);
            m.put("nome", c[2]);
            m.put("nascimento", c[3]);
            m.put("data", c[4] == null ? null : c[4].toString().substring(0, 10));
            lista.add(m);
        }
        return lista;
    }
}
