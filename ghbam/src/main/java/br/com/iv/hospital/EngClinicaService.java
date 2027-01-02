package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import br.com.iv.almoxarifado.AlmoxGestaoService;
import br.com.iv.almoxarifado.AlmoxRequisicao;
import br.com.iv.almoxarifado.AlmoxRules;
import br.com.iv.almoxarifado.AlmoxService;
import br.com.iv.almoxarifado.PedidoMovimentado;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Engenharia clinica: parque de equipamentos, chamados, preventiva e calibracao (RDC 509/2021). */
@ApplicationScoped
public class EngClinicaService {

    @Inject
    HospDb h;

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxGestaoService patrimonio;

    public List<Map<String, Object>> equipamentos(Ator ator) {
        return h.lista("SELECT q.*, CAST(ultima_preventiva + meses_preventiva * interval '1 month' AS date) AS proxima_preventiva, "
                + "CAST(ultima_calibracao + meses_calibracao * interval '1 month' AS date) AS proxima_calibracao, "
                + "ativo AND meses_preventiva IS NOT NULL AND (ultima_preventiva IS NULL OR ultima_preventiva + meses_preventiva * interval '1 month' < current_date) AS preventiva_vencida, "
                + "ativo AND meses_calibracao IS NOT NULL AND (ultima_calibracao IS NULL OR ultima_calibracao + meses_calibracao * interval '1 month' < current_date) AS calibracao_vencida, "
                + "EXISTS (SELECT 1 FROM engc_ordem o WHERE o.idequipamento = q.id AND o.parado AND o.status NOT IN ('CONCLUIDA','CANCELADA')) AS parado "
                + "FROM engc_equipamento q WHERE unidade = :un ORDER BY ativo DESC, descricao, tombamento", "un", ator.unidade());
    }

    @Transactional
    public void salvar(Ator ator, Entrada e) {
        Map<String, Object> c = p("descricao", e.exigido("descricao", "Equipamento", 160), "marca", e.texto("marca", "Marca", 80), "modelo", e.texto("modelo", "Modelo", 80),
                "serie", e.texto("serie", "Número de série", 80), "registro_anvisa", e.texto("registro_anvisa", "Registro na Anvisa", 40), "setor", e.texto("setor", "Setor", 80),
                "criticidade", e.opcao("criticidade", "Criticidade", List.of("ALTA", "MEDIA", "BAIXA")), "meses_preventiva", e.inteiro("meses_preventiva", "Preventiva (meses)", 1, 60),
                "meses_calibracao", e.inteiro("meses_calibracao", "Calibração (meses)", 1, 60), "ultima_preventiva", e.data("ultima_preventiva", "Última preventiva"),
                "ultima_calibracao", e.data("ultima_calibracao", "Última calibração"), "garantia_ate", e.data("garantia_ate", "Garantia"),
                "contrato", e.texto("contrato", "Contrato", 120), "em_uso_desde", e.data("em_uso_desde", "Em uso desde"));
        String tomb = e.exigido("tombamento", "Tombamento", 40);
        c.put("tombamento", tomb);
        long id = e.tem("id") ? e.id("id", "Equipamento") : 0;
        if (h.contar("SELECT count(*) FROM engc_equipamento WHERE unidade = :un AND tombamento = :t AND id <> :id", "un", ator.unidade(), "t", tomb, "id", id) > 0) {
            throw HospErro.conflito("Já existe equipamento com o tombamento " + tomb + ".");
        }
        if (id > 0) {
            Map<String, Object> antes = h.travar("engc_equipamento", id, ator);
            boolean ativo = e.logico("ativo");
            c.putAll(p("ativo", ativo, "motivo_inativo", ativo ? null : e.motivo("motivo_inativo", "Motivo da desativação", 300)));
            h.alterar("engc_equipamento", id, c);
            if (ativo && !HospDb.sim(antes.get("ativo"))) bemVolta(ator, antes, "Equipamento reativado na engenharia clinica");
        } else {
            c.putAll(p("unidade", ator.unidade(), "criado_por", ator.assinatura()));
            h.inserir("engc_equipamento", c);
        }
        h.log(ator, "ENGENHARIA CLINICA", (id > 0 ? "alterou" : "cadastrou") + " o equipamento " + tomb, null);
    }

