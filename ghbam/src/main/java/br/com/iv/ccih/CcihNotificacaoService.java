package br.com.iv.ccih;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Notificacao mensal a ANVISA (NT GVIMS/GGTES/DIRE3/ANVISA 01/2026 e 02/2026): denominadores por
 * tipo de UTI (paciente-dia e pacientes com dispositivo-dia), IPCSL-CC, PAV, ITU-AC, microrganismos
 * e consumo de antimicrobianos (gramas e DDD por 1.000 pacientes-dia) na UTI adulto.
 *
 * A internacao guarda so o setor atual; por isso uma foto diaria (a partir das 10h) grava setor e
 * dispositivos de cada internado. Dias sem foto sao estimados pela internacao e pelos dispositivos,
 * e a CCIH pode corrigir os totais de qualquer dia. O envio e feito no formulario da ANVISA
 * (LimeSurvey); aqui fica o registro de quem enviou e com quais numeros.
 */
@ApplicationScoped
public class CcihNotificacaoService {

    private static final Logger LOG = Logger.getLogger(CcihNotificacaoService.class);
    private static final LocalTime HORA_DO_CENSO = LocalTime.of(10, 0);

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    ObjectMapper json;

    // ------------------------------------------------------------ utilitarios

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static int naoNegativo(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        try {
            int n = v instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(v).trim());
            if (n < 0) throw new IllegalArgumentException("Valor negativo em " + chave + ".");
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Informe um numero em " + chave + ".");
        }
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(evento.length() > 250 ? evento.substring(0, 250) : evento);
        logService.salvarLogAsync(log);
    }

    private static YearMonth competencia(String valor) {
        try {
            return YearMonth.parse(valor == null ? "" : valor.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Competencia invalida; use aaaa-mm.");
        }
    }

    private static boolean bool(Object o) {
        return o instanceof Boolean b ? b : o != null && "true".equalsIgnoreCase(String.valueOf(o));
    }

    private static LocalDate data(Object o) {
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        return LocalDate.parse(String.valueOf(o).substring(0, 10));
    }

    private static String setor(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    // ------------------------------------------------------------ foto diaria

    /** Grava a foto do dia (setor e dispositivos de cada internado). Repetir no mesmo dia atualiza. */
    @Transactional
    public int capturarCenso(String unidade, LocalDate dia) {
        return em.createNativeQuery("""
                INSERT INTO ccih_censo_diario (unidade, data, idbam, setor, cateter_central, ventilacao, sonda_vesical, registrado_em)
                SELECT :unidade, :dia, i.nbam, i.setor,
                       EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :unidade AND x.idbam = i.nbam
                               AND x.retirado_em IS NULL AND x.tipo IN ('CVC', 'PICC')),
                       EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :unidade AND x.idbam = i.nbam
                               AND x.retirado_em IS NULL AND x.tipo = 'TOT'),
                       EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :unidade AND x.idbam = i.nbam
                               AND x.retirado_em IS NULL AND x.tipo = 'SVD'),
                       :agora
                FROM (SELECT DISTINCT ON (n.nbam) n.nbam, s.setor
                      FROM novointernado n
                      LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                      WHERE n.unidade = :unidade AND n.nbam > 0 AND COALESCE(n.alta, false) = false
                      ORDER BY n.nbam, n.idninternado DESC) i
                ON CONFLICT (unidade, data, idbam) DO UPDATE SET setor = EXCLUDED.setor,
                       cateter_central = EXCLUDED.cateter_central, ventilacao = EXCLUDED.ventilacao,
                       sonda_vesical = EXCLUDED.sonda_vesical, registrado_em = EXCLUDED.registrado_em""")
                .setParameter("unidade", unidade)
                .setParameter("dia", dia)
                .setParameter("agora", LocalDateTime.now())
                .executeUpdate();
    }

    /** A cada 30 min: a partir das 10h, cada unidade com internados ganha a foto do dia (uma vez). */
    @Scheduled(every = "30m", delayed = "5m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void censoAgendado() {
        br.com.iv.plataforma.municipio.MunicipioRoteamento.emCadaMunicipio(CcihNotificacaoService.class, "ccihCensoDiario",
                CcihNotificacaoService::capturarCensoDoDia);
    }

    @ActivateRequestContext
    @Transactional
    void capturarCensoDoDia() {
        if (LocalTime.now().isBefore(HORA_DO_CENSO)) return;
        LocalDate hoje = LocalDate.now();
        try {
            @SuppressWarnings("unchecked")
            List<Object> pendentes = em.createNativeQuery("""
                    SELECT DISTINCT n.unidade FROM novointernado n
                    WHERE COALESCE(n.alta, false) = false AND n.nbam > 0 AND n.unidade IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM ccih_censo_diario c WHERE c.unidade = n.unidade AND c.data = :hoje)""")
                    .setParameter("hoje", hoje)
                    .getResultList();
            for (Object un : pendentes) {
                int n = capturarCenso(String.valueOf(un).trim(), hoje);
                LOG.infof("CCIH censo diario %s %s: %d internados", un, hoje, n);
            }
        } catch (RuntimeException e) {
            LOG.warn("CCIH censo diario falhou: " + e.getMessage());
        }
    }

    public Map<String, Object> capturarAgora(AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        int n = capturarCenso(un, LocalDate.now());
        log(un, "CCIH | censo diario capturado manualmente (" + n + " internados) por " + u.matricula());
        return Map.of("data", LocalDate.now(), "internados", n);
    }

    // ------------------------------------------------------------ setores de UTI

    @SuppressWarnings("unchecked")
    private Map<String, String> tiposConfigurados(String un) {
        Map<String, String> r = new LinkedHashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "SELECT setor, tipo FROM ccih_setor_uti WHERE unidade = :un ORDER BY setor").setParameter("un", un).getResultList()) {
            r.put(setor(l[0]), String.valueOf(l[1]));
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> setores(AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Map<String, String> configurado = tiposConfigurados(un);
        List<Map<String, Object>> r = new ArrayList<>();
        for (Object s : (List<Object>) em.createNativeQuery("""
                SELECT DISTINCT TRIM(setor) FROM setorcenso
                WHERE unidade = :un AND COALESCE(excluido, false) = false AND setor IS NOT NULL
                ORDER BY 1""").setParameter("un", un).getResultList()) {
            String nomeSetor = setor(s);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("setor", nomeSetor);
            m.put("tipo", configurado.get(nomeSetor));
            m.put("sugestao", CcihDddRules.sugerirTipo(nomeSetor));
            r.add(m);
        }
        log(un, "CCIH: consultou configuracao de UTIs (" + r.size() + " setores) - por matricula " + u.matricula());
        return r;
    }

    @Transactional
    public Map<String, Object> definirSetor(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String nomeSetor = texto(p, "setor");
        String tipo = texto(p, "tipo");
        if (nomeSetor == null) throw new IllegalArgumentException("Informe o setor.");
        if (tipo == null || "NAO_UTI".equals(tipo)) {
            em.createNativeQuery("DELETE FROM ccih_setor_uti WHERE unidade = :un AND setor = :setor")
                    .setParameter("un", un).setParameter("setor", nomeSetor).executeUpdate();
            tipo = "NAO_UTI";
        } else {
            if (!CcihDddRules.TIPOS_UTI.containsKey(tipo)) throw new IllegalArgumentException("Tipo de UTI invalido.");
            em.createNativeQuery("""
                    INSERT INTO ccih_setor_uti (unidade, setor, tipo, atualizado_em, atualizado_por)
                    VALUES (:un, :setor, :tipo, :agora, :por)
                    ON CONFLICT (unidade, setor) DO UPDATE SET tipo = EXCLUDED.tipo,
                        atualizado_em = EXCLUDED.atualizado_em, atualizado_por = EXCLUDED.atualizado_por""")
                    .setParameter("un", un).setParameter("setor", nomeSetor).setParameter("tipo", tipo)
                    .setParameter("agora", LocalDateTime.now()).setParameter("por", nome(u)).executeUpdate();
        }
        log(un, "CCIH | setor " + nomeSetor + " marcado como " + tipo + " por " + u.matricula());
        return Map.of("setor", nomeSetor, "tipo", tipo);
    }

    // ------------------------------------------------------------ ajuste manual

    @Transactional
    public Map<String, Object> ajustarDia(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String nomeSetor = texto(p, "setor");
        String motivo = texto(p, "motivo");
        LocalDate dia;
        try {
            dia = LocalDate.parse(String.valueOf(p.get("data")));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Data invalida; use aaaa-mm-dd.");
        }
        if (nomeSetor == null) throw new IllegalArgumentException("Informe o setor.");
        if (dia.isAfter(LocalDate.now())) throw new IllegalArgumentException("Nao ha como ajustar um dia futuro.");
        if (motivo == null || motivo.length() < 10) throw new IllegalArgumentException("Explique o ajuste (pelo menos 10 caracteres).");
        int pac = naoNegativo(p, "pacientes");
        int cvc = naoNegativo(p, "cateterCentral");
        int vm = naoNegativo(p, "ventilacao");
        int svd = naoNegativo(p, "sondaVesical");
        if (cvc > pac || vm > pac || svd > pac) {
            throw new IllegalArgumentException("Pacientes com dispositivo nao podem passar do total de pacientes do dia.");
        }
        em.createNativeQuery("""
                INSERT INTO ccih_censo_ajuste (unidade, data, setor, pacientes, cateter_central, ventilacao, sonda_vesical,
                                               motivo, ajustado_por, ajustado_em)
                VALUES (:un, :dia, :setor, :pac, :cvc, :vm, :svd, :motivo, :por, :agora)
                ON CONFLICT (unidade, data, setor) DO UPDATE SET pacientes = EXCLUDED.pacientes,
                    cateter_central = EXCLUDED.cateter_central, ventilacao = EXCLUDED.ventilacao,
                    sonda_vesical = EXCLUDED.sonda_vesical, motivo = EXCLUDED.motivo,
                    ajustado_por = EXCLUDED.ajustado_por, ajustado_em = EXCLUDED.ajustado_em""")
                .setParameter("un", un).setParameter("dia", dia).setParameter("setor", nomeSetor)
                .setParameter("pac", pac).setParameter("cvc", cvc).setParameter("vm", vm).setParameter("svd", svd)
                .setParameter("motivo", motivo.length() > 300 ? motivo.substring(0, 300) : motivo)
                .setParameter("por", nome(u)).setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH | censo de " + dia + " (" + nomeSetor + ") ajustado por " + u.matricula() + ": " + pac + " pac, "
                + cvc + " CC, " + vm + " VM, " + svd + " SVD");
        return Map.of("data", dia, "setor", nomeSetor);
    }

    /** Totais do mes dia a dia de um setor (para a CCIH conferir e ajustar). */
    public List<Map<String, Object>> diasDoSetor(String comp, String nomeSetor, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(comp);
        if (nomeSetor == null || nomeSetor.isBlank()) throw new IllegalArgumentException("Informe o setor.");
        Censo c = censo(un, ym);
        List<Map<String, Object>> r = new ArrayList<>();
        for (LocalDate d = ym.atDay(1); !d.isAfter(c.ate); d = d.plusDays(1)) {
            String chave = d + "|" + nomeSetor.trim();
            long[] t = c.porDiaSetor.getOrDefault(chave, new long[4]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("data", d);
            m.put("pacientes", t[0]);
            m.put("cateterCentral", t[1]);
            m.put("ventilacao", t[2]);
            m.put("sondaVesical", t[3]);
            m.put("origem", c.ajustados.contains(chave) ? "AJUSTE" : c.diasComFoto.contains(d) ? "FOTO" : "ESTIMADO");
            r.add(m);
        }
        log(un, "CCIH: consultou censo diario " + ym + " do setor " + nomeSetor.trim() + " - por matricula " + u.matricula());
        return r;
    }

    // ------------------------------------------------------------ DDD: referencia e produtos

    @SuppressWarnings("unchecked")
    private Map<String, Object[]> referenciaDdd() {
        Map<String, Object[]> r = new LinkedHashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "SELECT codigo, nome, via, atc, ddd, unidade_ddd FROM ccih_ddd_referencia WHERE ativo = true ORDER BY nome")
                .getResultList()) {
            r.put(String.valueOf(l[0]), l);
        }
        return r;
    }

    public List<Map<String, Object>> listarReferenciaDdd(AuthenticatedUser u) {
        CcihService.unidade(u);
        List<Map<String, Object>> r = new ArrayList<>();
        referenciaDdd().forEach((codigo, l) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", codigo);
            m.put("nome", l[1]);
            m.put("via", l[2]);
            m.put("atc", l[3]);
            m.put("ddd", l[4]);
            m.put("unidadeDdd", l[5]);
            r.add(m);
        });
        return r;
    }

    @Transactional
    public Map<String, Object> definirDdd(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        String codigo = texto(p, "codigo");
        BigDecimal ddd;
        try {
            ddd = new BigDecimal(String.valueOf(p.get("ddd")).replace(',', '.'));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("DDD invalida.");
        }
        if (ddd.signum() <= 0) throw new IllegalArgumentException("A DDD precisa ser maior que zero.");
        int n = em.createNativeQuery("UPDATE ccih_ddd_referencia SET ddd = :ddd WHERE codigo = :codigo")
                .setParameter("ddd", ddd).setParameter("codigo", codigo).executeUpdate();
        if (n == 0) throw new IllegalArgumentException("Antimicrobiano nao encontrado na tabela de DDD.");
        log(un, "CCIH | DDD de " + codigo + " alterada para " + ddd.toPlainString() + " por " + u.matricula());
        return Map.of("codigo", codigo, "ddd", ddd);
    }

    @Transactional
    public Map<String, Object> definirProduto(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        Object idObj = p == null ? null : p.get("produtoId");
        long produtoId;
        try {
            produtoId = idObj instanceof Number num ? num.longValue() : Long.parseLong(String.valueOf(idObj));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Produto invalido.");
        }
        boolean ignorar = bool(p.get("ignorar"));
        String codigo = ignorar ? null : texto(p, "codigoDdd");
        BigDecimal quantidade = null;
        if (!ignorar) {
            if (codigo == null || !referenciaDdd().containsKey(codigo)) {
                throw new IllegalArgumentException("Escolha o antimicrobiano da lista da ANVISA.");
            }
            try {
                quantidade = new BigDecimal(String.valueOf(p.get("quantidade")).replace(',', '.'));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Informe a quantidade por apresentacao.");
            }
            if (quantidade.signum() <= 0) throw new IllegalArgumentException("A quantidade precisa ser maior que zero.");
        }
        em.createNativeQuery("""
                INSERT INTO ccih_atm_produto (unidade, produto_id, codigo_ddd, quantidade, ignorar, definido_por, definido_em)
                VALUES (:un, :produto, :codigo, :qtd, :ignorar, :por, :agora)
                ON CONFLICT (unidade, produto_id) DO UPDATE SET codigo_ddd = EXCLUDED.codigo_ddd,
                    quantidade = EXCLUDED.quantidade, ignorar = EXCLUDED.ignorar,
                    definido_por = EXCLUDED.definido_por, definido_em = EXCLUDED.definido_em""")
                .setParameter("un", un).setParameter("produto", produtoId).setParameter("codigo", codigo)
                .setParameter("qtd", quantidade).setParameter("ignorar", ignorar)
                .setParameter("por", nome(u)).setParameter("agora", LocalDateTime.now()).executeUpdate();
        log(un, "CCIH | produto " + produtoId + " no DDD: " + (ignorar ? "ignorado" : codigo + " " + quantidade.toPlainString())
                + " por " + u.matricula());
        return Map.of("produtoId", produtoId, "ignorar", ignorar);
    }

    // ------------------------------------------------------------ censo do mes

    /** Dia e paciente (setor + dispositivos), da foto diaria ou da estimativa. */
    private record Linha(LocalDate dia, int idbam, String setor, boolean cc, boolean vm, boolean svd) {
    }

    /** Censo apurado de um mes: totais por dia|setor, dias com foto, ajustes e setor do BAM no dia. */
    private record Censo(LocalDate ate, Map<String, long[]> porDiaSetor, Set<LocalDate> diasComFoto,
            Set<String> ajustados, Map<String, String> setorDoBamNoDia) {
    }

    @SuppressWarnings("unchecked")
    private List<Linha> linhas(String sql, String un, LocalDate de, LocalDate ate) {
        List<Linha> r = new ArrayList<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(sql)
                .setParameter("un", un).setParameter("de", de).setParameter("ate", ate).getResultList()) {
            r.add(new Linha(data(l[0]), ((Number) l[1]).intValue(), setor(l[2]), bool(l[3]), bool(l[4]), bool(l[5])));
        }
        return r;
    }

    private static final String SQL_CENSO_REAL = """
            SELECT data, idbam, setor, cateter_central, ventilacao, sonda_vesical FROM ccih_censo_diario
            WHERE unidade = :un AND data BETWEEN :de AND :ate""";

    // Estimativa pela internacao (setor atual) e pelos dispositivos registrados no periodo.
    private static final String SQL_CENSO_ESTIMADO = """
            WITH dias AS (
                SELECT CAST(g AS date) AS dia FROM generate_series(CAST(:de AS date), CAST(:ate AS date), interval '1 day') g
            ), inter AS (
                SELECT DISTINCT ON (n.nbam) n.nbam, COALESCE(n.diainternacao, n.datainsercaoser) AS entrada,
                       n.datadaacao AS saida, COALESCE(n.alta, false) AS alta, s.setor
                FROM novointernado n
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.unidade = :un AND n.nbam > 0
                  AND COALESCE(n.diainternacao, n.datainsercaoser) <= CAST(:ate AS date)
                  AND (COALESCE(n.alta, false) = false OR n.datadaacao >= CAST(:de AS date))
                ORDER BY n.nbam, n.idninternado DESC
            )
            SELECT d.dia, i.nbam, i.setor,
                   EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :un AND x.idbam = i.nbam
                           AND x.tipo IN ('CVC', 'PICC') AND CAST(x.inserido_em AS date) <= d.dia
                           AND (x.retirado_em IS NULL OR CAST(x.retirado_em AS date) >= d.dia)),
                   EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :un AND x.idbam = i.nbam
                           AND x.tipo = 'TOT' AND CAST(x.inserido_em AS date) <= d.dia
                           AND (x.retirado_em IS NULL OR CAST(x.retirado_em AS date) >= d.dia)),
                   EXISTS (SELECT 1 FROM dispositivo_invasivo x WHERE x.unidade = :un AND x.idbam = i.nbam
                           AND x.tipo = 'SVD' AND CAST(x.inserido_em AS date) <= d.dia
                           AND (x.retirado_em IS NULL OR CAST(x.retirado_em AS date) >= d.dia))
            FROM dias d
            JOIN inter i ON i.entrada <= d.dia AND (i.alta = false OR i.saida IS NULL OR i.saida >= d.dia)""";

    @SuppressWarnings("unchecked")
    private Censo censo(String un, YearMonth ym) {
        return censo(un, ym, false);
    }

    /** Paciente-dia do mes por setor, de todos os setores de internacao (higiene das maos). */
    Map<String, Long> pacienteDiaPorSetor(String un, YearMonth ym) {
        Map<String, Long> r = new TreeMap<>();
        censo(un, ym, true).porDiaSetor().forEach((chave, t) -> r.merge(chave.substring(chave.indexOf('|') + 1), t[0], Long::sum));
        return r;
    }

    /** Setores marcados como UTI (setor -> tipo). */
    Map<String, String> setoresUti(String un) {
        return tiposConfigurados(un);
    }

    /** todosSetores = false: so as UTIs configuradas (notificacao da ANVISA). */
    private Censo censo(String un, YearMonth ym, boolean todosSetores) {
        LocalDate hoje = LocalDate.now();
        LocalDate de = ym.atDay(1);
        LocalDate fimMes = ym.atEndOfMonth();
        // Mes corrente: so ate ontem (o dia de hoje ainda nao fechou).
        LocalDate ate = fimMes.isBefore(hoje) ? fimMes : hoje.minusDays(1);
        Map<String, String> tipoDoSetor = tiposConfigurados(un);

        List<Linha> reais = ate.isBefore(de) ? List.of() : linhas(SQL_CENSO_REAL, un, de, ate);
        List<Linha> estimadas = ate.isBefore(de) ? List.of() : linhas(SQL_CENSO_ESTIMADO, un, de, ate);
        Set<LocalDate> diasComFoto = new HashSet<>();
        reais.forEach(l -> diasComFoto.add(l.dia()));
        Map<String, String> setorDoBamNoDia = new HashMap<>();
        estimadas.forEach(l -> setorDoBamNoDia.put(l.dia() + "|" + l.idbam(), l.setor()));
        reais.forEach(l -> setorDoBamNoDia.put(l.dia() + "|" + l.idbam(), l.setor()));

        Map<String, long[]> porDiaSetor = new TreeMap<>();
        List<Linha> usadas = new ArrayList<>(reais);
        estimadas.stream().filter(l -> !diasComFoto.contains(l.dia())).forEach(usadas::add);
        for (Linha l : usadas) {
            if (l.setor() == null || (!todosSetores && !tipoDoSetor.containsKey(l.setor()))) continue;
            long[] t = porDiaSetor.computeIfAbsent(l.dia() + "|" + l.setor(), k -> new long[4]);
            t[0]++;
            if (l.cc()) t[1]++;
            if (l.vm()) t[2]++;
            if (l.svd()) t[3]++;
        }
        // Ajustes manuais prevalecem
        Set<String> ajustados = new HashSet<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT data, setor, pacientes, cateter_central, ventilacao, sonda_vesical FROM ccih_censo_ajuste
                WHERE unidade = :un AND data BETWEEN :de AND :ate""")
                .setParameter("un", un).setParameter("de", de).setParameter("ate", fimMes).getResultList()) {
            String chave = data(l[0]) + "|" + setor(l[1]);
            porDiaSetor.put(chave, new long[] { ((Number) l[2]).longValue(), ((Number) l[3]).longValue(),
                    ((Number) l[4]).longValue(), ((Number) l[5]).longValue() });
            ajustados.add(chave);
        }
        return new Censo(ate, porDiaSetor, diasComFoto, ajustados, setorDoBamNoDia);
    }

    // ------------------------------------------------------------ relatorio mensal

    @SuppressWarnings("unchecked")
    public Map<String, Object> relatorio(String comp, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(comp);
        LocalDate hoje = LocalDate.now();
        if (ym.isAfter(YearMonth.from(hoje))) throw new IllegalArgumentException("Competencia no futuro.");
        LocalDate de = ym.atDay(1);
        LocalDate fimMes = ym.atEndOfMonth();
        Map<String, String> tipoDoSetor = tiposConfigurados(un);
        Censo c = censo(un, ym);

        List<CcihCaso> casos = CcihCaso.list("unidade = ?1 and status = ?2 and dataDiagnostico between ?3 and ?4",
                un, CcihRules.CASO_CONFIRMADO, de, fimMes);

        // Insercoes de cateter central em UTI no mes (setor do paciente no dia da insercao)
        Map<String, Long> insercoesPorSetor = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT idbam, CAST(inserido_em AS date) FROM dispositivo_invasivo
                WHERE unidade = :un AND tipo IN ('CVC', 'PICC') AND inserido_em >= :de AND inserido_em < :ate1""")
                .setParameter("un", un).setParameter("de", de.atStartOfDay())
                .setParameter("ate1", fimMes.plusDays(1).atStartOfDay()).getResultList()) {
            String s = c.setorDoBamNoDia.get(data(l[1]) + "|" + ((Number) l[0]).intValue());
            if (s != null && tipoDoSetor.containsKey(s)) insercoesPorSetor.merge(s, 1L, Long::sum);
        }

        // Um formulario por tipo de UTI (setores do mesmo tipo somam)
        List<Map<String, Object>> formularios = new ArrayList<>();
        long pacientesDiaUtiAdulto = 0;
        for (Map.Entry<String, String> tipo : CcihDddRules.TIPOS_UTI.entrySet()) {
            List<String> setoresDoTipo = tipoDoSetor.entrySet().stream()
                    .filter(e -> e.getValue().equals(tipo.getKey())).map(Map.Entry::getKey).toList();
            if (setoresDoTipo.isEmpty()) continue;
            long pac = 0, cc = 0, vm = 0, svd = 0, diasEstimados = 0, diasAjustados = 0;
            for (LocalDate d = de; !d.isAfter(c.ate); d = d.plusDays(1)) {
                for (String s : setoresDoTipo) {
                    String chave = d + "|" + s;
                    if (c.ajustados.contains(chave)) diasAjustados++;
                    else if (!c.diasComFoto.contains(d)) diasEstimados++;
                    long[] t = c.porDiaSetor.get(chave);
                    if (t == null) continue;
                    pac += t[0];
                    cc += t[1];
                    vm += t[2];
                    svd += t[3];
                }
            }
            if (CcihDddRules.utiAdulto(tipo.getKey())) pacientesDiaUtiAdulto += pac;

            List<CcihCaso> doTipo = casos.stream().filter(k -> k.setor != null && setoresDoTipo.contains(k.setor.trim())).toList();
            List<String> erros = new ArrayList<>();
            List<Map<String, Object>> infeccoes = new ArrayList<>();
            infeccoes.add(infeccao("IPCSL", "IPCSL associada a cateter central", doTipo, cc, pac, erros, true));
            infeccoes.add(infeccao("PAV", "Pneumonia associada a ventilacao mecanica", doTipo, vm, pac, erros, false));
            infeccoes.add(infeccao("ITU_AC", "ITU associada a cateter vesical de demora", doTipo, svd, pac, erros, true));

            Map<String, Object> f = new LinkedHashMap<>();
            f.put("tipo", tipo.getKey());
            f.put("rotulo", tipo.getValue());
            f.put("setores", setoresDoTipo);
            f.put("pacientesDia", pac);
            f.put("cateterCentralDia", cc);
            f.put("ventilacaoDia", vm);
            f.put("sondaVesicalDia", svd);
            f.put("insercoesCateterCentral", setoresDoTipo.stream().mapToLong(s -> insercoesPorSetor.getOrDefault(s, 0L)).sum());
            f.put("diasEstimados", diasEstimados);
            f.put("diasAjustados", diasAjustados);
            f.put("infeccoes", infeccoes);
            f.put("erros", erros);
            formularios.add(f);
        }

        List<String> alertas = new ArrayList<>();
        if (tipoDoSetor.isEmpty()) {
            alertas.add("Nenhum setor marcado como UTI. Marque o tipo de cada UTI em Configurar UTIs.");
        }
        long casosForaDaUti = casos.stream()
                .filter(k -> List.of("IPCSL", "PAV", "ITU_AC").contains(k.sitio))
                .filter(k -> k.setor == null || !tipoDoSetor.containsKey(k.setor.trim())).count();
        if (casosForaDaUti > 0) {
            alertas.add(casosForaDaUti + " caso(s) confirmado(s) de IPCSL/PAV/ITU-AC fora dos setores marcados como UTI "
                    + "(nao entram na notificacao das UTIs).");
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", un);
        r.put("competencia", ym.toString());
        r.put("inicio", de);
        r.put("fim", fimMes);
        r.put("apuradoAte", c.ate.isBefore(de) ? null : c.ate);
        r.put("mesFechado", fimMes.isBefore(hoje));
        r.put("prazo", ym.plusMonths(1).atDay(15));
        r.put("formularios", formularios);
        r.put("consumo", consumo(un, de, fimMes, tipoDoSetor, c.setorDoBamNoDia, pacientesDiaUtiAdulto));
        r.put("alertas", alertas);
        r.put("envios", envios(un, ym.toString()));
        r.put("tiposUti", CcihDddRules.TIPOS_UTI);
        log(un, "CCIH: consultou notificacao mensal ANVISA " + ym + " - por matricula " + u.matricula());
        return r;
    }

    private static Map<String, Object> infeccao(String sitio, String rotulo, List<CcihCaso> casos,
            long dispositivoDia, long pacientesDia, List<String> erros, boolean exigeMicro) {
        List<CcihCaso> doSitio = casos.stream().filter(k -> sitio.equals(k.sitio)).toList();
        Map<String, Long> micro = new TreeMap<>();
        Map<String, Long> resistentes = new TreeMap<>();
        Map<String, Long> perfis = new TreeMap<>();
        for (CcihCaso k : doSitio) {
            if (k.microrganismo == null || k.microrganismo.isBlank()) continue;
            String m = k.microrganismo.trim();
            micro.merge(m, 1L, Long::sum);
            if (k.perfilResistencia != null && !"SENSIVEL".equals(k.perfilResistencia)) {
                resistentes.merge(m, 1L, Long::sum);
                perfis.merge(m + " | " + CcihRules.PERFIS_RESISTENCIA.getOrDefault(k.perfilResistencia, k.perfilResistencia),
                        1L, Long::sum);
            }
        }
        long n = doSitio.size();
        erros.addAll(CcihDddRules.consistencia(sitio.replace('_', '-'), n, dispositivoDia, exigeMicro ? micro : null, exigeMicro));
        Map<String, Object> i = new LinkedHashMap<>();
        i.put("codigo", sitio);
        i.put("rotulo", rotulo);
        i.put("infeccoes", n);
        i.put("dispositivoDia", dispositivoDia);
        i.put("densidade", CcihRules.densidade(n, dispositivoDia));
        i.put("taxaUtilizacao", CcihDddRules.taxaUtilizacao(dispositivoDia, pacientesDia));
        if (exigeMicro) {
            i.put("microrganismos", micro);
            i.put("resistentes", resistentes);
            i.put("perfis", perfis);
        }
        return i;
    }

    /**
     * Consumo de antimicrobianos prioritarios na UTI adulto: dispensacoes de pacientes que estavam
     * em UTI adulto no dia, convertidas em gramas (ou MU para colistina) e DDD/1.000 pacientes-dia.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> consumo(String un, LocalDate de, LocalDate fim, Map<String, String> tipoDoSetor,
            Map<String, String> setorDoBamNoDia, long pacientesDia) {
        Map<String, Object[]> ref = referenciaDdd();
        Map<Long, Object[]> override = new HashMap<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery(
                "SELECT produto_id, codigo_ddd, quantidade, ignorar FROM ccih_atm_produto WHERE unidade = :un")
                .setParameter("un", un).getResultList()) {
            override.put(((Number) l[0]).longValue(), l);
        }
        List<Object[]> disp = em.createQuery("""
                select d.bamId, d.dataHora, d.quantidade, p.id, p.nomeGenerico, p.principioAtivo, p.nomeComercial,
                       p.concentracao, p.formaFarmaceutica, p.viaAdministracao
                from PharmaciaDispensacao d join d.lote l join l.produto p
                where d.unidadeSigla = :un and d.dataHora >= :de and d.dataHora < :ate1
                  and p.antimicrobiano = true and d.bamId is not null and d.ativo = true""", Object[].class)
                .setParameter("un", un).setParameter("de", de.atStartOfDay())
                .setParameter("ate1", fim.plusDays(1).atStartOfDay()).getResultList();

        Map<String, BigDecimal> quantidade = new TreeMap<>();
        Map<Long, Map<String, Object>> pendentes = new LinkedHashMap<>();
        long dispensacoesUti = 0;
        for (Object[] l : disp) {
            LocalDate dia = ((LocalDateTime) l[1]).toLocalDate();
            String s = setorDoBamNoDia.get(dia + "|" + ((Number) l[0]).intValue());
            if (s == null || !CcihDddRules.utiAdulto(tipoDoSetor.get(s))) continue;
            dispensacoesUti++;
            long produtoId = ((Number) l[3]).longValue();
            int qtd = ((Number) l[2]).intValue();
            String generico = (String) l[4];
            String principio = (String) l[5];
            String comercial = (String) l[6];
            String via = CcihDddRules.via((String) l[8], (String) l[9]);
            Object[] ov = override.get(produtoId);
            String codigo;
            BigDecimal porApresentacao;
            if (ov != null) {
                if (bool(ov[3])) continue;
                codigo = (String) ov[1];
                porApresentacao = (BigDecimal) ov[2];
            } else {
                codigo = CcihDddRules.codigo(principio != null ? principio : generico, via);
                if (codigo == null) codigo = CcihDddRules.codigo(generico, via);
                if (codigo == null) codigo = CcihDddRules.codigo(comercial, via);
                if (codigo == null) continue; // nao e prioritario: nao vai para o formulario
                String unidadeDdd = ref.containsKey(codigo) ? String.valueOf(ref.get(codigo)[5]) : "g";
                porApresentacao = CcihDddRules.quantidadePorApresentacao(
                        (l[7] == null ? "" : l[7]) + " " + (comercial == null ? "" : comercial), codigo, unidadeDdd);
            }
            if (codigo == null || !ref.containsKey(codigo) || porApresentacao == null) {
                final String sugestao = codigo;
                Map<String, Object> pend = pendentes.computeIfAbsent(produtoId, k -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("produtoId", produtoId);
                    m.put("produto", comercial != null ? comercial : generico);
                    m.put("principioAtivo", principio != null ? principio : generico);
                    m.put("concentracao", l[7]);
                    m.put("forma", l[8]);
                    m.put("sugestao", sugestao);
                    m.put("apresentacoes", 0L);
                    return m;
                });
                pend.put("apresentacoes", ((Number) pend.get("apresentacoes")).longValue() + qtd);
                continue;
            }
            quantidade.merge(codigo, porApresentacao.multiply(BigDecimal.valueOf(qtd)), BigDecimal::add);
        }

        List<Map<String, Object>> itens = new ArrayList<>();
        ref.forEach((codigo, r) -> {
            BigDecimal q = quantidade.getOrDefault(codigo, BigDecimal.ZERO).setScale(3, RoundingMode.HALF_UP);
            BigDecimal ddd = r[4] instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(r[4]));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", codigo);
            m.put("nome", r[1]);
            m.put("via", r[2]);
            m.put("atc", r[3]);
            m.put("quantidade", q);
            m.put("unidade", r[5]);
            m.put("ddd", ddd);
            m.put("dddPorMil", CcihDddRules.dddPorMilPacientesDia(q, ddd, pacientesDia));
            itens.add(m);
        });
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("pacientesDiaUtiAdulto", pacientesDia);
        c.put("dispensacoesConsideradas", dispensacoesUti);
        c.put("itens", itens);
        c.put("pendentes", new ArrayList<>(pendentes.values()));
        return c;
    }

    // ------------------------------------------------------------ envio

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> envios(String un, String competencia) {
        List<Map<String, Object>> r = new ArrayList<>();
        for (Object[] l : (List<Object[]>) em.createNativeQuery("""
                SELECT id, formulario, enviado_em, enviado_por, observacao FROM ccih_notificacao_envio
                WHERE unidade = :un AND competencia = :comp ORDER BY enviado_em""")
                .setParameter("un", un).setParameter("comp", competencia).getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l[0]);
            m.put("formulario", l[1]);
            m.put("enviadoEm", l[2] instanceof java.sql.Timestamp t ? t.toLocalDateTime() : l[2]);
            m.put("enviadoPor", l[3]);
            m.put("observacao", l[4]);
            r.add(m);
        }
        return r;
    }

    @Transactional
    public Map<String, Object> registrarEnvio(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        YearMonth ym = competencia(texto(p, "competencia"));
        String formulario = texto(p, "formulario");
        if (formulario == null || !(CcihDddRules.TIPOS_UTI.containsKey(formulario) || "DDD".equals(formulario))) {
            throw new IllegalArgumentException("Formulario invalido.");
        }
        if (!ym.atEndOfMonth().isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("O mes ainda nao terminou: a ANVISA recebe o mes fechado.");
        }
        String obs = texto(p, "observacao");
        String dados;
        try {
            dados = json.writeValueAsString(relatorio(ym.toString(), u));
        } catch (Exception e) {
            dados = null;
        }
        em.createNativeQuery("""
                INSERT INTO ccih_notificacao_envio (unidade, competencia, formulario, enviado_em, enviado_por, observacao, dados)
                VALUES (:un, :comp, :form, :agora, :por, :obs, :dados)""")
                .setParameter("un", un).setParameter("comp", ym.toString()).setParameter("form", formulario)
                .setParameter("agora", LocalDateTime.now()).setParameter("por", nome(u))
                .setParameter("obs", obs == null ? null : (obs.length() > 500 ? obs.substring(0, 500) : obs))
                .setParameter("dados", dados).executeUpdate();
        log(un, "CCIH | notificacao ANVISA " + formulario + " de " + ym + " registrada como enviada por " + u.matricula());
        return Map.of("competencia", ym.toString(), "formulario", formulario);
    }
}
