package br.com.iv.ccih;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Higiene das maos: observacao direta da adesao (OMS, 5 momentos) e consumo de preparacao alcoolica
 * em ml por paciente-dia, por setor e mes. Paciente-dia do censo da CCIH; consumo lancado pela CCIH,
 * com sugestao pelas saidas de preparacao alcoolica do almoxarifado para o setor.
 */
@ApplicationScoped
public class CcihHigieneService {

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    CcihNotificacaoService notificacao;

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String limitar(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static long num(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    private static LocalDate data(Object o) {
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        return o == null ? null : LocalDate.parse(String.valueOf(o).substring(0, 10));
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

    /** Contador de adesao: [oportunidades, adesoes]. */
    private static void somar(Map<String, long[]> mapa, String chave, boolean adesao) {
        long[] t = mapa.computeIfAbsent(chave, k -> new long[2]);
        t[0]++;
        if (adesao) t[1]++;
    }

    private static List<Map<String, Object>> tabela(Map<String, long[]> mapa, String campo, Map<String, String> rotulos) {
        List<Map<String, Object>> r = new ArrayList<>();
        mapa.forEach((k, t) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(campo, k);
            m.put("rotulo", rotulos == null ? k : rotulos.getOrDefault(k, k));
            m.put("oportunidades", t[0]);
            m.put("adesoes", t[1]);
            m.put("adesao", CcihHigieneRules.percentual(t[1], t[0]));
            r.add(m);
        });
        return r;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> painel(String comp, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(comp);
        LocalDate de = ym.atDay(1);
        LocalDate ate = ym.atEndOfMonth();

        // Observacoes do mes e suas oportunidades
        List<Object[]> obs = em.createNativeQuery("""
                SELECT o.id, o.setor, o.data, o.duracao_min, o.observador, o.observacao,
                       COUNT(p.id), COUNT(p.id) FILTER (WHERE p.acao IN ('FRICCAO', 'LAVAGEM'))
                FROM ccih_higiene_observacao o
                LEFT JOIN ccih_higiene_oportunidade p ON p.observacao_id = o.id
                WHERE o.unidade = :un AND o.ativo = true AND o.data BETWEEN :de AND :ate
                GROUP BY o.id ORDER BY o.data DESC, o.id DESC""")
                .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList();
        List<Object[]> ops = em.createNativeQuery("""
                SELECT o.setor, p.categoria, p.momento, p.acao, p.luvas
                FROM ccih_higiene_oportunidade p JOIN ccih_higiene_observacao o ON o.id = p.observacao_id
                WHERE o.unidade = :un AND o.ativo = true AND o.data BETWEEN :de AND :ate""")
                .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList();

        Map<String, long[]> porSetor = new TreeMap<>();
        Map<String, long[]> porCategoria = new LinkedHashMap<>();
        Map<String, long[]> porMomento = new LinkedHashMap<>();
        CcihHigieneRules.CATEGORIAS.keySet().forEach(k -> porCategoria.put(k, new long[2]));
        CcihHigieneRules.MOMENTOS.keySet().forEach(k -> porMomento.put(String.valueOf(k), new long[2]));
        long luvasSemHigiene = 0;
        for (Object[] l : ops) {
            boolean ad = CcihHigieneRules.adesao(String.valueOf(l[3]));
            somar(porSetor, String.valueOf(l[0]), ad);
            somar(porCategoria, String.valueOf(l[1]), ad);
            somar(porMomento, String.valueOf(l[2]), ad);
            if (!ad && Boolean.TRUE.equals(l[4])) luvasSemHigiene++;
        }

        // Consumo lancado, paciente-dia do censo e sugestao do almoxarifado
        Map<String, Object[]> consumo = new TreeMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT setor, ml, origem, observacao, registrado_por, registrado_em FROM ccih_higiene_consumo
                WHERE unidade = :un AND competencia = :comp""")
                .setParameter("un", un).setParameter("comp", ym.toString()).getResultList()) {
            consumo.put(String.valueOf(l[0]), l);
        }
        Map<String, Long> pacienteDia = notificacao.pacienteDiaPorSetor(un, ym);
        Map<String, String> uti = notificacao.setoresUti(un);
        Map<String, BigDecimal[]> almox = almoxarifado(un, de, ate);

        TreeSet<String> setores = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        setores.addAll(pacienteDia.keySet());
        setores.addAll(porSetor.keySet());
        setores.addAll(consumo.keySet());
        List<Map<String, Object>> linhasSetor = new ArrayList<>();
        BigDecimal mlTotal = BigDecimal.ZERO;
        long pdComConsumo = 0;
        for (String s : setores) {
            long[] t = porSetor.getOrDefault(s, new long[2]);
            long pd = pacienteDia.getOrDefault(s, 0L);
            Object[] c = consumo.get(s);
            BigDecimal ml = c == null ? null : new BigDecimal(String.valueOf(c[1]));
            BigDecimal[] sug = almox.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(s)).map(Map.Entry::getValue)
                    .findFirst().orElse(null);
            if (ml != null && pd > 0) {
                mlTotal = mlTotal.add(ml);
                pdComConsumo += pd;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("setor", s);
            m.put("uti", uti.containsKey(s));
            m.put("oportunidades", t[0]);
            m.put("adesoes", t[1]);
            m.put("adesao", CcihHigieneRules.percentual(t[1], t[0]));
            m.put("pacienteDia", pd);
            m.put("consumoMl", ml);
            m.put("consumoOrigem", c == null ? null : c[2]);
            m.put("consumoObservacao", c == null ? null : c[3]);
            m.put("consumoPor", c == null ? null : c[4]);
            m.put("mlPorPacienteDia", CcihHigieneRules.mlPorPacienteDia(ml, pd));
            m.put("almoxMl", sug == null ? null : sug[0]);
            m.put("almoxSemVolume", sug == null ? 0 : sug[1].longValue());
            linhasSetor.add(m);
        }

        List<Map<String, Object>> observacoes = new ArrayList<>();
        for (Object[] l : obs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", num(l[0]));
            m.put("setor", l[1]);
            m.put("data", data(l[2]));
            m.put("duracaoMin", l[3]);
            m.put("observador", l[4]);
            m.put("observacao", l[5]);
            m.put("oportunidades", num(l[6]));
            m.put("adesoes", num(l[7]));
            m.put("adesao", CcihHigieneRules.percentual(num(l[7]), num(l[6])));
            observacoes.add(m);
        }

        long oportunidades = ops.size();
        long adesoes = ops.stream().filter(l -> CcihHigieneRules.adesao(String.valueOf(l[3]))).count();
        Map<String, Object> totais = new LinkedHashMap<>();
        totais.put("observacoes", obs.size());
        totais.put("oportunidades", oportunidades);
        totais.put("adesoes", adesoes);
        totais.put("adesao", CcihHigieneRules.percentual(adesoes, oportunidades));
        totais.put("luvasSemHigiene", luvasSemHigiene);
        totais.put("consumoMl", mlTotal);
        totais.put("pacienteDia", pdComConsumo);
        totais.put("mlPorPacienteDia", CcihHigieneRules.mlPorPacienteDia(mlTotal.signum() == 0 ? null : mlTotal, pdComConsumo));
        totais.put("setoresSemConsumo", linhasSetor.stream().filter(m -> num(m.get("pacienteDia")) > 0 && m.get("consumoMl") == null).count());

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("competencia", ym.toString());
        r.put("referenciaUtiMl", CcihHigieneRules.REFERENCIA_UTI_ML);
        r.put("totais", totais);
        r.put("setores", linhasSetor);
        r.put("porCategoria", tabela(porCategoria, "categoria", CcihHigieneRules.CATEGORIAS));
        Map<String, String> rotMomento = new LinkedHashMap<>();
        CcihHigieneRules.MOMENTOS.forEach((k, v) -> rotMomento.put(String.valueOf(k), k + ". " + v));
        r.put("porMomento", tabela(porMomento, "momento", rotMomento));
        r.put("observacoes", observacoes);
        log(un, "CCIH: consultou higiene das maos " + ym + " (" + observacoes.size() + " observacoes) - por matricula " + u.matricula());
        return r;
    }

    /** Saidas do mes (menos devolucoes) de preparacao alcoolica por setor: [ml, itens sem volume na descricao]. */
    @SuppressWarnings("unchecked")
    private Map<String, BigDecimal[]> almoxarifado(String un, LocalDate de, LocalDate ate) {
        Map<String, BigDecimal[]> r = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<Object[]> l = em.createNativeQuery("""
                SELECT TRIM(m.setor), i.descricao, SUM(-m.quantidade)
                FROM almox_movimentacao m JOIN almox_item i ON i.iditem = m.iditem
                WHERE m.unidade = :un AND m.tipo IN ('SAIDA', 'DEVOLUCAO') AND m.setor IS NOT NULL
                  AND m.datamovimentacao >= :de AND m.datamovimentacao < :ate
                  AND (i.descricao ILIKE '%ALCO%' OR i.descricao ILIKE '%ÁLCO%')
                GROUP BY TRIM(m.setor), i.descricao""")
                .setParameter("un", un).setParameter("de", de.atStartOfDay()).setParameter("ate", ate.plusDays(1).atStartOfDay())
                .getResultList();
        for (Object[] x : l) {
            String desc = String.valueOf(x[1]);
            if (!CcihHigieneRules.preparacaoAlcoolica(desc)) continue;
            BigDecimal[] t = r.computeIfAbsent(String.valueOf(x[0]), k -> new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
            BigDecimal volume = CcihHigieneRules.mlDaDescricao(desc);
            BigDecimal qtd = new BigDecimal(String.valueOf(x[2]));
            if (volume == null) t[1] = t[1].add(BigDecimal.ONE);
            else t[0] = t[0].add(volume.multiply(qtd));
        }
        return r;
    }

    @Transactional
    public Map<String, Object> registrarObservacao(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String setor = texto(p, "setor");
        if (setor == null) throw new IllegalArgumentException("Informe o setor observado.");
        LocalDate dia;
        try {
            dia = LocalDate.parse(String.valueOf(texto(p, "data")));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data invalida; use aaaa-mm-dd.");
        }
        LocalDate hoje = LocalDate.now();
        if (dia.isAfter(hoje)) throw new IllegalArgumentException("Data no futuro.");
        if (dia.isBefore(hoje.minusDays(90))) throw new IllegalArgumentException("Observacao com mais de 90 dias: registre no mes certo.");
        Integer duracao = null;
        if (texto(p, "duracaoMin") != null) {
            try {
                duracao = Integer.valueOf(texto(p, "duracaoMin"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Duracao invalida.");
            }
            if (duracao < 1 || duracao > 480) throw new IllegalArgumentException("Duracao entre 1 e 480 minutos.");
        }
        Object lista = p.get("oportunidades");
        if (!(lista instanceof List<?> itens) || itens.isEmpty()) throw new IllegalArgumentException("Registre ao menos uma oportunidade.");
        if (itens.size() > CcihHigieneRules.MAX_OPORTUNIDADES) throw new IllegalArgumentException("Oportunidades demais numa observacao.");
        List<Object[]> validas = new ArrayList<>();
        for (Object o : itens) {
            if (!(o instanceof Map<?, ?> m)) throw new IllegalArgumentException("Oportunidade invalida.");
            String cat = m.get("categoria") == null ? null : String.valueOf(m.get("categoria"));
            String acao = m.get("acao") == null ? null : String.valueOf(m.get("acao"));
            int momento;
            try {
                momento = Integer.parseInt(String.valueOf(m.get("momento")));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Momento invalido.");
            }
            if (!CcihHigieneRules.CATEGORIAS.containsKey(cat)) throw new IllegalArgumentException("Categoria profissional invalida.");
            if (!CcihHigieneRules.MOMENTOS.containsKey(momento)) throw new IllegalArgumentException("Momento invalido (1 a 5).");
            if (!CcihHigieneRules.ACOES.containsKey(acao)) throw new IllegalArgumentException("Acao invalida.");
            validas.add(new Object[] { cat, momento, acao, Boolean.TRUE.equals(m.get("luvas")) });
        }
        long id = ((Number) em.createNativeQuery("SELECT nextval(pg_get_serial_sequence('ccih_higiene_observacao', 'id'))")
                .getSingleResult()).longValue();
        em.createNativeQuery("""
                INSERT INTO ccih_higiene_observacao (id, unidade, setor, data, duracao_min, observacao, observador,
                                                     observador_matricula, registrado_em)
                VALUES (:id, :un, :setor, :data, :dur, :obs, :por, :mat, :agora)""")
                .setParameter("id", id).setParameter("un", un).setParameter("setor", limitar(setor, 60))
                .setParameter("data", dia).setParameter("dur", duracao).setParameter("obs", limitar(texto(p, "observacao"), 1000))
                .setParameter("por", limitar(nome(u), 120)).setParameter("mat", u.matricula())
                .setParameter("agora", LocalDateTime.now()).executeUpdate();
        for (Object[] v : validas) {
            em.createNativeQuery("""
                    INSERT INTO ccih_higiene_oportunidade (observacao_id, categoria, momento, acao, luvas)
                    VALUES (:obs, :cat, :mom, :acao, :luvas)""")
                    .setParameter("obs", id).setParameter("cat", v[0]).setParameter("mom", ((Integer) v[1]).shortValue())
                    .setParameter("acao", v[2]).setParameter("luvas", v[3]).executeUpdate();
        }
        long adesoes = validas.stream().filter(v -> CcihHigieneRules.adesao((String) v[2])).count();
        log(un, "CCIH: higiene das maos, observacao no setor " + setor + " em " + dia + " (" + validas.size()
                + " oportunidades, " + adesoes + " adesoes) - por matricula " + u.matricula());
        return Map.of("id", id, "oportunidades", validas.size(), "adesoes", adesoes);
    }

    @Transactional
    public Map<String, Object> excluirObservacao(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String motivo = texto(p, "motivo");
        if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Informe o motivo (minimo 10 caracteres).");
        int n = em.createNativeQuery("""
                UPDATE ccih_higiene_observacao SET ativo = false, excluido_por = :mat, excluido_em = :agora, motivo_exclusao = :mot
                WHERE id = :id AND unidade = :un AND ativo = true""")
                .setParameter("mat", u.matricula()).setParameter("agora", LocalDateTime.now())
                .setParameter("mot", limitar(motivo, 500)).setParameter("id", id).setParameter("un", un).executeUpdate();
        if (n == 0) throw new IllegalArgumentException("Observacao nao encontrada nesta unidade.");
        log(un, "CCIH: higiene das maos, observacao " + id + " excluida - por matricula " + u.matricula());
        return Map.of("id", id, "excluida", true);
    }

    @Transactional
    public Map<String, Object> registrarConsumo(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String setor = texto(p, "setor");
        if (setor == null) throw new IllegalArgumentException("Informe o setor.");
        YearMonth ym = competencia(texto(p, "competencia"));
        String origem = "ALMOXARIFADO".equals(texto(p, "origem")) ? "ALMOXARIFADO" : "MANUAL";
        String obs = texto(p, "observacao");
        if (texto(p, "ml") == null) {
            em.createNativeQuery("DELETE FROM ccih_higiene_consumo WHERE unidade = :un AND setor = :setor AND competencia = :comp")
                    .setParameter("un", un).setParameter("setor", setor).setParameter("comp", ym.toString()).executeUpdate();
            log(un, "CCIH: higiene das maos, consumo removido de " + setor + " " + ym + " - por matricula " + u.matricula());
            return Map.of("setor", setor, "competencia", ym.toString(), "ml", "");
        }
        BigDecimal ml;
        try {
            ml = new BigDecimal(texto(p, "ml").replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Consumo invalido.");
        }
        if (ml.signum() < 0 || ml.compareTo(new BigDecimal("10000000")) > 0) throw new IllegalArgumentException("Consumo fora da faixa.");
        em.createNativeQuery("""
                INSERT INTO ccih_higiene_consumo (unidade, setor, competencia, ml, origem, observacao, registrado_por,
                                                  registrado_por_matricula, registrado_em)
                VALUES (:un, :setor, :comp, :ml, :origem, :obs, :por, :mat, :agora)
                ON CONFLICT (unidade, setor, competencia) DO UPDATE SET ml = EXCLUDED.ml, origem = EXCLUDED.origem,
                       observacao = EXCLUDED.observacao, registrado_por = EXCLUDED.registrado_por,
                       registrado_por_matricula = EXCLUDED.registrado_por_matricula, registrado_em = EXCLUDED.registrado_em""")
                .setParameter("un", un).setParameter("setor", limitar(setor, 60)).setParameter("comp", ym.toString())
                .setParameter("ml", ml).setParameter("origem", origem).setParameter("obs", limitar(obs, 1000))
                .setParameter("por", limitar(nome(u), 120)).setParameter("mat", u.matricula())
                .setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH: higiene das maos, consumo de " + setor + " em " + ym + ": " + ml + " ml (" + origem.toLowerCase()
                + ") - por matricula " + u.matricula());
        return Map.of("setor", setor, "competencia", ym.toString(), "ml", ml);
    }
}