    public List<Map<String, Object>> patrimonio(Ator ator) {
        return h.lista("SELECT a.idpatrimonio AS id, a.tombamento, a.descricao, a.categoria, a.setor FROM almox_patrimonio a WHERE upper(trim(a.unidade)) = upper(:un) "
                + "AND NOT EXISTS (SELECT 1 FROM engc_equipamento q WHERE q.unidade = :un AND q.tombamento = a.tombamento) ORDER BY a.descricao LIMIT 1000", "un", ator.unidade());
    }

    @Transactional
    public int importar(Ator ator, Entrada e) {
        int n = 0;
        for (String id : e.textos("ids")) {
            n += h.executar("INSERT INTO engc_equipamento (unidade, idpatrimonio, tombamento, descricao, marca, modelo, serie, setor, criticidade, em_uso_desde, criado_por) "
                    + "SELECT :un, idpatrimonio, left(tombamento, 40), left(descricao, 160), left(marca, 80), left(modelo, 80), left(numeroserie, 80), left(setor, 80), 'MEDIA', dataaquisicao, :por "
                    + "FROM almox_patrimonio WHERE idpatrimonio = :id AND upper(trim(unidade)) = upper(:un) AND tombamento IS NOT NULL AND descricao IS NOT NULL ON CONFLICT (unidade, tombamento) DO NOTHING",
                    "un", ator.unidade(), "id", Long.parseLong(id), "por", ator.assinatura());
        }
        if (n > 0) h.log(ator, "ENGENHARIA CLINICA", "trouxe " + n + " equipamento(s) do patrimônio", null);
        return n;
    }

    /** Gestao ve tudo; quem so abre chamado ve os proprios e os do equipamento parado. */
    public List<Map<String, Object>> ordens(Ator ator) {
        boolean gestao = ator.tem("pengclinica", "kadm");
        List<Map<String, Object>> ordens = h.lista("SELECT o.*, q.tombamento, q.descricao AS equipamento, q.setor, q.criticidade FROM engc_ordem o JOIN engc_equipamento q ON q.id = o.idequipamento "
                + "WHERE o.unidade = :un AND (o.status NOT IN ('CONCLUIDA','CANCELADA') OR o.aberta_em > now() - interval '180 days') AND (:todas OR o.aberta_por = :eu OR o.parado) "
                + "ORDER BY CASE WHEN o.status IN ('CONCLUIDA','CANCELADA') THEN 1 ELSE 0 END, o.risco_paciente DESC, CASE o.prioridade WHEN 'URGENTE' THEN 0 ELSE 1 END, o.aberta_em LIMIT 500",
                "un", ator.unidade(), "todas", gestao, "eu", ator.assinatura());
        List<Map<String, Object>> pedidos = h.lista("SELECT l.idordem, r.idrequisicao AS numero, r.status, r.motivo, "
                + "string_agg(CAST(CAST(ri.quantidadesolicitada AS float8) AS varchar) || ' ' || i.unidademedida || ' de ' || i.descricao, ', ' ORDER BY ri.idrequisicaoitem) AS itens "
                + "FROM engc_ordem_requisicao l JOIN engc_ordem o ON o.id = l.idordem JOIN almox_requisicao r ON r.idrequisicao = l.idrequisicao "
                + "JOIN almox_requisicao_item ri ON ri.idrequisicao = r.idrequisicao JOIN almox_item i ON i.iditem = ri.iditem "
                + "WHERE o.unidade = :un GROUP BY 1, 2, 3, 4 ORDER BY 2", "un", ator.unidade());
        ordens.forEach(o -> o.put("pedidos", pedidos.stream().filter(x -> longo(x.get("idordem")) == longo(o.get("id"))).toList()));
        return ordens;
    }

    /** O que da para pedir ao almoxarifado, com o saldo que pode ser entregue, e os setores que ele atende. */
    public Map<String, Object> pecas(Ator ator) {
        return p("setores", almox.setoresDaUnidade(ator.unidade()), "itens", almox.listarItens(ator.unidade(), true).stream()
                .map(i -> p("id", i.iditem, "descricao", i.descricao, "codigo", i.codigo, "grupo", i.grupo, "medida", i.unidadeMedida, "disponivel", i.disponivel)).toList());
    }

