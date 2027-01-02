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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Custo por centro (absorcao com rateio sequencial) e custo estimado de cada internacao. */
@ApplicationScoped
public class CustosService {

    /** Saidas valorizadas do almoxarifado; devolucao ao estoque abate. Hora gravada em UTC pela entidade JPA. */
    private static final String MATERIAL = "SELECT upper(trim(m.setor)) AS setor, sum(CASE WHEN m.tipo = 'DEVOLUCAO' THEN -1 ELSE 1 END * m.quantidade * coalesce(m.custounitario, 0)) AS valor "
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
        diasInternados(ator, de, ate).forEach(r -> dias.merge(longo(r.get("idsetor")), num(r.get("dias")), Double::sum));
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

    /** Dias de cada internacao dentro do mes, pelo setor em que o paciente esta ou estava na saida. */
    private List<Map<String, Object>> diasInternados(Ator ator, LocalDate de, LocalDate ate) {
        LocalDate fim = ate.isAfter(LocalDate.now().plusDays(1)) ? LocalDate.now().plusDays(1) : ate;
        return h.lista("SELECT x.bam, x.paciente, x.idsetor, x.setor, greatest(1, x.fim - x.ini) AS dias FROM (SELECT n.nbam AS bam, p.nome AS paciente, s.idsetorcenso AS idsetor, trim(s.setor) AS setor, "
                + "greatest(CAST(n.diainternacao AS date), CAST(:de AS date)) AS ini, least(CASE WHEN n.alta THEN coalesce(CAST(n.datadaacao AS date), CAST(:fim AS date)) ELSE CAST(:fim AS date) END, CAST(:fim AS date)) AS fim "
                + "FROM novointernado n JOIN localcenso c ON c.idsetorlocalcenso = n.local_idsetorlocalcenso JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                + "LEFT JOIN bam b ON b.idbam = n.nbam LEFT JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente WHERE upper(trim(c.unidade)) = upper(:un)) x WHERE x.fim >= x.ini",
                "un", ator.unidade(), "de", de, "fim", fim);
    }

    public Map<String, Object> pacientes(Ator ator, String comp) {
        YearMonth m = YearMonth.parse(comp);
        Map<Long, Double> diaria = new HashMap<>();
        ((List<?>) apuracao(ator, comp).get("centros")).forEach(o -> {
            Map<?, ?> c = (Map<?, ?>) o;
            if (c.get("setor_censo") != null && c.get("unitario") != null) diaria.put(longo(c.get("setor_censo")), num(c.get("unitario")));
        });
        List<Map<String, Object>> l = diasInternados(ator, m.atDay(1), m.plusMonths(1).atDay(1));
        l.forEach(r -> {
            Double d = diaria.get(longo(r.get("idsetor")));
            r.put("diaria", d);
            r.put("custo", d == null ? null : cent(d * num(r.get("dias"))));
        });
        return p("pacientes", l, "setores_sem_custo", l.stream().filter(r -> r.get("custo") == null).map(r -> texto(r.get("setor"))).distinct().sorted().toList());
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
