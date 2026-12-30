package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jboss.logging.Logger;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

/**
 * Tempos das etapas do pronto atendimento, em uma regra so para o BI da PA, o BI Executivo e a Jornada.
 *
 * <p>Regras (medidas na base em 30/12/2026):
 * <ul>
 * <li>Triagem so conta quando foi feita: a recepcao cria a avaliacao com risco AZUL e a hora da entrada.</li>
 * <li>Medico = o PRIMEIRO ato medico apos a entrada (abertura do BAM, evolucao, atendimento, prescricao ou
 * pedido). Preferir a evolucao fazia um texto escrito dois dias depois virar "chegada do medico".</li>
 * <li>Pedido -> resultado compara laboratorio com laboratorio (SIGTAP 0202), nunca raio-x ou medicacao.</li>
 * <li>Ambulatorio (consulta marcada) nao e pronto atendimento e fica fora.</li>
 * </ul>
 */
@ApplicationScoped
public class TemposPaService {
    private static final Logger LOG = Logger.getLogger(TemposPaService.class);
    private static final int LOTE = 1000;
    static final int MAX_BAMS = 20000;

    public static final String SEM_TRIAGEM = "SEM TRIAGEM";

    /** Avaliacao realmente preenchida pela triagem; a linha criada pela recepcao nao entra. */
    static final String SQL_TRIAGEM_FEITA = "(a.avaliado = 1 OR a.pasist > 0 OR COALESCE(a.risco, '') NOT IN ('', 'AZUL'))";
    /** Setores de consulta marcada: AMBU, ORTOPEDIA AMBU, AMBULATORIO P.C. ... */
    static final String SQL_FORA_AMBULATORIO = "COALESCE(r.setor, '') NOT ILIKE '%AMBU%'";

    private static final Pattern LOG_ABERTURA = Pattern.compile("PATCH /bam/(\\d+)/em-atendimento/true");
    private static final Pattern LOG_FINALIZACAO = Pattern.compile("POST /tratamento/(\\d+)/alta/([a-z]+)");

    @Inject
    EntityManager entityManager;

    /** Marcos de um BAM; null = etapa sem registro com hora. */
    public record TempoPa(int idbam, LocalDateTime entrada, LocalDateTime triagem, LocalDateTime medico,
            boolean medicoAbriuBam, LocalDateTime pedido, LocalDateTime pedidoLaboratorio,
            LocalDateTime resultadoLaboratorio, LocalDateTime finalizado, String destino) {

        public Long portaTriagem() { return minutos(entrada, triagem); }

        public Long triagemMedico() { return minutos(triagem, medico); }

        public Long portaMedico() { return minutos(entrada, medico); }

        /** So com a abertura registrada: pelo pedido daria sempre 0, e a evolucao e escrita depois da consulta. */
        public Long medicoPedido() { return medicoAbriuBam ? minutos(medico, pedido) : null; }

        public Long pedidoResultado() { return minutos(pedidoLaboratorio, resultadoLaboratorio); }

        public Long entradaFinalizacao() { return minutos(entrada, finalizado); }
    }

    /** Resumo de uma amostra. A mediana e o valor principal: um BAM esquecido aberto nao a distorce. */
    public record Resumo(int amostras, Long mediana, Long p90, Long media) {
    }

    /** Horarios brutos de um BAM, antes das regras. */
    record Marcos(LocalDateTime entrada, LocalDateTime triagem, LocalDateTime abertura, List<LocalDateTime> consultas,
            List<LocalDateTime> pedidos, List<LocalDateTime> pedidosLaboratorio, List<LocalDateTime> resultados,
            LocalDateTime finalizado, String destino) {
    }

    static Long minutos(LocalDateTime inicio, LocalDateTime fim) {
        if (inicio == null || fim == null || fim.isBefore(inicio)) return null;
        return Duration.between(inicio, fim).toMinutes();
    }

