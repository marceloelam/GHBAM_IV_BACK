package br.com.iv.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.dto.LogDto;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * "Este paciente consta como falecido?" - regra unica do sistema.
 *
 * O obito e registrado em varios pontos (sumario de obito, resumo de alta, saida do leito no censo,
 * internacao, desfecho do atendimento) e a marca do cadastro (pacienteespecial) e manual. Quem lia so
 * a marca deixava o falecido passar: o obito dado no censo quase nunca era marcado no cadastro.
 * Tela ou regra nova que precise saber do obito deve perguntar aqui.
 */
@ApplicationScoped
public class ObitoPacienteService {

    static final int LIMITE_IDS = 200;
    static final int JUSTIFICATIVA_MINIMA = 10;

    // Mais confiavel primeiro: sumario e resumo trazem a data declarada do obito.
    // Natimorto fica de fora: o motivo e lancado no BAM da mae.
    // Atendimento concluido mais de 30 dias depois indica obito lancado por engano (ou cadastro generico).
    static final String SQL_OBITOS = """
            WITH b AS (
                SELECT idbam, paciente_idpaciente AS pid, unidade, tratamento_idtratamento, CAST(data AS date) AS databam
                FROM bam WHERE paciente_idpaciente IN (:ids)
            ), o AS (
                SELECT b.pid, b.idbam, b.unidade, b.databam, 1 AS ordem, 'Sumário de óbito' AS fonte,
                       CAST(s.dataobito AS date) AS data, CAST(s.horaobito AS text) AS hora
                FROM b JOIN sumarioobito s ON s.bam = CAST(b.idbam AS text)
                WHERE COALESCE(s.status, 'ATIVO') <> 'CANCELADO'
                UNION ALL
                SELECT b.pid, b.idbam, b.unidade, b.databam, 2, 'Resumo de alta',
                       CAST(COALESCE(r.dataobito, r.dataalta) AS date), CAST(r.horaobito AS text)
                FROM b JOIN resumodealta r ON r.bam = CAST(b.idbam AS text)
                WHERE r.obito = true AND COALESCE(r.status, 'ATIVO') <> 'CANCELADO'
                UNION ALL
                SELECT b.pid, b.idbam, b.unidade, b.databam, 3, 'Saída do leito (censo)',
                       CAST(n.datadaacao AS date), CAST(NULL AS text)
                FROM b JOIN novointernado n ON n.nbam = b.idbam
                WHERE n.alta = true AND upper(n.motivosaida) LIKE '%BITO%' AND upper(n.motivosaida) NOT LIKE '%NATIMORTO%'
                UNION ALL
                SELECT b.pid, b.idbam, b.unidade, b.databam, 4, 'Alta da internação',
                       CAST(i.datasaida AS date), CAST(NULL AS text)
                FROM b JOIN internacao i ON i.bam = CAST(b.idbam AS text)
                WHERE upper(i.motivodaalta) LIKE '%BITO%' AND upper(i.motivodaalta) NOT LIKE '%NATIMORTO%'
                UNION ALL
                SELECT b.pid, b.idbam, b.unidade, b.databam, 5, 'Desfecho do atendimento',
                       CAST(NULL AS date), CAST(NULL AS text)
                FROM b JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                WHERE upper(t.tipo_alta) LIKE '%BITO%' AND upper(t.tipo_alta) NOT LIKE '%NATIMORTO%'
                UNION ALL
                SELECT p.idpaciente, CAST(NULL AS integer), CAST(NULL AS text), CAST(NULL AS date), 6, 'Cadastro do paciente',
                       CAST(NULL AS date), CAST(NULL AS text)
                FROM pacientes p
                WHERE p.idpaciente IN (:ids) AND upper(trim(p.pacienteespecial)) = 'OBITO'
            )
            SELECT o.pid, o.idbam, o.unidade, o.fonte, CAST(o.data AS text), o.hora,
                   (SELECT x.idbam FROM b x JOIN tratamento tx ON tx.idtratamento = x.tratamento_idtratamento
                     WHERE x.pid = o.pid AND x.idbam > o.idbam AND x.databam > COALESCE(o.data, o.databam) + 30
                       AND lower(trim(tx.tipo_alta)) IN ('altahospitalar', 'altamedica', 'altasocial', 'altaarevelia',
                                                         'internacao', 'transferencia')
                     ORDER BY x.idbam DESC LIMIT 1) AS bamposterior
            FROM o
            ORDER BY o.pid, CASE WHEN o.data IS NULL THEN 1 ELSE 0 END, o.ordem, o.idbam DESC
            """;

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    /** Um registro por paciente com obito; quem nao tem obito nao volta. */
    public List<Map<String, Object>> registrados(Collection<Integer> ids) {
        List<Integer> validos = ids == null ? List.of()
                : ids.stream().filter(i -> i != null && i > 0).distinct().limit(LIMITE_IDS).toList();
        if (validos.isEmpty()) return List.of();
        List<?> linhas = em.createNativeQuery(SQL_OBITOS).setParameter("ids", validos).getResultList();
        return resumir(linhas);
    }

