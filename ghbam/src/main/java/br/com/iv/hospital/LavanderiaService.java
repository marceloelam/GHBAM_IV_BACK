package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import br.com.iv.almoxarifado.PedidoMovimentado;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Lavanderia: roupa suja e limpa por peso, relave, enxoval e evasao. */
@ApplicationScoped
public class LavanderiaService {

    /** Entregas de rouparia do almoxarifado para a lavanderia, ja descontado o que foi devolvido. */
    private static final String ENTREGAS = "SELECT r.idrequisicao, i.iditem, i.descricao, i.unidademedida, sum(-m.quantidade) AS quantidade, max(r.dataatendimento - interval '3 hours') AS em "
            + "FROM almox_requisicao r JOIN almox_movimentacao m ON m.idrequisicao = r.idrequisicao AND m.tipo IN ('SAIDA','DEVOLUCAO') JOIN almox_item i ON i.iditem = m.iditem "
            + "WHERE upper(trim(r.unidade)) = upper(:un) AND i.grupo = 'ROUPARIA' AND upper(r.setor) SIMILAR TO '%(LAVANDERIA|ROUPARIA|HOTELARIA)%' ";

    @Inject
    HospDb h;

    public Map<String, Object> painel(Ator ator, LocalDate de, LocalDate ate) {
        Object[] x = { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay() };
        String filtro = " FROM lav_movimento WHERE unidade = :un AND em >= :de AND em < :ate ";
        Map<String, Object> g = h.um("SELECT coalesce(sum(peso_kg) FILTER (WHERE tipo = 'SUJA'), 0) AS suja, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'SUJA' AND infectante), 0) AS infectante, "
                + "coalesce(sum(peso_kg) FILTER (WHERE tipo = 'LIMPA'), 0) AS limpa, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'RELAVE'), 0) AS relave, "
                + "coalesce(sum(quantidade) FILTER (WHERE tipo = 'BAIXA'), 0) AS baixas" + filtro, x);
        Map<String, Object> dias = h.um("SELECT coalesce(sum(greatest(1, x.fim - x.ini)), 0) AS n FROM (SELECT greatest(CAST(n.diainternacao AS date), CAST(:de AS date)) AS ini, "
                + "least(CASE WHEN n.alta THEN coalesce(CAST(n.datadaacao AS date), CAST(:fim AS date)) ELSE CAST(:fim AS date) END, CAST(:fim AS date)) AS fim FROM novointernado n "
                + "JOIN localcenso c ON c.idsetorlocalcenso = n.local_idsetorlocalcenso WHERE upper(trim(c.unidade)) = upper(:un)) x WHERE x.fim >= x.ini",
                "un", ator.unidade(), "de", de, "fim", ate.isAfter(LocalDate.now()) ? LocalDate.now().plusDays(1) : ate.plusDays(1));
        int n = inteiro(dias.get("n"));
        double limpa = ((Number) g.get("limpa")).doubleValue();
        g.put("paciente_dia", n);
        g.put("kg_paciente_dia", n == 0 ? null : Math.round(limpa / n * 100) / 100.0);
        double relave = ((Number) g.get("relave")).doubleValue();
        g.put("taxa_relave", limpa + relave == 0 ? null : Math.round(relave / (limpa + relave) * 1000) / 10.0);
        return p("geral", g, "movimentos", h.lista("SELECT m.*, p.nome AS peca FROM lav_movimento m LEFT JOIN lav_peca p ON p.id = m.idpeca WHERE m.unidade = :un AND m.em >= :de AND m.em < :ate ORDER BY m.em DESC, m.id DESC LIMIT 1000", x),
                "setores", h.lista("SELECT coalesce(setor, '-') AS setor, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'SUJA'), 0) AS suja, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'LIMPA'), 0) AS limpa" + filtro + "AND tipo IN ('SUJA','LIMPA') GROUP BY 1 ORDER BY 2 DESC", x),
                "pecas", h.lista("SELECT p.*, coalesce((SELECT sum(quantidade) FROM lav_movimento m WHERE m.idpeca = p.id AND m.tipo = 'BAIXA' AND m.em >= :de AND m.em < :ate), 0) AS baixas FROM lav_peca p WHERE p.unidade = :un AND p.ativo ORDER BY p.nome", x),
                "entregas", h.lista(ENTREGAS + "AND r.dataatendimento > now() - interval '90 days' AND NOT EXISTS (SELECT 1 FROM lav_entrega_almox l WHERE l.idrequisicao = r.idrequisicao AND l.iditem = i.iditem) "
                        + "GROUP BY 1, 2, 3, 4 HAVING sum(-m.quantidade) > 0 ORDER BY 6, 1", "un", ator.unidade()));
    }