    /** Paciente foi embora: o "atendimento" gravado e a baixa do BAM, feita em lote horas depois. */
    private static boolean semConsulta(String destino) {
        String d = destino == null ? "" : destino.trim().toLowerCase(java.util.Locale.ROOT);
        return d.equals("desistencia") || d.equals("triagem cancelou");
    }

    static TempoPa calcular(int idbam, Marcos m) {
        LocalDateTime consulta = semConsulta(m.destino()) ? null : primeiroApos(m.consultas(), m.entrada());
        LocalDateTime abertura = m.abertura() != null && m.entrada() != null && !m.abertura().isBefore(m.entrada())
                ? m.abertura() : null;
        LocalDateTime medico = menor(menor(abertura, consulta), primeiroApos(m.pedidos(), m.entrada()));
        boolean medicoAbriuBam = medico != null && medico.equals(abertura);
        LocalDateTime laboratorio = primeiroApos(m.pedidosLaboratorio(), m.entrada());
        return new TempoPa(idbam, m.entrada(), m.triagem(), medico, medicoAbriuBam, primeiroApos(m.pedidos(), medico),
                laboratorio, primeiroApos(m.resultados(), laboratorio), m.finalizado(), m.destino());
    }

    public static Resumo resumir(Collection<TempoPa> tempos, Function<TempoPa, Long> etapa) {
        return resumir(tempos.stream().map(etapa).filter(java.util.Objects::nonNull).toList());
    }

    public static Resumo resumir(List<Long> minutos) {
        if (minutos.isEmpty()) return new Resumo(0, null, null, null);
        List<Long> ordenados = minutos.stream().sorted().toList();
        int n = ordenados.size();
        long mediana = n % 2 == 1 ? ordenados.get(n / 2)
                : Math.round((ordenados.get(n / 2 - 1) + ordenados.get(n / 2)) / 2.0);
        long p90 = ordenados.get((int) Math.ceil(n * 0.9) - 1);
        long media = Math.round(ordenados.stream().mapToLong(Long::longValue).average().orElse(0));
        return new Resumo(n, mediana, p90, media);
    }

    /** Menos de 30 medicoes ou de 5% dos atendimentos nao representa a unidade: o numero aparece, mas sem julgamento. */
    public static boolean amostraPequena(int amostras, long atendimentos) {
        return amostras > 0 && (amostras < 30 || amostras < atendimentos * 0.05);
    }

    private static LocalDateTime menor(LocalDateTime a, LocalDateTime b) {
        if (a == null) return b;
        return b == null || a.isBefore(b) ? a : b;
    }

    private static LocalDateTime primeiroApos(List<LocalDateTime> horas, LocalDateTime inicio) {
        if (inicio == null || horas == null) return null;
        return horas.stream().filter(h -> h != null && !h.isBefore(inicio)).min(LocalDateTime::compareTo).orElse(null);
    }

    /** BAMs de pronto atendimento da unidade no periodo, do mais recente para o mais antigo. */
    public Map<Integer, TempoPa> carregarPeriodo(LocalDate inicio, LocalDate fim, String unidade) {
        boolean filtrarUnidade = temUnidade(unidade);
        Query query = entityManager.createNativeQuery("SELECT b.idbam FROM bam b "
                + "LEFT JOIN registro r ON r.idregistro = b.registro_idregistro "
                + "WHERE b.data BETWEEN :inicio AND :fim AND " + SQL_FORA_AMBULATORIO
                + (filtrarUnidade ? " AND upper(b.unidade) = upper(:unidade)" : "")
                + " ORDER BY b.data DESC, b.hora DESC, b.idbam DESC")
                .setParameter("inicio", java.sql.Date.valueOf(inicio))
                .setParameter("fim", java.sql.Date.valueOf(fim))
                .setMaxResults(MAX_BAMS);
        if (filtrarUnidade) query.setParameter("unidade", unidade);
        List<Integer> ids = new ArrayList<>();
        for (Object id : query.getResultList()) ids.add(((Number) id).intValue());
        return carregar(ids, inicio, fim, unidade);
    }

