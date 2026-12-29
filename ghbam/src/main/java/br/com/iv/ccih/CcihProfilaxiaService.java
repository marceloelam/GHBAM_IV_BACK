package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Profilaxia antimicrobiana cirurgica: le o preparo do centro cirurgico (indicacao, antibiotico e hora da dose),
 * a hora da incisao (cirurgia_tempo.inicio_cirurgia) e as dispensacoes de antimicrobiano do paciente, e mostra
 * por mes o momento da dose e a duracao. A CCIH revisa os casos prolongados (ccih_profilaxia_revisao).
 */
@ApplicationScoped
public class CcihProfilaxiaService {

    /** Antimicrobiano dispensado entre 48 h e 12 h antes do inicio: tratamento em curso, nao profilaxia. */
    private static final int ANTES_DE_HORAS = 48;
    private static final int ANTES_ATE_HORAS = 12;

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    CcihIscService isc;

    // Fim estimado quando a CCIH nao informa: incisao + 1 hora (duracao tipica da cesariana).

    private static LocalDateTime dt(Object o) {
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (o instanceof LocalDateTime d) return d;
        if (o instanceof java.sql.Date d) return d.toLocalDate().atStartOfDay();
        if (o instanceof LocalDate d) return d.atStartOfDay();
        return null;
    }

    private static Integer inteiro(Object o) {
        return o == null ? null : ((Number) o).intValue();
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(evento.length() > 250 ? evento.substring(0, 250) : evento);
        logService.salvarLogAsync(log);
    }

