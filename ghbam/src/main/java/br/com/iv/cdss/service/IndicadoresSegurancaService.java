package br.com.iv.cdss.service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * Indicadores de seguranca do paciente da unidade da sessao, a partir do que o
 * GHBAM registra: administracao no horario, overrides de alerta critico, ciencia
 * de valor critico, passagem de plantao recebida, dispositivos-dia e paciente-dia.
 * So leitura; cada bloco e calculado de forma independente (falha num bloco nao
 * derruba os demais).
 */
@ApplicationScoped
public class IndicadoresSegurancaService {
    static final int TOLERANCIA_MIN = 30;

    @Inject
    EntityManager em;

    @Inject
    DispositivoInvasivoService dispositivoService;

    public Map<String, Object> montar(String inicio, String fim, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        LocalDate[] periodo = periodo(inicio, fim);
        LocalDate de = periodo[0];
        LocalDate ate = periodo[1];
        String unidade = usuario.unidade().trim();
        LocalDateTime ini = de.atStartOfDay();
        LocalDateTime fimExclusivo = ate.plusDays(1).atStartOfDay();

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", unidade);
        r.put("inicio", de);
        r.put("fim", ate);
        r.put("administracaoNoHorario", bloco(() -> administracaoNoHorario(unidade, ini, fimExclusivo)));
        r.put("alertasCriticos", bloco(() -> overrides(unidade, ini, fimExclusivo)));
        r.put("passagemPlantao", bloco(() -> passagens(unidade, ini, fimExclusivo)));
        Object pacientesDia = bloco(() -> Map.of("valor", pacientesDia(unidade, de, ate, LocalDate.now()),
                "nota", "Estimado pela internacao (diainternacao) ate a alta (datadaacao) ou hoje."));
        r.put("pacientesDia", pacientesDia);
        r.put("dispositivos", bloco(() -> dispositivos(de, ate, usuario, pacientesDia)));
        return r;
    }