    /** Marcos dos BAMs informados; o periodo e o da entrada deles e serve para ler o log de auditoria. */
    public Map<Integer, TempoPa> carregar(List<Integer> ids, LocalDate inicio, LocalDate fim, String unidade) {
        Map<Integer, TempoPa> resultado = new LinkedHashMap<>();
        if (ids.isEmpty()) return resultado;
        Map<Integer, LocalDateTime> aberturasLog = new HashMap<>();
        Map<Integer, Object[]> finalizacoesLog = new HashMap<>();
        // Finalizacao pode cair dias depois da entrada (observacao, BAM esquecido aberto).
        carregarLog(inicio, fim.plusDays(3), unidade, aberturasLog, finalizacoesLog);

        for (int i = 0; i < ids.size(); i += LOTE) {
            List<Integer> lote = ids.subList(i, Math.min(ids.size(), i + LOTE));
            Map<Integer, List<LocalDateTime>> consultas = new HashMap<>();
            Map<Integer, List<LocalDateTime>> pedidos = new HashMap<>();
            Map<Integer, List<LocalDateTime>> laboratorio = new HashMap<>();
            Map<Integer, List<LocalDateTime>> resultados = new HashMap<>();
            horas("SELECT nbam, CAST(data AS text), horaev FROM evolucaopaciente WHERE nbam IN (:ids)", lote, consultas);
            // A recepcao cria uma linha vazia em "atendimento" na entrada: so vale a preenchida pelo medico.
            horas("SELECT bam, CAST(data AS text), hora FROM atendimento WHERE bam IN (:ids) "
                    + "AND (COALESCE(TRIM(nomedomedico), '') <> '' OR COALESCE(TRIM(relato), '') <> '' "
                    + "OR COALESCE(TRIM(receita), '') <> '')", lote, consultas);
            horas("SELECT bam, data, hora FROM prescricao WHERE bam IN (:ids)", lote, pedidos);
            horas("SELECT bam, dt, hr FROM pedidomedico2 WHERE bam IN (:ids)", lote, pedidos);
            horas("SELECT bam, dt, hr FROM pedidomedico2 WHERE bam IN (:ids) AND TRIM(cod) LIKE '0202%'", lote, laboratorio);
            horas("SELECT bam, dt, hr FROM pedidoresultadolaboratorio WHERE bam IN (:ids)", lote, resultados);

            List<?> linhas = entityManager.createNativeQuery("SELECT b.idbam, CAST(b.data AS text), b.hora, "
                    + "CASE WHEN " + SQL_TRIAGEM_FEITA + " THEN a.data END, a.hora, "
                    + "b.atendimento_medico_em, t.finalizado_em, t.tipo_alta, b.tratamento_idtratamento "
                    + "FROM bam b LEFT JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao "
                    + "LEFT JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento WHERE b.idbam IN (:ids)")
                    .setParameter("ids", lote).getResultList();
            Map<Integer, Object[]> porId = new HashMap<>();
            for (Object linha : linhas) porId.put(((Number) ((Object[]) linha)[0]).intValue(), (Object[]) linha);

            for (Integer id : lote) {
                Object[] c = porId.get(id);
                if (c == null) continue;
                // Colunas V215/V216, gravadas em UTC pelo Hibernate e devolvidas por ele na hora local.
                // Nunca comparar estas colunas dentro do SQL: la elas estao 3 horas a frente.
                LocalDateTime abertura = menor(horaLocal(c[5]), aberturasLog.get(id));
                LocalDateTime finalizado = horaLocal(c[6]);
                String destino = c[7] == null ? "" : String.valueOf(c[7]);
                Object[] doLog = c[8] == null ? null : finalizacoesLog.get(((Number) c[8]).intValue());
                if (finalizado == null && doLog != null) {
                    finalizado = (LocalDateTime) doLog[0];
                    if (destino.isBlank()) destino = String.valueOf(doLog[1]);
                }
                resultado.put(id, calcular(id, new Marcos(dataHora(c[1], c[2]), dataHora(c[3], c[4]), abertura,
                        consultas.get(id), pedidos.get(id), laboratorio.get(id), resultados.get(id), finalizado, destino)));
            }
        }
        return resultado;
    }

