package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Custo por centro (absorcao com rateio sequencial) e custo estimado de cada internacao. */
@ApplicationScoped
public class CustosService {

    /** Saidas valorizadas do almoxarifado (quantidade negativa no banco); devolucao, positiva, abate. Hora gravada em UTC pela entidade JPA. */
    private static final String MATERIAL = "SELECT upper(trim(m.setor)) AS setor, sum(-m.quantidade * coalesce(m.custounitario, 0)) AS valor "
            + "FROM almox_movimentacao m WHERE upper(trim(m.unidade)) = upper(:un) AND m.tipo IN ('SAIDA','DEVOLUCAO') AND m.setor IS NOT NULL "
            + "AND m.datamovimentacao - interval '3 hours' >= :de AND m.datamovimentacao - interval '3 hours' < :ate GROUP BY 1";

    @Inject
    HospDb h;

    public Map<String, Object> cadastro(Ator ator) {
        return p("centros", centros(ator), "rateios", h.lista("SELECT r.* FROM custo_rateio r JOIN custo_centro c ON c.id = r.idorigem WHERE c.unidade = :un", "un", ator.unidade()),
                "setores_censo", h.lista("SELECT idsetorcenso AS id, trim(setor) AS nome FROM setorcenso WHERE upper(trim(unidade)) = upper(:un) ORDER BY setor", "un", ator.unidade()),
                "setores_almox", h.lista("SELECT DISTINCT trim(setor) AS nome FROM almox_movimentacao WHERE upper(trim(unidade)) = upper(:un) AND coalesce(trim(setor), '') <> '' ORDER BY 1", "un", ator.unidade()));
    }

    private List<Map<String, Object>> centros(Ator ator) {
        return h.lista("SELECT * FROM custo_centro WHERE unidade = :un ORDER BY CASE tipo WHEN 'ADMINISTRATIVO' THEN 0 WHEN 'AUXILIAR' THEN 1 ELSE 2 END, ordem_rateio, nome", "un", ator.unidade());
    }

    @Transactional
    public void salvarCentro(Ator ator, Entrada e) {
        long id = e.tem("id") ? e.id("id", "Centro") : 0;
        String codigo = e.exigido("codigo", "Código", 20);
        if (h.contar("SELECT count(*) FROM custo_centro WHERE unidade = :un AND codigo = :c AND id <> :id", "un", ator.unidade(), "c", codigo, "id", id) > 0) {
            throw HospErro.conflito("Já existe centro com o código " + codigo + ".");
        }
        String almox = e.texto("setor_almox", "Setor no almoxarifado", 80);
        Integer censo = e.inteiro("setor_censo", "Setor do censo", 1, Integer.MAX_VALUE);
        // O mesmo setor em dois centros contaria o custo duas vezes.
        if (h.contar("SELECT count(*) FROM custo_centro WHERE unidade = :un AND ativo AND id <> :id AND (upper(setor_almox) = upper(CAST(:a AS varchar)) OR setor_censo = CAST(:s AS bigint))",
                "un", ator.unidade(), "id", id, "a", almox, "s", censo) > 0) throw HospErro.conflito("Esse setor já está ligado a outro centro.");
        Map<String, Object> c = p("codigo", codigo, "nome", e.exigido("nome", "Nome", 80), "tipo", e.opcao("tipo", "Tipo", List.of("ADMINISTRATIVO", "AUXILIAR", "FINAL")),
                "ordem_rateio", e.tem("ordem_rateio") ? e.inteiroExigido("ordem_rateio", "Ordem", 1, 99) : 1, "setor_almox", almox, "setor_censo", censo,
                "unidade_producao", e.exigido("unidade_producao", "O que o centro produz", 40));
        if (id > 0) {
            h.travar("custo_centro", id, ator);
            c.put("ativo", e.logico("ativo"));
            h.alterar("custo_centro", id, c);
        } else {
            c.put("unidade", ator.unidade());
            h.inserir("custo_centro", c);
        }
        h.log(ator, "CUSTOS", "salvou o centro de custo " + codigo, null);
    }