    public Map<String, Object> registrado(int idpaciente) {
        List<Map<String, Object>> lista = registrados(List.of(idpaciente));
        return lista.isEmpty() ? null : lista.get(0);
    }

    /** As linhas ja vem com a melhor fonte primeiro; as demais fontes viram so a lista "fontes". */
    static List<Map<String, Object>> resumir(List<?> linhas) {
        Map<Integer, Map<String, Object>> porPaciente = new LinkedHashMap<>();
        for (Object linha : linhas) {
            Object[] c = (Object[]) linha;
            Integer pid = ((Number) c[0]).intValue();
            Map<String, Object> item = porPaciente.computeIfAbsent(pid, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("idpaciente", pid);
                m.put("bam", c[1]);
                m.put("unidade", c[2]);
                m.put("titulo", c[3]);
                m.put("data", c[4]);
                m.put("hora", c[5]);
                m.put("fontes", new ArrayList<String>());
                m.put("bamPosterior", null);
                return m;
            });
            @SuppressWarnings("unchecked")
            List<String> fontes = (List<String>) item.get("fontes");
            String fonte = String.valueOf(c[3]);
            if (!fontes.contains(fonte)) fontes.add(fonte);
            if (item.get("bamPosterior") == null) item.put("bamPosterior", c[6]);
        }
        porPaciente.values().forEach(m -> m.put("divergente", m.get("bamPosterior") != null));
        return new ArrayList<>(porPaciente.values());
    }

    static List<Integer> lerIds(String ids) {
        List<Integer> lista = new ArrayList<>();
        if (ids == null) return lista;
        for (String parte : ids.split(",")) {
            String limpo = parte.trim();
            if (limpo.matches("\\d{1,9}")) lista.add(Integer.parseInt(limpo));
        }
        return lista;
    }

    public List<Map<String, Object>> registrados(String ids) {
        return registrados(lerIds(ids));
    }

    /** Obito divergente (houve atendimento depois) so avisa: pode ser registro errado e a pessoa precisa ser atendida. */
    static boolean exigeJustificativa(Map<String, Object> obito, String justificativa) {
        if (obito == null || Boolean.TRUE.equals(obito.get("divergente"))) return false;
        return justificativa == null || justificativa.trim().length() < JUSTIFICATIVA_MINIMA;
    }

    /**
     * BAM novo para quem consta como falecido: 409, a menos que a recepcao confirme que a pessoa esta
     * presente e escreva o motivo. Nunca bloqueia em definitivo - obito lancado por engano nao pode
     * negar atendimento a alguem vivo. A liberacao fica no log.
     */
    public void conferirNovoBam(int idpaciente, String justificativa, String unidade, String atendente) {
        Map<String, Object> obito = registrado(idpaciente);
        if (obito == null) return;
        if (exigeJustificativa(obito, justificativa)) {
            Map<String, Object> corpo = new LinkedHashMap<>();
            corpo.put("codigo", "PACIENTE_OBITO");
            corpo.put("erro", "Paciente consta como falecido no sistema (" + obito.get("titulo") + "). "
                    + "Para abrir o atendimento, confirme a identidade e informe a justificativa.");
            corpo.put("obito", obito);
            throw new WebApplicationException("Paciente com obito registrado", Response.status(Response.Status.CONFLICT)
                    .type(MediaType.APPLICATION_JSON).entity(corpo).build());
        }
        String motivo = justificativa == null || justificativa.isBlank()
                ? "obito divergente, atendimento posterior no BAM " + obito.get("bamPosterior") : justificativa.trim();
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().toString().substring(0, 5));
        log.setUnidade(unidade);
        log.setEvento("BAM_COM_OBITO_REGISTRADO idpaciente=" + idpaciente + " bam_obito=" + obito.get("bam")
                + " atendente=" + (atendente == null ? "-" : atendente) + " motivo="
                + (motivo.length() > 300 ? motivo.substring(0, 300) : motivo));
        logService.salvarLogAsync(log);
    }
}