    /** A peca sai por pedido: quem baixa o estoque e o almoxarife, com lote e validade. O custo volta sozinho para a ordem. */
    private void pedirPecas(Ator ator, Map<String, Object> o, Entrada e) {
        long id = longo(o.get("id"));
        List<Map<String, Object>> itens = new ArrayList<>();
        for (Entrada i : e.lista("itens")) {
            itens.add(p("iditem", i.id("iditem", "Peça"), "quantidade", i.numeroExigido("quantidade", "Quantidade", "0.001", "99999")));
        }
        if (itens.isEmpty()) throw HospErro.invalido("Escolha ao menos uma peça.");
        Map<String, Object> q = h.um("SELECT tombamento, descricao FROM engc_equipamento WHERE id = :id", "id", longo(o.get("idequipamento")));
        Long numero;
        try {
            Map<String, Object> r = almox.criarRequisicao(ator.unidade(), p("setor", e.exigido("setor", "Setor", 80), "itens", itens,
                    "observacao", "Ordem de serviço " + id + ": " + q.get("descricao") + " (" + q.get("tombamento") + ")"), ator.usuario());
            numero = ((AlmoxRequisicao) r.get("requisicao")).idrequisicao;
        } catch (IllegalArgumentException | IllegalStateException x) {
            throw HospErro.invalido(x.getMessage());
        }
        h.executar("INSERT INTO engc_ordem_requisicao (idrequisicao, idordem) VALUES (:r, :o)", "r", numero, "o", id);
        h.alterar("engc_ordem", id, p("status", "AGUARDANDO_PECA"));
    }

    /** Entrega ou devolucao no almoxarifado: refaz o custo das pecas da ordem que fez o pedido. */
    void aoMovimentarPedido(@Observes PedidoMovimentado m) {
        Map<String, Object> l = h.um("SELECT idordem FROM engc_ordem_requisicao WHERE idrequisicao = :r", "r", m.idrequisicao());
        if (l == null) return;
        h.executar("UPDATE engc_ordem SET custo_almox = (SELECT greatest(0, coalesce(sum(-x.quantidade * coalesce(x.custounitario, 0)), 0)) FROM almox_movimentacao x "
                + "JOIN engc_ordem_requisicao r ON r.idrequisicao = x.idrequisicao WHERE r.idordem = :o AND x.tipo IN ('SAIDA','DEVOLUCAO')) WHERE id = :o", "o", longo(l.get("idordem")));
    }

    /** Bem do patrimonio que corresponde ao equipamento, pelo vinculo ou pelo tombamento; null se nao houver. */
    private Map<String, Object> bem(Ator ator, Map<String, Object> q) {
        return h.um("SELECT idpatrimonio AS id, status FROM almox_patrimonio WHERE unidade = :un AND (idpatrimonio = :id OR (:id = 0 AND upper(trim(tombamento)) = upper(:t))) LIMIT 1",
                "un", ator.unidade(), "id", longo(q.get("idpatrimonio")), "t", texto(q.get("tombamento")).trim());
    }

    private void bemParaManutencao(Ator ator, Map<String, Object> q, long ordem, String detalhe) {
        Map<String, Object> b = bem(ator, q);
        if (b == null || !AlmoxRules.BEM_EM_USO.equals(b.get("status"))) return;
        patrimonio.acaoBem(ator.unidade(), longo(b.get("id")), "MANUTENCAO", p("detalhe", detalhe), ator.matricula());
        h.alterar("engc_ordem", ordem, p("bem_manutencao", true));
    }

    /** So desfaz a manutencao que a propria engenharia abriu, e quando nenhuma outra ordem mantem o equipamento parado. */
    private void bemVolta(Ator ator, Map<String, Object> q, String detalhe) {
        long id = longo(q.get("id"));
        if (h.contar("SELECT count(*) FROM engc_ordem WHERE idequipamento = :id AND bem_manutencao", "id", id) == 0
                || h.contar("SELECT count(*) FROM engc_ordem WHERE idequipamento = :id AND parado AND status NOT IN ('CONCLUIDA','CANCELADA')", "id", id) > 0) return;
        Map<String, Object> b = bem(ator, q);
        if (b != null && AlmoxRules.BEM_MANUTENCAO.equals(b.get("status"))) {
            patrimonio.acaoBem(ator.unidade(), longo(b.get("id")), "RETORNO", p("detalhe", detalhe), ator.matricula());
        }
        h.executar("UPDATE engc_ordem SET bem_manutencao = FALSE WHERE idequipamento = :id AND bem_manutencao", "id", id);
    }