    private static YearMonth competencia(String comp) {
        try {
            YearMonth ym = YearMonth.parse(comp == null ? "" : comp.trim());
            if (ym.isAfter(YearMonth.now())) throw new IllegalArgumentException("Competencia no futuro.");
            return ym;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Competencia invalida; use aaaa-mm.");
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> listar(String comp, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(comp);
        List<Object[]> linhas = em.createNativeQuery("""
                SELECT a.idcirurgia, a.numero, a.idbam, a.idpaciente, a.nomepaciente,
                       t.inicio_cirurgia, t.fim_cirurgia, a.data_prevista,
                       (SELECT string_agg(p.descricao, '||' ORDER BY p.principal DESC, p.idprocedimento)
                          FROM cirurgia_procedimento p WHERE p.idcirurgia = a.idcirurgia) AS procs,
                       pr.antibiotico_indicado, pr.antibiotico_nome, pr.antibiotico_em,
                       r.classificacao, r.observacao, r.revisado_por, r.revisado_em,
                       CAST(NULL AS BIGINT) AS vig, 'CENTRO_CIRURGICO' AS origem, CAST(NULL AS VARCHAR) AS regpor,
                       CAST(NULL AS TEXT) AS regobs
                FROM cirurgia_agendamento a
                LEFT JOIN cirurgia_tempo t ON t.idcirurgia = a.idcirurgia
                LEFT JOIN cirurgia_preparo pr ON pr.idcirurgia = a.idcirurgia
                LEFT JOIN ccih_profilaxia_revisao r ON r.idcirurgia = a.idcirurgia
                WHERE UPPER(TRIM(a.unidade)) = UPPER(:un) AND a.status = 'ENCERRADA'
                  AND CAST(COALESCE(t.inicio_cirurgia, t.fim_cirurgia, a.data_prevista) AS date) BETWEEN :de AND :ate
                ORDER BY COALESCE(t.inicio_cirurgia, t.fim_cirurgia, a.data_prevista) DESC, a.idcirurgia DESC""")
                .setParameter("un", un).setParameter("de", ym.atDay(1)).setParameter("ate", ym.atEndOfMonth())
                .getResultList();
        // Cirurgias obrigatorias que vieram do faturamento (ex.: cesariana): a CCIH registra a profilaxia.
        isc.garantirCarga(un);
        List<Object[]> fat = em.createNativeQuery("""
                SELECT CAST(NULL AS INTEGER), CAST(NULL AS VARCHAR), v.idbam, v.idpaciente, v.nomepaciente,
                       g.incisao_em, COALESCE(g.fim_em, g.incisao_em + INTERVAL '1 hour'), v.data_cirurgia,
                       v.procedimento, g.indicado, g.antibiotico, g.dose_em,
                       r.classificacao, r.observacao, r.revisado_por, r.revisado_em,
                       v.id, 'FATURAMENTO', g.registrado_por, g.observacao
                FROM ccih_isc_vigilancia v
                LEFT JOIN ccih_profilaxia_registro g ON g.vigilancia_id = v.id
                LEFT JOIN ccih_profilaxia_revisao r ON r.vigilancia_id = v.id
                WHERE v.unidade = :un AND v.origem = 'FATURAMENTO' AND v.idcirurgia IS NULL
                  AND v.data_cirurgia BETWEEN :de AND :ate
                ORDER BY v.data_cirurgia DESC, v.id DESC""")
                .setParameter("un", un).setParameter("de", ym.atDay(1)).setParameter("ate", ym.atEndOfMonth())
                .getResultList();
        linhas = new ArrayList<>(linhas);
        linhas.addAll(fat);
        linhas.sort((x, y) -> {
            LocalDateTime a = dt(x[5]) != null ? dt(x[5]) : dt(x[7]);
            LocalDateTime b = dt(y[5]) != null ? dt(y[5]) : dt(y[7]);
            if (a == null || b == null) return a == null ? (b == null ? 0 : 1) : -1;
            return b.compareTo(a);
        });

        Map<Integer, List<LocalDateTime>> dispensas = dispensacoes(linhas);

        List<Map<String, Object>> itens = new ArrayList<>();
        Map<String, Long> momentos = new LinkedHashMap<>();
        CcihProfilaxiaRules.MOMENTOS.keySet().forEach(k -> momentos.put(k, 0L));
        Map<String, Long> porAntibiotico = new TreeMap<>();
        long indicadas = 0, comRegistro = 0, avaliadasDuracao = 0, prolongadas = 0, aRevisar = 0;
        for (Object[] l : linhas) {
            LocalDateTime inicio = dt(l[5]);
            LocalDateTime fim = dt(l[6]);
            String procs = str(l[8]);
            String procedimento = procs == null ? null : procs.split("\\|\\|")[0];
            Boolean indicado = l[9] == null ? null : (Boolean) l[9];
            String antibiotico = str(l[10]);
            LocalDateTime dose = dt(l[11]);
            String revisao = str(l[12]);

            String momento = CcihProfilaxiaRules.momento(indicado, antibiotico, dose, inicio);
            momentos.merge(momento, 1L, Long::sum);
            if (indicado != null) comRegistro++;
            if (Boolean.TRUE.equals(indicado)) {
                indicadas++;
                if (antibiotico != null) porAntibiotico.merge(antibiotico.toUpperCase(java.util.Locale.ROOT), 1L, Long::sum);
            }

            int limite = CcihProfilaxiaRules.limiteHoras(procs);
            String duracao = null;
            Integer pac = inteiro(l[3]);
            if (Boolean.TRUE.equals(indicado) && dose != null && inicio != null) {
                List<LocalDateTime> ds = pac == null ? List.of() : dispensas.getOrDefault(pac, List.of());
                LocalDateTime antesDe = inicio.minusHours(ANTES_DE_HORAS);
                LocalDateTime antesAte = inicio.minusHours(ANTES_ATE_HORAS);
                boolean antes = ds.stream().anyMatch(d -> !d.isBefore(antesDe) && d.isBefore(antesAte));
                duracao = CcihProfilaxiaRules.duracao(fim, limite, antes, ds);
            }
            // O parecer da CCIH prevalece sobre o calculo.
            String duracaoFinal = duracao;
            if ("TRATAMENTO".equals(revisao)) duracaoFinal = CcihProfilaxiaRules.EM_TRATAMENTO;
            else if ("ADEQUADA".equals(revisao) && duracao != null) duracaoFinal = CcihProfilaxiaRules.DURACAO_ADEQUADA;
            else if ("PROLONGADA_CONFIRMADA".equals(revisao) && duracao != null) duracaoFinal = CcihProfilaxiaRules.DURACAO_PROLONGADA;
            if (duracaoFinal != null && !CcihProfilaxiaRules.EM_TRATAMENTO.equals(duracaoFinal)) {
                avaliadasDuracao++;
                if (CcihProfilaxiaRules.DURACAO_PROLONGADA.equals(duracaoFinal)) {
                    prolongadas++;
                    if (revisao == null) aRevisar++;
                }
            }

            boolean problema = Boolean.TRUE.equals(indicado) && !CcihProfilaxiaRules.NO_TEMPO.equals(momento)
                    || indicado == null
                    || CcihProfilaxiaRules.DURACAO_PROLONGADA.equals(duracaoFinal);

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idcirurgia", inteiro(l[0]));
            m.put("vigilanciaId", l[16] == null ? null : ((Number) l[16]).longValue());
            m.put("origem", str(l[17]));
            m.put("registradoPor", str(l[18]));
            m.put("registroObservacao", str(l[19]));
            m.put("numero", str(l[1]));
            m.put("idbam", inteiro(l[2]));
            m.put("paciente", str(l[4]));
            m.put("procedimento", procedimento);
            m.put("inicio", inicio);
            m.put("fim", fim);
            m.put("data", inicio != null ? inicio.toLocalDate() : fim != null ? fim.toLocalDate() : l[7] == null ? null : dt(l[7]).toLocalDate());
            m.put("indicado", indicado);
            m.put("antibiotico", antibiotico);
            m.put("dose", dose);
            m.put("minutosAntes", dose != null && inicio != null ? java.time.Duration.between(dose, inicio).toMinutes() : null);
            m.put("janela", CcihProfilaxiaRules.janelaMinutos(antibiotico));
            m.put("momento", momento);
            m.put("limiteHoras", limite);
            m.put("duracaoCalculada", duracao);
            m.put("duracao", duracaoFinal);
            m.put("revisao", revisao);
            m.put("revisaoObservacao", str(l[13]));
            m.put("revisadoPor", str(l[14]));
            m.put("revisadoEm", dt(l[15]));
            m.put("problema", problema);
            itens.add(m);
        }

        long total = linhas.size();
        Map<String, Object> ind = new LinkedHashMap<>();
        ind.put("cirurgias", total);
        ind.put("comRegistro", comRegistro);
        ind.put("registro", CcihProfilaxiaRules.percentual(comRegistro, total));
        ind.put("indicadas", indicadas);
        ind.put("noTempo", momentos.get(CcihProfilaxiaRules.NO_TEMPO));
        ind.put("momentoAdequado", CcihProfilaxiaRules.percentual(momentos.get(CcihProfilaxiaRules.NO_TEMPO), indicadas));
        ind.put("avaliadasDuracao", avaliadasDuracao);
        ind.put("prolongadas", prolongadas);
        ind.put("suspensaNoPrazo", CcihProfilaxiaRules.percentual(avaliadasDuracao - prolongadas, avaliadasDuracao));
        ind.put("aRevisar", aRevisar);
        ind.put("momentos", momentos);
        ind.put("porAntibiotico", porAntibiotico);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("competencia", ym.toString());
        r.put("indicadores", ind);
        r.put("itens", itens);
        log(un, "CCIH: consultou profilaxia cirurgica " + ym + " (" + itens.size() + " cirurgias) - por matricula " + u.matricula());
        return r;
    }

    /** Datas das dispensacoes de antimicrobiano por paciente, do periodo das cirurgias (com folga). */
    private Map<Integer, List<LocalDateTime>> dispensacoes(List<Object[]> linhas) {
        Map<Integer, List<LocalDateTime>> r = new HashMap<>();
        List<Long> pacs = new ArrayList<>();
        LocalDateTime de = null;
        LocalDateTime ate = null;
        for (Object[] l : linhas) {
            Integer pac = inteiro(l[3]);
            LocalDateTime ini = dt(l[5]);
            LocalDateTime fim = dt(l[6]);
            if (pac == null || pac <= 0 || ini == null) continue;
            if (!pacs.contains(pac.longValue())) pacs.add(pac.longValue());
            if (de == null || ini.isBefore(de)) de = ini;
            LocalDateTime f = fim == null ? ini : fim;
            if (ate == null || f.isAfter(ate)) ate = f;
        }
        if (pacs.isEmpty()) return r;
        List<Object[]> ds = em.createQuery("""
                select d.pacienteId, d.dataHora
                from PharmaciaDispensacao d join d.lote l join l.produto p
                where d.pacienteId in :pacs and d.dataHora between :de and :ate
                  and p.antimicrobiano = true and d.ativo = true""", Object[].class)
                .setParameter("pacs", pacs)
                .setParameter("de", de.minusHours(ANTES_DE_HORAS))
                .setParameter("ate", ate.plusHours(48 + 72 + 1))
                .getResultList();
        for (Object[] d : ds) {
            LocalDateTime quando = dt(d[1]);
            if (d[0] == null || quando == null) continue;
            r.computeIfAbsent(((Number) d[0]).intValue(), k -> new ArrayList<>()).add(quando);
        }
        return r;
    }

    @Transactional
    public Map<String, Object> revisar(Integer idcirurgia, Map<String, Object> payload, AuthenticatedUser u) {
        return revisar(idcirurgia, null, payload, u);
    }

    @Transactional
    public Map<String, Object> revisarVigilancia(Long vigilanciaId, Map<String, Object> payload, AuthenticatedUser u) {
        return revisar(null, vigilanciaId, payload, u);
    }

    private Map<String, Object> revisar(Integer idcirurgia, Long vigilanciaId, Map<String, Object> payload, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        if (idcirurgia == null && vigilanciaId == null) throw new IllegalArgumentException("Cirurgia nao informada.");
        Object existe = idcirurgia != null
                ? em.createNativeQuery("""
                        SELECT COUNT(*) FROM cirurgia_agendamento a
                        WHERE a.idcirurgia = :id AND UPPER(TRIM(a.unidade)) = UPPER(:un)""")
                        .setParameter("id", idcirurgia).setParameter("un", un).getSingleResult()
                : em.createNativeQuery("SELECT COUNT(*) FROM ccih_isc_vigilancia v WHERE v.id = :id AND v.unidade = :un")
                        .setParameter("id", vigilanciaId).setParameter("un", un).getSingleResult();
        if (((Number) existe).longValue() == 0) throw new IllegalArgumentException("Cirurgia nao encontrada nesta unidade.");
        String chave = idcirurgia != null ? "idcirurgia" : "vigilancia_id";
        Object id = idcirurgia != null ? idcirurgia : vigilanciaId;
        String classificacao = payload == null || payload.get("classificacao") == null ? null : String.valueOf(payload.get("classificacao")).trim();
        String obs = payload == null || payload.get("observacao") == null ? null : String.valueOf(payload.get("observacao")).trim();
        if (classificacao == null || classificacao.isEmpty()) {
            em.createNativeQuery("DELETE FROM ccih_profilaxia_revisao WHERE " + chave + " = :id").setParameter("id", id).executeUpdate();
            log(un, "CCIH: profilaxia cirurgica, revisao removida (" + chave + " " + id + ") - por matricula " + u.matricula());
            return Map.of(chave, id, "classificacao", "");
        }
        if (!CcihProfilaxiaRules.REVISOES.containsKey(classificacao)) throw new IllegalArgumentException("Classificacao invalida.");
        if ("TRATAMENTO".equals(classificacao) && (obs == null || obs.length() < 10)) {
            throw new IllegalArgumentException("Descreva a infeccao tratada (minimo 10 caracteres).");
        }
        String nome = u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
        em.createNativeQuery("""
                INSERT INTO ccih_profilaxia_revisao (unidade, """ + chave + """
                , classificacao, observacao, revisado_por,
                                                     revisado_por_matricula, revisado_em)
                VALUES (:un, :id, :cl, :obs, :por, :mat, :agora)
                ON CONFLICT (""" + chave + """
                ) DO UPDATE SET classificacao = EXCLUDED.classificacao, observacao = EXCLUDED.observacao,
                       revisado_por = EXCLUDED.revisado_por, revisado_por_matricula = EXCLUDED.revisado_por_matricula,
                       revisado_em = EXCLUDED.revisado_em""")
                .setParameter("un", un).setParameter("id", id).setParameter("cl", classificacao)
                .setParameter("obs", obs == null || obs.isEmpty() ? null : obs.length() > 1000 ? obs.substring(0, 1000) : obs)
                .setParameter("por", nome.length() > 120 ? nome.substring(0, 120) : nome).setParameter("mat", u.matricula())
                .setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH: profilaxia cirurgica (" + chave + " " + id + ") revisada como " + classificacao.toLowerCase()
                + " - por matricula " + u.matricula());
        return Map.of(chave, id, "classificacao", classificacao);
    }

    private static LocalDateTime dataHora(Map<String, Object> p, String chave, String campo) {
        Object v = p == null ? null : p.get(chave);
        if (v == null || String.valueOf(v).isBlank()) return null;
        try {
            return LocalDateTime.parse(String.valueOf(v).trim().replace(' ', 'T').substring(0, 16));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(campo + " invalida; use aaaa-mm-ddThh:mm.");
        }
    }

    /**
     * Profilaxia registrada pela CCIH (folha de anestesia) numa cirurgia que veio do faturamento.
     * Com indicacao, exige antimicrobiano, hora da dose e hora da incisao no dia da cirurgia (ou vizinho).
     */
    @Transactional
    public Map<String, Object> registrar(Long vigilanciaId, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        List<?> l = em.createNativeQuery("""
                SELECT v.data_cirurgia, v.idbam FROM ccih_isc_vigilancia v
                WHERE v.id = :id AND v.unidade = :un AND v.origem = 'FATURAMENTO' AND v.idcirurgia IS NULL""")
                .setParameter("id", vigilanciaId).setParameter("un", un).getResultList();
        if (l.isEmpty()) throw new IllegalArgumentException("Cirurgia nao encontrada entre as lancadas no BAM desta unidade.");
        Object[] v = (Object[]) l.get(0);
        LocalDate dia = dt(v[0]).toLocalDate();
        Object ind = p == null ? null : p.get("indicado");
        if (ind == null) throw new IllegalArgumentException("Informe se havia indicacao de profilaxia.");
        boolean indicado = Boolean.parseBoolean(String.valueOf(ind));
        String antibiotico = p.get("antibiotico") == null ? null : String.valueOf(p.get("antibiotico")).trim();
        LocalDateTime dose = dataHora(p, "dose", "Hora da dose");
        LocalDateTime incisao = dataHora(p, "incisao", "Hora da incisao");
        LocalDateTime fim = dataHora(p, "fim", "Hora do fim");
        String obs = p.get("observacao") == null ? null : String.valueOf(p.get("observacao")).trim();
        LocalDateTime agora = LocalDateTime.now();
        if (indicado) {
            if (antibiotico == null || antibiotico.length() < 3) throw new IllegalArgumentException("Informe o antimicrobiano.");
            if (incisao == null) throw new IllegalArgumentException("Informe a hora da incisao.");
            if (dose == null && (obs == null || obs.length() < 10)) {
                throw new IllegalArgumentException("Sem a hora da dose, explique na observacao (minimo 10 caracteres).");
            }
        } else {
            antibiotico = null;
            dose = null;
        }
        for (LocalDateTime t : java.util.Arrays.asList(dose, incisao, fim)) {
            if (t == null) continue;
            if (t.isAfter(agora)) throw new IllegalArgumentException("Data e hora no futuro.");
            if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(dia, t.toLocalDate())) > 1) {
                throw new IllegalArgumentException("As horas devem ser do dia da cirurgia (" + dia + ").");
            }
        }
        if (fim != null && incisao != null && fim.isBefore(incisao)) throw new IllegalArgumentException("O fim e antes da incisao.");
        String nome = u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
        em.createNativeQuery("""
                INSERT INTO ccih_profilaxia_registro (unidade, vigilancia_id, indicado, antibiotico, dose_em, incisao_em, fim_em,
                                                      observacao, registrado_por, registrado_por_matricula, registrado_em)
                VALUES (:un, :vig, :ind, :atb, :dose, :inc, :fim, :obs, :por, :mat, :agora)
                ON CONFLICT (vigilancia_id) DO UPDATE SET indicado = EXCLUDED.indicado, antibiotico = EXCLUDED.antibiotico,
                       dose_em = EXCLUDED.dose_em, incisao_em = EXCLUDED.incisao_em, fim_em = EXCLUDED.fim_em,
                       observacao = EXCLUDED.observacao, registrado_por = EXCLUDED.registrado_por,
                       registrado_por_matricula = EXCLUDED.registrado_por_matricula, registrado_em = EXCLUDED.registrado_em""")
                .setParameter("un", un).setParameter("vig", vigilanciaId).setParameter("ind", indicado)
                .setParameter("atb", antibiotico == null ? null : antibiotico.length() > 120 ? antibiotico.substring(0, 120) : antibiotico)
                .setParameter("dose", dose).setParameter("inc", incisao).setParameter("fim", fim)
                .setParameter("obs", obs == null || obs.isEmpty() ? null : obs.length() > 1000 ? obs.substring(0, 1000) : obs)
                .setParameter("por", nome.length() > 120 ? nome.substring(0, 120) : nome).setParameter("mat", u.matricula())
                .setParameter("agora", agora).executeUpdate();
        log(un, "CCIH: profilaxia cirurgica registrada (folha de anestesia) BAM " + v[1] + (indicado ? ", " + antibiotico : ", sem indicacao")
                + " - por matricula " + u.matricula());
        return Map.of("vigilanciaId", vigilanciaId, "indicado", indicado);
    }
}