    @Transactional
    public void salvarRateio(Ator ator, long origem, Entrada e) {
        CustoRules.Centro de = centro(h.travar("custo_centro", origem, ator));
        double soma = 0;
        h.executar("DELETE FROM custo_rateio WHERE idorigem = :o", "o", origem);
        for (Entrada l : e.lista("destinos")) {
            Map<String, Object> d = h.travar("custo_centro", l.id("iddestino", "Centro de destino"), ator);
            if (!CustoRules.podeRepassar(de, centro(d))) throw HospErro.invalido("O rateio só vai para centros seguintes na ordem: " + d.get("nome") + " não pode receber deste.");
            java.math.BigDecimal pc = l.numeroExigido("percentual", "Percentual", "0.001", "100");
            soma += pc.doubleValue();
            h.executar("INSERT INTO custo_rateio (idorigem, iddestino, percentual) VALUES (:o, :d, :p)", "o", origem, "d", longo(d.get("id")), "p", pc);
        }
        if (soma > 100.001) throw HospErro.invalido("Os percentuais somam mais de 100%.");
        h.log(ator, "CUSTOS", "definiu o rateio do centro " + origem, null);
    }

    private static CustoRules.Centro centro(Map<String, Object> c) {
        return new CustoRules.Centro(longo(c.get("id")), texto(c.get("tipo")), inteiro(c.get("ordem_rateio")));
    }

    public List<Map<String, Object>> lancamentos(Ator ator, String comp) {
        return h.lista("SELECT l.*, c.nome AS centro FROM custo_lancamento l JOIN custo_centro c ON c.id = l.idcentro WHERE l.unidade = :un AND l.competencia = :c ORDER BY l.id DESC", "un", ator.unidade(), "c", comp);
    }

    @Transactional
    public void lancar(Ator ator, String comp, Entrada e) {
        Map<String, Object> c = h.travar("custo_centro", e.id("idcentro", "Centro"), ator);
        h.inserir("custo_lancamento", p("unidade", ator.unidade(), "idcentro", longo(c.get("id")), "competencia", comp,
                "grupo", e.opcao("grupo", "Grupo", List.of("PESSOAL", "MATERIAL", "MEDICAMENTO", "TERCEIROS", "UTILIDADES", "MANUTENCAO", "OUTROS")),
                "descricao", e.texto("descricao", "Descrição", 200), "valor", e.numeroExigido("valor", "Valor", "-99999999", "999999999"), "lancado_por", ator.assinatura()));
        h.log(ator, "CUSTOS", "lançou custo no centro " + c.get("nome") + " (" + comp + ")", null);
    }

    /** Correcao por estorno: o lancamento original continua no extrato. */
    @Transactional
    public void estornar(Ator ator, long id) {
        Map<String, Object> l = h.travar("custo_lancamento", id, ator);
        String marca = "Estorno do lançamento " + id;
        if (texto(l.get("descricao")).startsWith("Estorno do")) throw HospErro.conflito("Um estorno não pode ser estornado.");
        if (h.contar("SELECT count(*) FROM custo_lancamento WHERE unidade = :un AND descricao = :d", "un", ator.unidade(), "d", marca) > 0) throw HospErro.conflito("Lançamento já estornado.");
        h.inserir("custo_lancamento", p("unidade", ator.unidade(), "idcentro", longo(l.get("idcentro")), "competencia", l.get("competencia"), "grupo", l.get("grupo"),
                "descricao", marca, "valor", ((java.math.BigDecimal) l.get("valor")).negate(), "lancado_por", ator.assinatura()));
        h.log(ator, "CUSTOS", "estornou o lançamento " + id, null);
    }

    @Transactional
    public void producao(Ator ator, String comp, Entrada e) {
        Map<String, Object> c = h.travar("custo_centro", e.id("idcentro", "Centro"), ator);
        h.executar("INSERT INTO custo_producao (idcentro, competencia, quantidade) VALUES (:c, :m, :q) ON CONFLICT (idcentro, competencia) DO UPDATE SET quantidade = EXCLUDED.quantidade",
                "c", longo(c.get("id")), "m", comp, "q", e.numeroExigido("quantidade", "Produção", "0", "99999999"));
        h.log(ator, "CUSTOS", "informou a produção do centro " + c.get("nome") + " (" + comp + ")", null);
    }