    /** Primeira vez de um item: diz qual peca do enxoval ele e. Dali em diante a entrega entra sozinha. */
    @Transactional
    public void receber(Ator ator, Entrada e) {
        long req = e.id("idrequisicao", "Pedido");
        long item = e.id("iditem", "Item");
        Map<String, Object> pc = h.travar("lav_peca", e.id("idpeca", "Peça"), ator);
        if (entrega(ator.unidade(), req, item) == null) throw HospErro.naoEncontrado("Entrega não encontrada nesta unidade.");
        h.executar("INSERT INTO lav_peca_almox (iditem, idpeca, fator) VALUES (:i, :p, :f) ON CONFLICT (iditem) DO UPDATE SET idpeca = excluded.idpeca, fator = excluded.fator",
                "i", item, "p", longo(pc.get("id")), "f", e.inteiroExigido("fator", "Peças por unidade", 1, 1000));
        if (!sincronizar(ator, req, item)) throw HospErro.conflito("Essa entrega já foi lançada no enxoval.");
    }

    /** Entrega que a equipe ja tinha lancado a mao: sai da lista sem somar de novo. */
    @Transactional
    public void dispensar(Ator ator, Entrada e) {
        long req = e.id("idrequisicao", "Pedido");
        long item = e.id("iditem", "Item");
        if (entrega(ator.unidade(), req, item) == null) throw HospErro.naoEncontrado("Entrega não encontrada nesta unidade.");
        if (h.executar("INSERT INTO lav_entrega_almox (idrequisicao, iditem, dispensado_por) VALUES (:r, :i, :por) ON CONFLICT DO NOTHING", "r", req, "i", item, "por", ator.assinatura()) == 0) {
            throw HospErro.conflito("Essa entrega já foi tratada.");
        }
        h.log(ator, "LAVANDERIA", "marcou como já lançada a entrega do pedido " + req + " do almoxarifado", null);
    }

    void aoMovimentarPedido(@Observes PedidoMovimentado m) {
        Ator almoxarife = new Ator(m.usuario(), "Almoxarifado", m.unidade(), null);
        h.lista("SELECT DISTINCT ri.iditem FROM almox_requisicao_item ri JOIN lav_peca_almox l ON l.iditem = ri.iditem WHERE ri.idrequisicao = :r ORDER BY 1", "r", m.idrequisicao())
                .forEach(i -> sincronizar(almoxarife, m.idrequisicao(), longo(i.get("iditem"))));
    }

    private Map<String, Object> entrega(String unidade, long req, long item) {
        return h.um(ENTREGAS + "AND r.idrequisicao = :r AND i.iditem = :i GROUP BY 1, 2, 3, 4", "un", unidade, "r", req, "i", item);
    }