    @Transactional
    public void abrir(Ator ator, Entrada e) {
        Map<String, Object> q = h.travar("engc_equipamento", e.id("idequipamento", "Equipamento"), ator);
        if (!HospDb.sim(q.get("ativo"))) throw HospErro.conflito("Equipamento desativado.");
        boolean gestao = ator.tem("pengclinica", "kadm");
        String tipo = gestao ? e.opcao("tipo", "Tipo", List.of("CORRETIVA", "PREVENTIVA", "CALIBRACAO", "SEGURANCA", "INSTALACAO", "TREINAMENTO")) : "CORRETIVA";
        boolean risco = e.logico("risco_paciente");
        if (h.contar("SELECT count(*) FROM engc_ordem WHERE idequipamento = :id AND tipo = :t AND status NOT IN ('CONCLUIDA','CANCELADA')", "id", longo(q.get("id")), "t", tipo) > 0) {
            throw HospErro.conflito("Já há uma ordem deste tipo aberta para o equipamento.");
        }
        boolean parado = e.logico("parado");
        long id = h.inserir("engc_ordem", p("unidade", ator.unidade(), "idequipamento", longo(q.get("id")), "tipo", tipo, "prioridade", risco || e.logico("urgente") ? "URGENTE" : "NORMAL",
                "descricao", e.motivo("descricao", "Descrição", 1000), "parado", parado, "risco_paciente", risco, "aberta_por", ator.assinatura()));
        if (parado) bemParaManutencao(ator, q, id, "Ordem de servico " + id + " da engenharia clinica");
        h.log(ator, "ENGENHARIA CLINICA", "abriu ordem " + tipo.toLowerCase() + " do equipamento " + q.get("tombamento") + (risco ? " COM RISCO AO PACIENTE" : ""), null);
    }

