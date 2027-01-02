package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Lavanderia: roupa suja e limpa por peso, relave, enxoval e evasao. */
@ApplicationScoped
public class LavanderiaService {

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
                "pecas", h.lista("SELECT p.*, coalesce((SELECT sum(quantidade) FROM lav_movimento m WHERE m.idpeca = p.id AND m.tipo = 'BAIXA' AND m.em >= :de AND m.em < :ate), 0) AS baixas FROM lav_peca p WHERE p.unidade = :un AND p.ativo ORDER BY p.nome", x));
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