    private static LocalDate[] periodo(String inicio, String fim) {
        LocalDate de;
        LocalDate ate;
        try {
            de = LocalDate.parse(inicio == null ? "" : inicio.trim());
            ate = LocalDate.parse(fim == null ? "" : fim.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Periodo invalido; use aaaa-mm-dd.");
        }
        if (ate.isBefore(de) || ChronoUnit.DAYS.between(de, ate) > 366) {
            throw new IllegalArgumentException("Periodo invalido (maximo de um ano).");
        }
        return new LocalDate[] { de, ate };
    }

    static final int LIMITE_DETALHE = 200;

    /**
     * Pacientes por tras de cada indicador (so leitura, mesma unidade e mesmo periodo).
     * tipo: atrasadas | passagens | alertas | criticos | reconciliacao.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> detalhe(String tipo, String inicio, String fim, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        LocalDate[] periodo = periodo(inicio, fim);
        String unidade = usuario.unidade().trim();
        LocalDateTime ini = periodo[0].atStartOfDay();
        LocalDateTime fimEx = periodo[1].plusDays(1).atStartOfDay();
        String t = tipo == null ? "" : tipo.trim().toLowerCase();
        // Cada linha: idbam, titulo, detalhe, quando, responsavel.
        List<Object[]> base = new ArrayList<>();
        long total;
        switch (t) {
            case "atrasadas" -> {
                List<Object[]> linhas = em.createNativeQuery(
                        "select a.idbam, a.aprazado_em, a.horario_aprazado, a.checado_em, a.checado_por, "
                                + "(select string_agg(distinct i.medicamento, ', ') from prescricao_item_estruturado i "
                                + "where i.idprescricao = a.idprescricao) "
                                + "from prescricao_aprazamento_checagem a "
                                + "where a.checado = true and a.checado_em >= :ini and a.checado_em < :fim "
                                + "and a.idbam in (select n.nbam from novointernado n where n.unidade = :unidade)")
                        .setParameter("ini", ini).setParameter("fim", fimEx).setParameter("unidade", unidade)
                        .getResultList();
                List<Object[]> atrasadas = new ArrayList<>();
                for (Object[] l : linhas) {
                    LocalDateTime checado = dataHora(l[3]);
                    LocalDateTime previsto = PlantaoEnfermagemService.horarioPrevisto(dataHora(l[1]), (String) l[2]);
                    if (previsto == null || checado == null
                            || !"ATRASADA".equals(classificarChecagem(dataHora(l[1]), (String) l[2], checado))) continue;
                    long atraso = ChronoUnit.MINUTES.between(previsto, checado);
                    atrasadas.add(new Object[] { l[0], l[5] == null ? "Medicamento" : l[5],
                            "Previsto " + previsto.toLocalTime().withSecond(0).withNano(0) + " · checado com "
                                    + atraso + " min de atraso",
                            checado, l[4], atraso });
                }
                atrasadas.sort((x, y) -> Long.compare((Long) y[5], (Long) x[5]));
                total = atrasadas.size();
                atrasadas.stream().limit(LIMITE_DETALHE).forEach(x -> base.add(x));
            }
            case "passagens" -> {
                List<Object[]> linhas = em.createNativeQuery(
                        "select p.idbam, p.situacao, p.entregue_por, p.entregue_em from passagem_plantao p "
                                + "where p.unidade = :unidade and p.recebido_em is null "
                                + "and p.entregue_em >= :ini and p.entregue_em < :fim order by p.entregue_em desc")
                        .setParameter("unidade", unidade).setParameter("ini", ini).setParameter("fim", fimEx)
                        .getResultList();
                total = linhas.size();
                for (Object[] l : linhas.stream().limit(LIMITE_DETALHE).toList()) {
                    base.add(new Object[] { l[0], "Passagem sem recebimento", resumo((String) l[1]), dataHora(l[3]), l[2] });
                }
            }
            case "alertas", "criticos", "reconciliacao" -> {
                String filtro = switch (t) {
                    case "criticos" -> "o.modulo_origem = :mod";
                    case "reconciliacao" -> "o.modulo_origem = :mod";
                    default -> "coalesce(o.modulo_origem, '-') not in (:m1, :m2, :m3)";
                };
                var q = em.createNativeQuery(
                        "select o.idbam, o.alerta_codigo, o.justificativa, o.criado_em, o.usuario_nome "
                                + "from cdss_alerta_override o where o.unidade = :unidade "
                                + "and o.criado_em >= :ini and o.criado_em < :fim and " + filtro
                                + " order by o.criado_em desc")
                        .setParameter("unidade", unidade).setParameter("ini", ini).setParameter("fim", fimEx);
                if ("criticos".equals(t)) {
                    q.setParameter("mod", ResultadoCriticoService.MODULO);
                } else if ("reconciliacao".equals(t)) {
                    q.setParameter("mod", ReconciliacaoMedicamentosService.MODULO);
                } else {
                    q.setParameter("m1", ResultadoCriticoService.MODULO)
                            .setParameter("m2", ReconciliacaoMedicamentosService.MODULO)
                            .setParameter("m3", RespostaRapidaService.MODULO);
                }
                List<Object[]> linhas = q.getResultList();
                total = linhas.size();
                for (Object[] l : linhas.stream().limit(LIMITE_DETALHE).toList()) {
                    base.add(new Object[] { l[0], l[1] == null ? "-" : l[1], resumo((String) l[2]), dataHora(l[3]), l[4] });
                }
            }
            default -> throw new IllegalArgumentException("Indicador invalido.");
        }
        List<Integer> bams = base.stream().map(x -> x[0]).filter(x -> x instanceof Number)
                .map(x -> ((Number) x).intValue()).distinct().toList();
        Map<Integer, Object[]> pacientes = pacientesDosBams(bams);
        List<Map<String, Object>> itens = new ArrayList<>();
        for (Object[] x : base) {
            Object[] pac = x[0] instanceof Number n ? pacientes.get(n.intValue()) : null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idbam", x[0]);
            m.put("paciente", pac == null ? null : pac[1]);
            m.put("prontuario", pac == null ? null : pac[2]);
            m.put("local", pac == null ? null : montarLocal(pac[3], pac[4]));
            m.put("titulo", x[1]);
            m.put("detalhe", x[2]);
            m.put("quando", x[3] == null ? null : x[3].toString());
            m.put("responsavel", x[4]);
            itens.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("tipo", t);
        r.put("total", total);
        r.put("exibidos", itens.size());
        r.put("itens", itens);
        return r;
    }

    private static String resumo(String texto) {
        if (texto == null) return "";
        String t = texto.trim().replaceAll("\\s+", " ");
        return t.length() > 220 ? t.substring(0, 217) + "..." : t;
    }

    private static String montarLocal(Object setor, Object leito) {
        String a = setor == null ? "" : setor.toString().trim();
        String b = leito == null ? "" : leito.toString().trim();
        return (a + " " + b).trim();
    }

    @SuppressWarnings("unchecked")
    private Map<Integer, Object[]> pacientesDosBams(List<Integer> bams) {
        Map<Integer, Object[]> r = new LinkedHashMap<>();
        if (bams.isEmpty()) return r;
        List<Object[]> linhas = em.createNativeQuery(
                "select distinct on (b.idbam) b.idbam, p.nome, p.prontuario, s.setor, l.local from bam b"
                        + " join pacientes p on p.idpaciente = b.paciente_idpaciente"
                        + " left join novointernado n on n.nbam = b.idbam"
                        + " left join setorcenso s on s.idsetorcenso = n.setor_idsetorcenso"
                        + " left join localcenso l on l.idsetorlocalcenso = n.local_idsetorlocalcenso"
                        + " where b.idbam in (:bams) order by b.idbam, coalesce(n.alta, false)")
                .setParameter("bams", bams).getResultList();
        for (Object[] l : linhas) r.put(((Number) l[0]).intValue(), l);
        return r;
    }

    private Object bloco(Supplier<Object> calculo) {
        try {
            return calculo.get();
        } catch (RuntimeException e) {
            return Map.of("erro", "Indicador indisponivel: " + e.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> administracaoNoHorario(String unidade, LocalDateTime ini, LocalDateTime fim) {
        List<Object[]> linhas = em.createNativeQuery(
                "select a.aprazado_em, a.horario_aprazado, a.checado_em from prescricao_aprazamento_checagem a "
                        + "where a.checado = true and a.checado_em >= :ini and a.checado_em < :fim "
                        + "and a.idbam in (select n.nbam from novointernado n where n.unidade = :unidade)")
                .setParameter("ini", ini).setParameter("fim", fim).setParameter("unidade", unidade)
                .getResultList();
        int noHorario = 0;
        int atrasadas = 0;
        int semReferencia = 0;
        for (Object[] l : linhas) {
            String classe = classificarChecagem(dataHora(l[0]), (String) l[1], dataHora(l[2]));
            switch (classe) {
                case "NO_HORARIO" -> noHorario++;
                case "ATRASADA" -> atrasadas++;
                default -> semReferencia++;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checagens", linhas.size());
        m.put("noHorario", noHorario);
        m.put("atrasadas", atrasadas);
        m.put("semReferencia", semReferencia);
        m.put("percentualNoHorario", percentual(noHorario, noHorario + atrasadas));
        m.put("toleranciaMinutos", TOLERANCIA_MIN);
        return m;
    }

    /** NO_HORARIO (ate 30 min apos o aprazado, ou antes), ATRASADA, ou SEM_REFERENCIA. */
    static String classificarChecagem(LocalDateTime aprazadoEm, String horario, LocalDateTime checadoEm) {
        LocalDateTime previsto = PlantaoEnfermagemService.horarioPrevisto(aprazadoEm, horario);
        if (previsto == null || checadoEm == null) return "SEM_REFERENCIA";
        return checadoEm.isAfter(previsto.plusMinutes(TOLERANCIA_MIN)) ? "ATRASADA" : "NO_HORARIO";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> overrides(String unidade, LocalDateTime ini, LocalDateTime fim) {
        List<Object[]> linhas = em.createNativeQuery(
                "select coalesce(o.modulo_origem, '-'), coalesce(o.alerta_codigo, '-'), count(*) "
                        + "from cdss_alerta_override o where o.unidade = :unidade and o.criado_em >= :ini and o.criado_em < :fim "
                        + "group by 1, 2 order by 3 desc")
                .setParameter("unidade", unidade).setParameter("ini", ini).setParameter("fim", fim)
                .getResultList();
        long overridesPrescricao = 0;
        long cienciasCritico = 0;
        long reconciliacoes = 0;
        long cienciasRespostaRapida = 0;
        List<Map<String, Object>> principais = new ArrayList<>();
        for (Object[] l : linhas) {
            String modulo = (String) l[0];
            String codigo = (String) l[1];
            long qtd = ((Number) l[2]).longValue();
            if (ResultadoCriticoService.MODULO.equals(modulo)) {
                cienciasCritico += qtd;
            } else if (ReconciliacaoMedicamentosService.MODULO.equals(modulo)) {
                reconciliacoes += qtd;
            } else if (RespostaRapidaService.MODULO.equals(modulo)) {
                // Ciencia do NEWS2 nao e override de prescricao (cada afericao tem codigo proprio).
                cienciasRespostaRapida += qtd;
            } else {
                overridesPrescricao += qtd;
                if (principais.size() < 5) {
                    principais.add(Map.of("codigo", codigo, "quantidade", qtd));
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("overridesComJustificativa", overridesPrescricao);
        m.put("principaisAlertasSobrepostos", principais);
        m.put("cienciasValorCritico", cienciasCritico);
        m.put("decisoesReconciliacao", reconciliacoes);
        m.put("cienciasRespostaRapida", cienciasRespostaRapida);
        return m;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> passagens(String unidade, LocalDateTime ini, LocalDateTime fim) {
        Object[] l = (Object[]) em.createNativeQuery(
                "select count(*), count(p.recebido_em) from passagem_plantao p "
                        + "where p.unidade = :unidade and p.entregue_em >= :ini and p.entregue_em < :fim")
                .setParameter("unidade", unidade).setParameter("ini", ini).setParameter("fim", fim)
                .getSingleResult();
        long total = ((Number) l[0]).longValue();
        long recebidas = ((Number) l[1]).longValue();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("registradas", total);
        m.put("recebidas", recebidas);
        m.put("percentualRecebidas", percentual(recebidas, total));
        return m;
    }

    @SuppressWarnings("unchecked")
    long pacientesDia(String unidade, LocalDate de, LocalDate ate, LocalDate hoje) {
        List<Object[]> linhas = em.createNativeQuery(
                "select n.nbam, min(n.diainternacao), bool_or(n.alta), max(n.datadaacao) from novointernado n "
                        + "where n.unidade = :unidade and n.diainternacao is not null and n.diainternacao <= :ate "
                        + "group by n.nbam")
                .setParameter("unidade", unidade).setParameter("ate", ate)
                .getResultList();
        long total = 0;
        for (Object[] l : linhas) {
            LocalDate entrada = data(l[1]);
            boolean alta = Boolean.TRUE.equals(l[2]);
            LocalDate saida = alta ? data(l[3]) : null;
            if (alta && saida == null) continue; // alta sem data: nao da para estimar
            total += diasInternado(entrada, saida, de, ate, hoje);
        }
        return total;
    }

    /** Dias-calendario de internacao dentro de [de, ate]; o dia da alta nao conta. */
    static long diasInternado(LocalDate entrada, LocalDate saida, LocalDate de, LocalDate ate, LocalDate hoje) {
        if (entrada == null) return 0;
        LocalDate inicio = entrada.isAfter(de) ? entrada : de;
        LocalDate ultimo = saida == null ? hoje : saida.minusDays(1);
        LocalDate fim = ultimo.isBefore(ate) ? ultimo : ate;
        return fim.isBefore(inicio) ? 0 : ChronoUnit.DAYS.between(inicio, fim) + 1;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> dispositivos(LocalDate de, LocalDate ate, AuthenticatedUser usuario, Object pacientesDia) {
        Map<String, Object> base = dispositivoService.indicadores(de.toString(), ate.toString(), usuario);
        Long pd = null;
        if (pacientesDia instanceof Map<?, ?> m && m.get("valor") instanceof Number n) {
            pd = n.longValue();
        }
        List<Map<String, Object>> tipos = new ArrayList<>();
        for (Map<String, Object> t : (List<Map<String, Object>>) base.get("tipos")) {
            Map<String, Object> linha = new LinkedHashMap<>(t);
            long dd = ((Number) t.get("dispositivosDia")).longValue();
            linha.put("taxaUtilizacao", pd == null || pd == 0 ? null : Math.round(dd * 1000.0 / pd) / 1000.0);
            tipos.add(linha);
        }
        return Map.of("tipos", tipos);
    }

    private static Double percentual(long parte, long total) {
        return total == 0 ? null : Math.round(parte * 1000.0 / total) / 10.0;
    }

    private static LocalDateTime dataHora(Object v) {
        if (v instanceof Timestamp t) return t.toLocalDateTime();
        if (v instanceof LocalDateTime l) return l;
        return null;
    }

    private static LocalDate data(Object v) {
        if (v instanceof Date d) return d.toLocalDate();
        if (v instanceof LocalDate l) return l;
        if (v instanceof Timestamp t) return t.toLocalDateTime().toLocalDate();
        if (v instanceof LocalDateTime l) return l.toLocalDate();
        return null;
    }
}