    @Transactional
    public void agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> o = h.travar("engc_ordem", id, ator);
        if (List.of("CONCLUIDA", "CANCELADA").contains(texto(o.get("status")))) throw HospErro.conflito("Ordem já encerrada.");
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        switch (acao) {
            case "iniciar" -> h.alterar("engc_ordem", id, p("status", "EM_ANDAMENTO", "iniciada_em", o.get("iniciada_em") == null ? agora : LocalDateTime.parse(texto(o.get("iniciada_em"))),
                    "tecnico", e.exigido("tecnico", "Técnico ou empresa", 160)));
            case "aguardar-peca" -> h.alterar("engc_ordem", id, p("status", "AGUARDANDO_PECA"));
            case "pecas" -> pedirPecas(ator, o, e);
            case "cancelar" -> {
                h.alterar("engc_ordem", id, p("status", "CANCELADA", "servico", "Cancelada: " + e.motivo("motivo", "Motivo", 500), "concluida_em", agora, "concluida_por", ator.assinatura()));
                h.lista("SELECT idrequisicao FROM engc_ordem_requisicao WHERE idordem = :o", "o", id)
                        .forEach(r -> almox.cancelarPorOrigem(ator.unidade(), longo(r.get("idrequisicao")), "Ordem de serviço " + id + " cancelada", ator.matricula()));
                bemVolta(ator, h.travar("engc_equipamento", longo(o.get("idequipamento")), ator), "Ordem de servico " + id + " cancelada");
            }
            case "concluir" -> {
                String tipo = texto(o.get("tipo"));
                String resultado = e.opcao("resultado", "Resultado", List.of("APROVADO", "RESTRICAO", "REPROVADO"));
                String cert = e.texto("certificado", "Certificado", 80);
                if ("CALIBRACAO".equals(tipo) && cert == null) throw HospErro.invalido("Informe o número do certificado de calibração.");
                h.alterar("engc_ordem", id, p("status", "CONCLUIDA", "concluida_em", agora, "concluida_por", ator.assinatura(), "servico", e.motivo("servico", "Serviço feito", 2000),
                        "resultado", resultado, "certificado", cert, "custo_pecas", zero(e.numero("custo_pecas", "Custo de peças", "0", "99999999")),
                        "custo_servico", zero(e.numero("custo_servico", "Custo do serviço", "0", "99999999"))));
                // So renova o prazo quando o equipamento foi aprovado; reprovado continua vencido.
                if (!"REPROVADO".equals(resultado) && List.of("PREVENTIVA", "CALIBRACAO").contains(tipo)) {
                    h.alterar("engc_equipamento", longo(o.get("idequipamento")), p("PREVENTIVA".equals(tipo) ? "ultima_preventiva" : "ultima_calibracao", LocalDate.now()));
                }
                if ("REPROVADO".equals(resultado)) {
                    h.alterar("engc_equipamento", longo(o.get("idequipamento")), p("ativo", false, "motivo_inativo", "Reprovado na ordem " + id));
                    bemParaManutencao(ator, h.travar("engc_equipamento", longo(o.get("idequipamento")), ator), id, "Reprovado na ordem de servico " + id);
                } else {
                    bemVolta(ator, h.travar("engc_equipamento", longo(o.get("idequipamento")), ator), "Ordem de servico " + id + " concluida");
                }
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        h.log(ator, "ENGENHARIA CLINICA", acao + " a ordem " + id, null);
    }

    private static java.math.BigDecimal zero(java.math.BigDecimal v) {
        return v == null ? java.math.BigDecimal.ZERO : v;
    }

    public Map<String, Object> indicadores(Ator ator, LocalDate de, LocalDate ate) {
        Object[] x = { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay() };
        Map<String, Object> g = h.um("SELECT count(*) AS ordens, count(*) FILTER (WHERE tipo = 'CORRETIVA') AS corretivas, count(*) FILTER (WHERE tipo = 'PREVENTIVA') AS preventivas, "
                + "round(CAST(avg(extract(epoch FROM concluida_em - aberta_em) / 3600) FILTER (WHERE tipo = 'CORRETIVA' AND status = 'CONCLUIDA') AS numeric), 1) AS mttr_horas, "
                + "round(CAST(coalesce(sum(extract(epoch FROM least(coalesce(concluida_em, now()), CAST(:ate AS timestamp)) - aberta_em) / 3600) FILTER (WHERE parado AND status <> 'CANCELADA'), 0) AS numeric), 1) AS horas_parado, "
                + "coalesce(sum(custo_pecas + custo_almox + custo_servico), 0) AS custo FROM engc_ordem WHERE unidade = :un AND aberta_em >= :de AND aberta_em < :ate", x);
        long ativos = h.contar("SELECT count(*) FROM engc_equipamento WHERE unidade = :un AND ativo", "un", ator.unidade());
        LocalDateTime fim = ate.plusDays(1).atStartOfDay().isAfter(LocalDateTime.now()) ? LocalDateTime.now() : ate.plusDays(1).atStartOfDay();
        double horas = Math.max(0, java.time.Duration.between(de.atStartOfDay(), fim).toMinutes() / 60.0) * ativos;
        double parado = ((Number) g.get("horas_parado")).doubleValue();
        int corretivas = inteiro(g.get("corretivas"));
        g.put("equipamentos", ativos);
        g.put("disponibilidade", horas > 0 ? Math.round(Math.max(0, 1 - parado / horas) * 1000) / 10.0 : null);
        g.put("mtbf_horas", corretivas > 0 ? Math.round(Math.max(0, horas - parado) / corretivas) : null);
        return p("geral", g, "equipamentos", h.lista("SELECT q.tombamento, q.descricao, count(*) AS ordens, sum(o.custo_pecas + o.custo_almox + o.custo_servico) AS custo FROM engc_ordem o "
                + "JOIN engc_equipamento q ON q.id = o.idequipamento WHERE o.unidade = :un AND o.aberta_em >= :de AND o.aberta_em < :ate AND o.tipo = 'CORRETIVA' "
                + "GROUP BY 1, 2 ORDER BY 3 DESC, 4 DESC LIMIT 15", x));
    }
}
