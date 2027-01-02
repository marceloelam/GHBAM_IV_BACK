package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Engenharia clinica: parque de equipamentos, chamados, preventiva e calibracao (RDC 509/2021). */
@ApplicationScoped
public class EngClinicaService {

    @Inject
    HospDb h;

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
            h.travar("engc_equipamento", id, ator);
            boolean ativo = e.logico("ativo");
            c.putAll(p("ativo", ativo, "motivo_inativo", ativo ? null : e.motivo("motivo_inativo", "Motivo da desativação", 300)));
            h.alterar("engc_equipamento", id, c);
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
        return h.lista("SELECT o.*, q.tombamento, q.descricao AS equipamento, q.setor, q.criticidade FROM engc_ordem o JOIN engc_equipamento q ON q.id = o.idequipamento "
                + "WHERE o.unidade = :un AND (o.status NOT IN ('CONCLUIDA','CANCELADA') OR o.aberta_em > now() - interval '180 days') AND (:todas OR o.aberta_por = :eu OR o.parado) "
                + "ORDER BY CASE WHEN o.status IN ('CONCLUIDA','CANCELADA') THEN 1 ELSE 0 END, o.risco_paciente DESC, CASE o.prioridade WHEN 'URGENTE' THEN 0 ELSE 1 END, o.aberta_em LIMIT 500",
                "un", ator.unidade(), "todas", gestao, "eu", ator.assinatura());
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
        h.inserir("engc_ordem", p("unidade", ator.unidade(), "idequipamento", longo(q.get("id")), "tipo", tipo, "prioridade", risco || e.logico("urgente") ? "URGENTE" : "NORMAL",
                "descricao", e.motivo("descricao", "Descrição", 1000), "parado", e.logico("parado"), "risco_paciente", risco, "aberta_por", ator.assinatura()));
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
            case "cancelar" -> h.alterar("engc_ordem", id, p("status", "CANCELADA", "servico", "Cancelada: " + e.motivo("motivo", "Motivo", 500), "concluida_em", agora, "concluida_por", ator.assinatura()));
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
                + "coalesce(sum(custo_pecas + custo_servico), 0) AS custo FROM engc_ordem WHERE unidade = :un AND aberta_em >= :de AND aberta_em < :ate", x);
        long ativos = h.contar("SELECT count(*) FROM engc_equipamento WHERE unidade = :un AND ativo", "un", ator.unidade());
        LocalDateTime fim = ate.plusDays(1).atStartOfDay().isAfter(LocalDateTime.now()) ? LocalDateTime.now() : ate.plusDays(1).atStartOfDay();
        double horas = Math.max(0, java.time.Duration.between(de.atStartOfDay(), fim).toMinutes() / 60.0) * ativos;
        double parado = ((Number) g.get("horas_parado")).doubleValue();
        int corretivas = inteiro(g.get("corretivas"));
        g.put("equipamentos", ativos);
        g.put("disponibilidade", horas > 0 ? Math.round(Math.max(0, 1 - parado / horas) * 1000) / 10.0 : null);
        g.put("mtbf_horas", corretivas > 0 ? Math.round(Math.max(0, horas - parado) / corretivas) : null);
        return p("geral", g, "equipamentos", h.lista("SELECT q.tombamento, q.descricao, count(*) AS ordens, sum(o.custo_pecas + o.custo_servico) AS custo FROM engc_ordem o "
                + "JOIN engc_equipamento q ON q.id = o.idequipamento WHERE o.unidade = :un AND o.aberta_em >= :de AND o.aberta_em < :ate AND o.tipo = 'CORRETIVA' "
                + "GROUP BY 1, 2 ORDER BY 3 DESC, 4 DESC LIMIT 15", x));
    }
}