    /** Lanca no enxoval so a diferenca entre o que esta com a lavanderia e o que ja entrou; repetir nao duplica. */
    private boolean sincronizar(Ator ator, long req, long item) {
        Map<String, Object> ent = entrega(ator.unidade(), req, item);
        Map<String, Object> lig = h.um("SELECT l.idpeca, l.fator FROM lav_peca_almox l JOIN lav_peca p ON p.id = l.idpeca WHERE l.iditem = :i", "i", item);
        if (ent == null || lig == null) return false;
        Map<String, Object> pc = h.travar("lav_peca", longo(lig.get("idpeca")), ator);
        Map<String, Object> ja = h.um("SELECT quantidade, dispensado_por FROM lav_entrega_almox WHERE idrequisicao = :r AND iditem = :i", "r", req, "i", item);
        if (ja != null && ja.get("dispensado_por") != null) return false;
        BigDecimal agora = new BigDecimal(texto(ent.get("quantidade")));
        BigDecimal antes = ja == null ? BigDecimal.ZERO : new BigDecimal(texto(ja.get("quantidade")));
        int total = inteiro(pc.get("total"));
        int n = Math.max(-total, pecasDaEntrega(antes, agora, inteiro(lig.get("fator"))));
        h.executar("INSERT INTO lav_entrega_almox (idrequisicao, iditem, quantidade) VALUES (:r, :i, :q) ON CONFLICT (idrequisicao, iditem) DO UPDATE SET quantidade = excluded.quantidade",
                "r", req, "i", item, "q", agora);
        if (n == 0) return false;
        h.alterar("lav_peca", longo(pc.get("id")), p("total", total + n, "ativo", true));
        h.inserir("lav_movimento", p("unidade", ator.unidade(), "tipo", n > 0 ? "COMPRA" : "DEVOLUCAO", "em", LocalDateTime.now().withNano(0), "por", ator.assinatura(),
                "idpeca", longo(pc.get("id")), "quantidade", Math.abs(n), "observacao", (n > 0 ? "Entregue pelo" : "Devolvida ao") + " almoxarifado, pedido " + req));
        h.log(ator, "LAVANDERIA", (n > 0 ? "recebeu " : "devolveu ") + Math.abs(n) + " de " + pc.get("nome") + (n > 0 ? " do" : " ao") + " almoxarifado, pedido " + req, null);
        return true;
    }

    /** Pecas a somar (ou tirar) quando a quantidade entregue passa de "antes" para "agora". */
    static int pecasDaEntrega(BigDecimal antes, BigDecimal agora, int fator) {
        BigDecimal f = BigDecimal.valueOf(fator);
        return agora.multiply(f).setScale(0, RoundingMode.DOWN).intValueExact() - antes.multiply(f).setScale(0, RoundingMode.DOWN).intValueExact();
    }

    @Transactional
    public void peca(Ator ator, Entrada e) {
        String nome = e.exigido("nome", "Peça", 80);
        h.executar("INSERT INTO lav_peca (unidade, nome) VALUES (:un, :n) ON CONFLICT (unidade, nome) DO UPDATE SET ativo = TRUE", "un", ator.unidade(), "n", nome);
        h.log(ator, "LAVANDERIA", "cadastrou a peça " + nome, null);
    }

    @Transactional
    public void mover(Ator ator, Entrada e) {
        String tipo = e.opcao("tipo", "Movimento", List.of("SUJA", "LIMPA", "RELAVE", "BAIXA", "COMPRA"));
        boolean pecas = List.of("BAIXA", "COMPRA").contains(tipo);
        Map<String, Object> c = p("unidade", ator.unidade(), "tipo", tipo, "em", e.momento("em", "Data e hora"), "por", ator.assinatura(), "infectante", e.logico("infectante"));
        if (pecas) {
            Map<String, Object> pc = h.travar("lav_peca", e.id("idpeca", "Peça"), ator);
            int q = e.inteiroExigido("quantidade", "Quantidade", 1, 100000);
            int total = inteiro(pc.get("total")) + ("COMPRA".equals(tipo) ? q : -q);
            if (total < 0) throw HospErro.conflito("Só há " + pc.get("total") + " de " + pc.get("nome") + " no enxoval.");
            h.alterar("lav_peca", HospDb.longo(pc.get("id")), p("total", total));
            c.putAll(p("idpeca", HospDb.longo(pc.get("id")), "quantidade", q, "observacao", "BAIXA".equals(tipo) ? e.motivo("observacao", "Motivo da baixa", 300) : e.texto("observacao", "Observação", 300)));
        } else {
            c.putAll(p("setor", "RELAVE".equals(tipo) ? e.texto("setor", "Setor", 80) : e.exigido("setor", "Setor", 80), "peso_kg", e.numeroExigido("peso_kg", "Peso", "0.01", "99999"), "observacao", e.texto("observacao", "Observação", 300)));
        }
        h.inserir("lav_movimento", c);
        h.log(ator, "LAVANDERIA", "registrou " + tipo.toLowerCase() + (texto(c.get("setor")).isEmpty() ? "" : " do setor " + c.get("setor")), null);
    }
}