    public Map<String, Object> apuracao(Ator ator, String comp) {
        YearMonth m = YearMonth.parse(comp);
        LocalDate de = m.atDay(1);
        LocalDate ate = m.plusMonths(1).atDay(1);
        List<Map<String, Object>> centros = centros(ator).stream().filter(c -> HospDb.sim(c.get("ativo"))).toList();
        Map<String, Double> material = new HashMap<>();
        h.lista(MATERIAL, "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.atStartOfDay()).forEach(r -> material.put(texto(r.get("setor")), num(r.get("valor"))));
        Map<Long, Double> lancado = mapa(h.lista("SELECT idcentro AS id, sum(valor) AS v FROM custo_lancamento WHERE unidade = :un AND competencia = :c GROUP BY 1", "un", ator.unidade(), "c", comp));
        Map<Long, Double> informada = mapa(h.lista("SELECT p.idcentro AS id, p.quantidade AS v FROM custo_producao p JOIN custo_centro c ON c.id = p.idcentro WHERE c.unidade = :un AND p.competencia = :c", "un", ator.unidade(), "c", comp));
        Map<Long, Double> dias = new HashMap<>();
        // Quem entrou e saiu no mesmo dia nao soma dia no censo, mas ocupou o leito: conta um paciente-dia.
        porBam(diasInternados(ator, de, ate)).values().forEach(g -> {
            g.forEach(r -> dias.merge(longo(r.get("idsetor")), num(r.get("dias")), Double::sum));
            if (g.stream().allMatch(r -> num(r.get("dias_total")) == 0)) dias.merge(longo(g.get(g.size() - 1).get("idsetor")), 1.0, Double::sum);
        });
        Map<Long, Double> diretos = new LinkedHashMap<>();
        Map<Long, Double> materialDo = new HashMap<>();
        for (Map<String, Object> c : centros) {
            long id = longo(c.get("id"));
            double mat = c.get("setor_almox") == null ? 0 : material.getOrDefault(texto(c.get("setor_almox")).trim().toUpperCase(), 0.0);
            materialDo.put(id, mat);
            diretos.put(id, mat + lancado.getOrDefault(id, 0.0));
        }
        List<CustoRules.Rateio> rateios = h.lista("SELECT r.* FROM custo_rateio r JOIN custo_centro c ON c.id = r.idorigem WHERE c.unidade = :un", "un", ator.unidade()).stream()
                .map(r -> new CustoRules.Rateio(longo(r.get("idorigem")), longo(r.get("iddestino")), num(r.get("percentual")))).toList();
        Map<Long, Double> total = CustoRules.ratear(centros.stream().map(CustosService::centro).toList(), diretos, rateios);
        List<Map<String, Object>> linhas = centros.stream().map(c -> {
            long id = longo(c.get("id"));
            // Sem producao informada, o centro ligado a um setor do censo usa o paciente-dia.
            Double prod = informada.containsKey(id) ? informada.get(id) : c.get("setor_censo") == null ? null : dias.get(longo(c.get("setor_censo")));
            double t = total.get(id);
            return p("id", id, "codigo", c.get("codigo"), "nome", c.get("nome"), "tipo", c.get("tipo"), "unidade_producao", c.get("unidade_producao"), "setor_censo", c.get("setor_censo"),
                    "material", cent(materialDo.get(id)), "lancado", cent(lancado.getOrDefault(id, 0.0)), "direto", cent(diretos.get(id)), "total", cent(t),
                    "producao", prod, "unitario", prod == null || prod <= 0 ? null : cent(t / prod));
        }).toList();
        return p("competencia", comp, "centros", linhas, "total", cent(diretos.values().stream().mapToDouble(Double::doubleValue).sum()),
                "material_sem_centro", cent(material.entrySet().stream().filter(x -> centros.stream().noneMatch(c -> c.get("setor_almox") != null
                        && texto(c.get("setor_almox")).trim().toUpperCase().equals(x.getKey()))).mapToDouble(Map.Entry::getValue).sum()));
    }

    /**
     * Dias no leito por BAM e setor, contados como no censo e no BI (data final menos a de internacao), de :de ate antes de :ate.
     * Cada movimentacao comeca onde a anterior terminou, porque a transferencia repete a data da internacao, e de alocacoes abertas
     * repetidas vale a ultima. Alta sem data valida fica de fora (ver semData). Internacao digitada mais de 3 dias antes da abertura
     * do BAM e erro de digitacao: vale a data do BAM, com aviso.
     */
    private static final String MOVIMENTOS = "SELECT n.nbam AS bam, n.idninternado AS id, p.nome AS paciente, s.idsetorcenso AS idsetor, trim(s.setor) AS setor, n.alta IS NOT TRUE AS aberta, "
            + "coalesce(CAST(b.data AS date) - CAST(n.diainternacao AS date) > 3, false) AS conferir, "
            + "CASE WHEN CAST(b.data AS date) - CAST(n.diainternacao AS date) > 3 THEN CAST(b.data AS date) ELSE CAST(n.diainternacao AS date) END AS entrada, "
            + "CASE WHEN n.alta THEN CAST(n.datadaacao AS date) ELSE CAST(:hoje AS date) END AS saida, "
            + "row_number() OVER (PARTITION BY n.nbam, n.alta IS TRUE ORDER BY n.idninternado DESC) AS ordem "
            + "FROM novointernado n JOIN localcenso c ON c.idsetorlocalcenso = n.local_idsetorlocalcenso JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
            + "LEFT JOIN bam b ON b.idbam = n.nbam LEFT JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente WHERE upper(trim(c.unidade)) = upper(:un)";

    private List<Map<String, Object>> diasInternados(Ator ator, LocalDate de, LocalDate ate) {
        LocalDate hoje = LocalDate.now();
        return h.lista("WITH mov AS (" + MOVIMENTOS + "), trecho AS (SELECT m.*, greatest(m.entrada, max(m.saida) OVER (PARTITION BY m.bam ORDER BY m.aberta, m.id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING)) AS ini "
                + "FROM mov m WHERE m.saida >= m.entrada AND m.saida <= :hoje AND (NOT m.aberta OR m.ordem = 1)) "
                + "SELECT t.bam, t.paciente, t.idsetor, t.setor, t.aberta, t.conferir, t.entrada, greatest(0, least(t.saida, CAST(:fim AS date)) - greatest(t.ini, CAST(:de AS date))) AS dias, "
                + "greatest(0, least(t.saida, CAST(:fim AS date)) - t.ini) AS dias_total FROM trecho t WHERE t.entrada < :ate "
                + "AND t.bam IN (SELECT x.bam FROM trecho x WHERE x.entrada < :ate AND x.saida >= :de) ORDER BY t.bam, t.aberta, t.id",
                "un", ator.unidade(), "hoje", hoje, "de", de, "ate", ate, "fim", ate.isAfter(hoje) ? hoje : ate);
    }

    /** BAMs com alta sem data, ou com data futura, e sem outra movimentacao valida: nao da para saber quantos dias ficaram. */
    private List<Map<String, Object>> semData(Ator ator, LocalDate ate) {
        return h.lista("WITH mov AS (" + MOVIMENTOS + ") SELECT m.bam, max(m.paciente) AS paciente FROM mov m WHERE m.entrada <= :ate GROUP BY m.bam HAVING bool_and(m.saida IS NULL OR m.saida > :hoje) ORDER BY m.bam",
                "un", ator.unidade(), "hoje", LocalDate.now(), "ate", ate);
    }

    private static Map<Long, List<Map<String, Object>>> porBam(List<Map<String, Object>> linhas) {
        Map<Long, List<Map<String, Object>>> r = new LinkedHashMap<>();
        linhas.forEach(l -> r.computeIfAbsent(longo(l.get("bam")), k -> new ArrayList<>()).add(l));
        return r;
    }

    /** Custo de cada internacao no periodo (datas inclusive) e desde a entrada: procedimentos lancados mais o leito, se houver diaria. */
    public Map<String, Object> pacientes(Ator ator, LocalDate de, LocalDate ate) {
        if (de.isAfter(ate)) throw HospErro.invalido("O início do período é depois do fim.");
        List<Map<String, Object>> l = diasInternados(ator, de, ate.plusDays(1));
        Map<Long, String> setores = new LinkedHashMap<>();
        l.forEach(r -> setores.put(longo(r.get("idsetor")), texto(r.get("setor"))));
        Map<Long, CustoRules.Trecho> diarias = diarias(ator, setores, YearMonth.from(ate));
        Map<Long, Map<String, Object>> procedimentos = procedimentos(l, de, ate);
        List<Map<String, Object>> pacientes = porBam(l).entrySet().stream().map(x -> {
            List<Map<String, Object>> g = x.getValue();
            Map<String, Object> v = procedimentos.getOrDefault(x.getKey(), Map.of());
            List<CustoRules.Trecho> trechos = g.stream().map(r -> {
                CustoRules.Trecho d = diarias.get(longo(r.get("idsetor")));
                return new CustoRules.Trecho(d == null ? null : d.diaria(), d == null ? null : d.origem(), num(r.get("dias")), num(r.get("dias_total")));
            }).toList();
            // Com diaria do setor, as diarias SUS lancadas (080201) contariam o leito duas vezes.
            String sufixo = trechos.stream().anyMatch(t -> t.diaria() != null) ? "_sem_diaria" : "";
            CustoRules.Estimativa e = CustoRules.estimar(trechos, num(v.get("periodo" + sufixo)), num(v.get("total" + sufixo)));
            return p("bam", x.getKey(), "paciente", g.get(0).get("paciente"), "setor", g.stream().map(r -> texto(r.get("setor"))).distinct().collect(Collectors.joining(", ")),
                    "entrada", g.stream().map(r -> texto(r.get("entrada"))).min(String::compareTo).orElse(null), "internado", g.stream().anyMatch(r -> HospDb.sim(r.get("aberta"))),
                    "conferir_entrada", g.stream().anyMatch(r -> HospDb.sim(r.get("conferir"))),
                    "dias", g.stream().mapToDouble(r -> num(r.get("dias"))).sum(), "dias_total", g.stream().mapToDouble(r -> num(r.get("dias_total"))).sum(),
                    "quantidade", num(v.get("quantidade")), "procedimentos", cent(num(v.get("total"))), "procedimentos_periodo", cent(num(v.get("periodo"))),
                    "leito", e.leito(), "leito_total", e.leitoTotal(), "custo", e.custo(), "custo_total", e.total(), "origem_custo", e.origem());
        }).toList();
        return p("pacientes", pacientes, "sem_data", semData(ator, ate), "setores_sem_diaria", setores.entrySet().stream()
                .filter(s -> !diarias.containsKey(s.getKey())).map(Map.Entry::getValue).distinct().sorted().toList());
    }

    /** Diaria de cada setor: a apurada nos centros de custo; sem ela, a informada pela unidade. Sem nenhuma, o setor fica sem diaria. */
    private Map<Long, CustoRules.Trecho> diarias(Ator ator, Map<Long, String> setores, YearMonth fim) {
        Map<Long, CustoRules.Trecho> r = new HashMap<>();
        if (h.contar("SELECT count(*) FROM custo_centro WHERE unidade = :un AND ativo AND setor_censo IS NOT NULL", "un", ator.unidade()) > 0) {
            for (YearMonth m : CustoRules.mesesDaDiaria(fim, YearMonth.now())) {
                for (Object o : (List<?>) apuracao(ator, m.toString()).get("centros")) {
                    Map<?, ?> c = (Map<?, ?>) o;
                    // Diaria zero e centro sem custo lancado no mes, nao internacao de graca.
                    if (c.get("setor_censo") != null && num(c.get("unitario")) > 0) r.putIfAbsent(longo(c.get("setor_censo")), new CustoRules.Trecho(num(c.get("unitario")), "APURADO", 0, 0));
                }
                if (r.keySet().containsAll(setores.keySet())) break;
            }
        }
        h.lista("SELECT setor_censo, valor FROM custo_diaria WHERE unidade = :un", "un", ator.unidade())
                .forEach(d -> r.putIfAbsent(longo(d.get("setor_censo")), new CustoRules.Trecho(num(d.get("valor")), "INFORMADA", 0, 0)));
        return r;
    }

    public List<Map<String, Object>> diariasInformadas(Ator ator) {
        return h.lista("SELECT s.idsetorcenso AS id, trim(s.setor) AS nome, d.valor, d.informado_por, d.informado_em FROM setorcenso s LEFT JOIN custo_diaria d ON d.setor_censo = s.idsetorcenso AND d.unidade = :un "
                + "WHERE upper(trim(s.unidade)) = upper(:un) AND coalesce(s.excluido, false) = false ORDER BY s.setor", "un", ator.unidade());
    }

    /** Valor em branco apaga a diaria informada do setor. */
    @Transactional
    public void salvarDiarias(Ator ator, Entrada e) {
        for (Entrada d : e.lista("diarias")) {
            long setor = d.id("id", "Setor");
            Map<String, Object> s = h.um("SELECT trim(setor) AS nome FROM setorcenso WHERE idsetorcenso = :id AND upper(trim(unidade)) = upper(:un)", "id", setor, "un", ator.unidade());
            if (s == null) throw HospErro.naoEncontrado("Setor não encontrado nesta unidade.");
            java.math.BigDecimal valor = d.numero("valor", "Diária de " + s.get("nome"), "0.01", "99999");
            if (valor == null) h.executar("DELETE FROM custo_diaria WHERE unidade = :un AND setor_censo = :s", "un", ator.unidade(), "s", setor);
            else h.executar("INSERT INTO custo_diaria (unidade, setor_censo, valor, informado_por) VALUES (:un, :s, :v, :p) ON CONFLICT (unidade, setor_censo) "
                    + "DO UPDATE SET valor = EXCLUDED.valor, informado_por = EXCLUDED.informado_por, informado_em = now()", "un", ator.unidade(), "s", setor, "v", valor, "p", ator.assinatura());
            h.log(ator, "CUSTOS", valor == null ? "apagou a diária informada de " + s.get("nome") : "informou a diária de " + s.get("nome") + ": R$ " + valor.toPlainString(), null);
        }
    }

    /**
     * Procedimentos de cada BAM, com o mesmo total da Fatura do paciente (faturadopacientedetalhado.jrxml; mudou aqui, mude la): SIGTAP
     * mais recente ou, se o codigo saiu da tabela, o valor gravado. Internado usa o preco hospitalar (SH + SP) e, sem ele, o ambulatorial
     * (SA): sao precos alternativos do mesmo procedimento, somar cobraria duas vezes. Fora os cancelados e substituidos. afaturar.data e texto.
     */
    private Map<Long, Map<String, Object>> procedimentos(List<Map<String, Object>> linhas, LocalDate de, LocalDate ate) {
        if (linhas.isEmpty()) return Map.of();
        String bams = linhas.stream().map(r -> String.valueOf(longo(r.get("bam")))).distinct().collect(Collectors.joining(","));
        Map<Long, Map<String, Object>> m = new HashMap<>();
        h.lista("WITH item AS (SELECT a.bam, trim(a.procedimento) AS cod, a.pa_sa, a.pa_sp, a.pa_sh, "
                + "CASE WHEN a.data ~ '^[0-9]{4}[-/][0-9]{2}[-/][0-9]{2}' THEN substr(a.data, 1, 4) || '-' || substr(a.data, 6, 2) || '-' || substr(a.data, 9, 2) "
                + "WHEN a.data ~ '^[0-9]{2}[-/][0-9]{2}[-/][0-9]{4}' THEN substr(a.data, 7, 4) || '-' || substr(a.data, 4, 2) || '-' || substr(a.data, 1, 2) END AS dia FROM afaturar a "
                + "WHERE a.bam IN (" + bams + ") AND coalesce(a.status, '') NOT IN ('CANCELADO','SUBSTITUIDO')), "
                + "preco AS (SELECT DISTINCT ON (trim(ps.pa_id) || trim(ps.pa_dv)) trim(ps.pa_id) || trim(ps.pa_dv) AS cod, ps.pa_sa, ps.pa_sp, ps.pa_sh "
                + "FROM s_proced ps WHERE trim(ps.pa_id) || trim(ps.pa_dv) IN (SELECT cod FROM item) ORDER BY trim(ps.pa_id) || trim(ps.pa_dv), ps.pa_cmp DESC), "
                + "valor AS (SELECT i.bam, i.cod LIKE '080201%' AS diaria, i.dia >= :de AS dentro, coalesce(t.pa_sa, i.pa_sa, 0) AS sa, coalesce(t.pa_sp, i.pa_sp, 0) + coalesce(t.pa_sh, i.pa_sh, 0) AS hosp "
                + "FROM item i LEFT JOIN preco t ON t.cod = i.cod WHERE i.dia IS NULL OR i.dia <= :ate), "
                + "linha AS (SELECT bam, coalesce(diaria, false) AS diaria, coalesce(dentro, false) AS dentro, CASE WHEN hosp > 0 THEN hosp ELSE sa END AS v FROM valor) "
                + "SELECT bam, count(*) AS quantidade, sum(v) AS total, sum(v) FILTER (WHERE dentro) AS periodo, sum(v) FILTER (WHERE NOT diaria) AS total_sem_diaria, "
                + "sum(v) FILTER (WHERE dentro AND NOT diaria) AS periodo_sem_diaria FROM linha GROUP BY bam",
                "de", de.toString(), "ate", ate.toString()).forEach(r -> m.put(longo(r.get("bam")), r));
        return m;
    }

    private static Map<Long, Double> mapa(List<Map<String, Object>> linhas) {
        Map<Long, Double> m = new HashMap<>();
        linhas.forEach(r -> m.put(longo(r.get("id")), num(r.get("v"))));
        return m;
    }

    private static double num(Object v) {
        return v == null ? 0 : ((Number) v).doubleValue();
    }

    private static double cent(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