    private void horas(String sql, List<Integer> ids, Map<Integer, List<LocalDateTime>> destino) {
        for (Object linha : entityManager.createNativeQuery(sql).setParameter("ids", ids).getResultList()) {
            Object[] c = (Object[]) linha;
            LocalDateTime quando = dataHora(c[1], c[2]);
            if (quando != null) destino.computeIfAbsent(((Number) c[0]).intValue(), k -> new ArrayList<>()).add(quando);
        }
    }

    // O log de auditoria (data + hora local) cobre os BAMs anteriores as colunas V215/V216. "nirfinalizou"
    // fica de fora: e o NIR fechando (e o id da URL e o BAM, nao o tratamento).
    private void carregarLog(LocalDate inicio, LocalDate fim, String unidade, Map<Integer, LocalDateTime> aberturas,
            Map<Integer, Object[]> finalizacoes) {
        try {
            boolean filtrarUnidade = temUnidade(unidade);
            Query query = entityManager.createNativeQuery("SELECT evento, CAST(data AS text), CAST(hora AS text) FROM logs "
                    + "WHERE data BETWEEN :inicio AND :fim" + (filtrarUnidade ? " AND upper(unidade) = upper(:unidade)" : "")
                    + " AND (evento LIKE '%/em-atendimento/true%' OR evento LIKE '%POST /tratamento/%/alta/%')")
                    .setParameter("inicio", java.sql.Date.valueOf(inicio))
                    .setParameter("fim", java.sql.Date.valueOf(fim));
            if (filtrarUnidade) query.setParameter("unidade", unidade);
            for (Object linha : query.getResultList()) {
                Object[] c = (Object[]) linha;
                LocalDateTime quando = dataHora(c[1], c[2]);
                if (quando == null || c[0] == null) continue;
                Matcher m = LOG_ABERTURA.matcher(String.valueOf(c[0]));
                if (m.find()) {
                    aberturas.merge(Integer.valueOf(m.group(1)), quando, TemposPaService::menor);
                    continue;
                }
                m = LOG_FINALIZACAO.matcher(String.valueOf(c[0]));
                if (m.find() && !"nirfinalizou".equals(m.group(2))) {
                    finalizacoes.merge(Integer.valueOf(m.group(1)), new Object[] { quando, m.group(2) },
                            (a, b) -> ((LocalDateTime) a[0]).isBefore((LocalDateTime) b[0]) ? a : b);
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Tempos da PA: falha ao ler os marcos do log de auditoria", e);
        }
    }

    private static boolean temUnidade(String unidade) {
        return unidade != null && !unidade.isBlank() && !"TODAS".equalsIgnoreCase(unidade);
    }

    private static LocalDateTime horaLocal(Object valor) {
        if (valor instanceof LocalDateTime l) return l;
        if (valor instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        return null;
    }

    /** Data em texto (aaaa-MM-dd, aaaa/MM/dd ou dd/MM/aaaa) + hora. Sem hora valida nao ha marco: 00:00 inventaria um tempo. */
    static LocalDateTime dataHora(Object data, Object hora) {
        if (data == null || hora == null) return null;
        String d = String.valueOf(data).trim();
        String h = String.valueOf(hora).trim();
        if (d.length() < 10 || h.isEmpty()) return null;
        d = d.substring(0, 10).replace('/', '-');
        try {
            LocalDate dia = d.charAt(4) == '-' ? LocalDate.parse(d)
                    : LocalDate.parse(d, DateTimeFormatter.ofPattern("dd-MM-uuuu"));
            LocalTime horario = LocalTime.parse(h.length() > 8 ? h.substring(0, 8) : h,
                    DateTimeFormatter.ofPattern("H:mm[:ss]"));
            return LocalDateTime.of(dia, horario);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
