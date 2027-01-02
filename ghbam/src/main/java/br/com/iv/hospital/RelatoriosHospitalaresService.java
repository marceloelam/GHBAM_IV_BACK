package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.p;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Um relatorio por servico hospitalar, sempre da unidade da sessao. Mostra o BAM, nunca o nome do paciente.
 * Sorologia da dialise e conteudo da ouvidoria ficam de fora: quem precisa deles usa a tela do servico.
 */
@ApplicationScoped
public class RelatoriosHospitalaresService {

    private static final int LIMITE = 5000;
    private static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Coluna "Titulo|tipo": dh data e hora, d data, n numero, r$ valor, c codigo traduzido, sem tipo = texto. */
    private record Servico(String titulo, String conta, List<String> indicadores, String totais, List<String> colunas, String linhas) {
    }

    private static final Map<String, Servico> SERVICOS = new LinkedHashMap<>();

    private static String no(String campo) {
        return campo + " >= :de AND " + campo + " < :ate";
    }

    private static void servico(String id, String titulo, String conta, List<String> indicadores, String totais, List<String> colunas, String linhas) {
        SERVICOS.put(id, new Servico(titulo, conta, indicadores, totais, colunas, linhas));
    }

    static {
        servico("higienizacao", "Higienização de leitos", "limpezas",
                List.of("Limpezas pedidas|n", "Leitos liberados|n", "Tempo médio até liberar (min)|n", "Canceladas|n"),
                "SELECT count(*) AS c1, count(*) FILTER (WHERE status = 'LIBERADO') AS c2, round(CAST(avg(extract(epoch FROM liberado_em - solicitado_em) / 60) FILTER (WHERE status = 'LIBERADO') AS numeric)) AS c3, "
                        + "count(*) FILTER (WHERE status = 'CANCELADO') AS c4 FROM hig_limpeza WHERE unidade = :un AND " + no("solicitado_em"),
                List.of("Pedido|dh", "Setor", "Leito", "Tipo|c", "Motivo|c", "Situação|c", "Minutos até liberar|n"),
                "SELECT solicitado_em AS c1, setor AS c2, leito AS c3, tipo AS c4, origem AS c5, status AS c6, round(CAST(extract(epoch FROM liberado_em - solicitado_em) / 60 AS numeric)) AS c7 "
                        + "FROM hig_limpeza WHERE unidade = :un AND " + no("solicitado_em") + " ORDER BY solicitado_em DESC");
        servico("laboratorio", "Coleta e aparelhos do laboratório", "amostras",
                List.of("Amostras coletadas|n", "Amostras recusadas|n", "Resultados recebidos dos aparelhos|n", "Resultados críticos|n"),
                "SELECT (SELECT count(*) FROM labi_amostra WHERE unidade = :un AND " + no("coletado_em") + ") AS c1, (SELECT count(*) FROM labi_amostra WHERE unidade = :un AND recusada_motivo IS NOT NULL AND " + no("coletado_em") + ") AS c2, "
                        + "(SELECT count(*) FROM labi_resultado WHERE unidade = :un AND " + no("recebido_em") + ") AS c3, (SELECT count(*) FROM labi_resultado WHERE unidade = :un AND critico AND " + no("recebido_em") + ") AS c4",
                List.of("Coleta|dh", "BAM", "Amostra", "Material", "Setor", "Resultados|n", "Situação"),
                "SELECT a.coletado_em AS c1, a.bam AS c2, a.codigo AS c3, a.material AS c4, a.setor AS c5, (SELECT count(*) FROM labi_resultado r WHERE r.idamostra = a.id) AS c6, "
                        + "CASE WHEN a.recusada_motivo IS NULL THEN 'Coletada' ELSE 'Recusada: ' || a.recusada_motivo END AS c7 FROM labi_amostra a WHERE a.unidade = :un AND " + no("a.coletado_em") + " ORDER BY a.coletado_em DESC");
        servico("hemoterapia", "Hemoterapia", "requisições",
                List.of("Requisições|n", "Transfusões iniciadas|n", "Reações transfusionais|n", "Bolsas recebidas|n"),
                "SELECT (SELECT count(*) FROM hemo_requisicao WHERE unidade = :un AND " + no("solicitado_em") + ") AS c1, (SELECT count(*) FROM hemo_transfusao WHERE unidade = :un AND " + no("inicio") + ") AS c2, "
                        + "(SELECT count(*) FROM hemo_reacao WHERE unidade = :un AND " + no("ocorrida_em") + ") AS c3, (SELECT count(*) FROM hemo_bolsa WHERE unidade = :un AND " + no("recebida_em") + ") AS c4",
                List.of("Pedido|dh", "BAM", "Produto|c", "Quantidade|n", "Modalidade|c", "Situação|c", "Transfusões|n", "Reações|n"),
                "SELECT r.solicitado_em AS c1, r.bam AS c2, r.produto AS c3, r.quantidade AS c4, r.modalidade AS c5, r.status AS c6, (SELECT count(*) FROM hemo_transfusao t WHERE t.idrequisicao = r.id AND t.inicio IS NOT NULL) AS c7, "
                        + "(SELECT count(*) FROM hemo_reacao x JOIN hemo_transfusao t ON t.id = x.idtransfusao WHERE t.idrequisicao = r.id) AS c8 FROM hemo_requisicao r WHERE r.unidade = :un AND " + no("r.solicitado_em") + " ORDER BY r.solicitado_em DESC");
        servico("partograma", "Partograma", "partogramas",
                List.of("Partogramas abertos|n", "Partos vaginais|n", "Cesáreas|n", "Apgar 5º minuto abaixo de 7|n"),
                "SELECT count(*) AS c1, count(*) FILTER (WHERE desfecho IN ('VAGINAL','FORCEPS','VACUO')) AS c2, count(*) FILTER (WHERE desfecho = 'CESAREA') AS c3, count(*) FILTER (WHERE apgar5 < 7) AS c4 "
                        + "FROM parto_trabalho WHERE unidade = :un AND " + no("criado_em"),
                List.of("Abertura|dh", "BAM", "Semanas|n", "Início|c", "Desfecho|c", "Nascimento|dh", "Peso do RN (g)|n", "Apgar 1º/5º", "Avaliações|n", "Com alerta|n"),
                "SELECT t.criado_em AS c1, t.bam AS c2, t.ig_semanas AS c3, t.inicio AS c4, coalesce(t.desfecho, 'EM_ANDAMENTO') AS c5, t.nascimento_em AS c6, t.peso_rn AS c7, CAST(t.apgar1 AS text) || '/' || CAST(t.apgar5 AS text) AS c8, "
                        + "(SELECT count(*) FROM parto_registro r WHERE r.idtrabalho = t.id AND r.anulado_motivo IS NULL) AS c9, (SELECT count(*) FROM parto_registro r WHERE r.idtrabalho = t.id AND r.anulado_motivo IS NULL AND jsonb_array_length(r.alertas) > 0) AS c10 "
                        + "FROM parto_trabalho t WHERE t.unidade = :un AND " + no("t.criado_em") + " ORDER BY t.criado_em DESC");
        servico("quimioterapia", "Quimioterapia", "ciclos",
                List.of("Ciclos|n", "Pacientes|n", "Concluídos|n", "Cancelados|n"),
                "SELECT count(*) AS c1, count(DISTINCT p.idpaciente) AS c2, count(*) FILTER (WHERE c.status = 'CONCLUIDO') AS c3, count(*) FILTER (WHERE c.status = 'CANCELADO') AS c4 "
                        + "FROM onco_ciclo c JOIN onco_plano p ON p.id = c.idplano WHERE c.unidade = :un AND " + no("c.data_d1"),
                List.of("Dia 1|d", "BAM", "Protocolo", "Ciclo|n", "Finalidade|c", "Situação|c", "Aplicações|n", "Intercorrências|n"),
                "SELECT c.data_d1 AS c1, p.bam AS c2, pr.nome AS c3, c.numero AS c4, p.finalidade AS c5, c.status AS c6, (SELECT count(*) FROM onco_administracao a WHERE a.idciclo = c.id) AS c7, "
                        + "(SELECT count(*) FROM onco_administracao a WHERE a.idciclo = c.id AND a.intercorrencia <> 'NENHUMA') AS c8 FROM onco_ciclo c JOIN onco_plano p ON p.id = c.idplano JOIN onco_protocolo pr ON pr.id = p.idprotocolo "
                        + "WHERE c.unidade = :un AND " + no("c.data_d1") + " ORDER BY c.data_d1 DESC, c.id DESC");
        servico("hemodialise", "Hemodiálise", "sessões",
                List.of("Sessões|n", "Pacientes|n", "Kt/V médio|n", "Sessões interrompidas|n", "Análises de água fora do padrão|n"),
                "SELECT count(*) AS c1, count(DISTINCT iddial) AS c2, round(avg(ktv), 2) AS c3, count(*) FILTER (WHERE status = 'INTERROMPIDA') AS c4, "
                        + "(SELECT count(*) FROM dial_agua WHERE unidade = :un AND NOT conforme AND " + no("coletada_em") + ") AS c5 FROM dial_sessao WHERE unidade = :un AND " + no("inicio"),
                List.of("Início|dh", "BAM", "Tipo|c", "Máquina", "Minutos|n", "Kt/V|n", "URR (%)|n", "Situação|c"),
                "SELECT s.inicio AS c1, d.bam AS c2, d.tipo AS c3, s.maquina AS c4, round(CAST(extract(epoch FROM s.fim - s.inicio) / 60 AS numeric)) AS c5, s.ktv AS c6, s.urr AS c7, s.status AS c8 "
                        + "FROM dial_sessao s JOIN dial_paciente d ON d.id = s.iddial WHERE s.unidade = :un AND " + no("s.inicio") + " ORDER BY s.inicio DESC");
        servico("regulacao", "Regulação externa", "pedidos",
                List.of("Pedidos|n", "Autorizados, agendados ou realizados|n", "Negados|n", "Faltas|n"),
                "SELECT count(*) AS c1, count(*) FILTER (WHERE status IN ('AUTORIZADA','AGENDADA','REALIZADA')) AS c2, count(*) FILTER (WHERE status = 'NEGADA') AS c3, count(*) FILTER (WHERE status = 'FALTOU') AS c4 "
                        + "FROM regx_solicitacao WHERE unidade = :un AND " + no("criado_em"),
                List.of("Pedido|dh", "BAM", "Tipo|c", "Sistema", "Código", "Procedimento", "Prioridade|c", "Situação|c", "Agendado para|dh"),
                "SELECT criado_em AS c1, bam AS c2, tipo AS c3, sistema AS c4, codigo_externo AS c5, procedimento AS c6, prioridade AS c7, status AS c8, agendado_para AS c9 "
                        + "FROM regx_solicitacao WHERE unidade = :un AND " + no("criado_em") + " ORDER BY criado_em DESC");
        servico("engenharia", "Engenharia clínica", "ordens de serviço",
                List.of("Ordens de serviço|n", "Concluídas|n", "Abertas com equipamento parado|n", "Custo de peças e serviços|r$"),
                "SELECT count(*) AS c1, count(*) FILTER (WHERE status = 'CONCLUIDA') AS c2, count(*) FILTER (WHERE parado AND status NOT IN ('CONCLUIDA','CANCELADA')) AS c3, coalesce(sum(custo_pecas + custo_almox + custo_servico), 0) AS c4 "
                        + "FROM engc_ordem WHERE unidade = :un AND " + no("aberta_em"),
                List.of("Abertura|dh", "Equipamento", "Setor", "Tipo|c", "Prioridade|c", "Situação|c", "Horas até concluir|n", "Custo|r$"),
                "SELECT o.aberta_em AS c1, e.descricao || ' (' || e.tombamento || ')' AS c2, e.setor AS c3, o.tipo AS c4, o.prioridade AS c5, o.status AS c6, round(CAST(extract(epoch FROM o.concluida_em - o.aberta_em) / 3600 AS numeric), 1) AS c7, "
                        + "o.custo_pecas + o.custo_almox + o.custo_servico AS c8 FROM engc_ordem o JOIN engc_equipamento e ON e.id = o.idequipamento WHERE o.unidade = :un AND " + no("o.aberta_em") + " ORDER BY o.aberta_em DESC");
        servico("lavanderia", "Lavanderia", "movimentos",
                List.of("Roupa suja (kg)|n", "Roupa limpa (kg)|n", "Relave (kg)|n", "Peças baixadas|n"),
                "SELECT coalesce(sum(peso_kg) FILTER (WHERE tipo = 'SUJA'), 0) AS c1, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'LIMPA'), 0) AS c2, coalesce(sum(peso_kg) FILTER (WHERE tipo = 'RELAVE'), 0) AS c3, "
                        + "coalesce(sum(quantidade) FILTER (WHERE tipo = 'BAIXA'), 0) AS c4 FROM lav_movimento WHERE unidade = :un AND " + no("em"),
                List.of("Data|dh", "Movimento|c", "Setor", "Peso (kg)|n", "Peça", "Quantidade|n"),
                "SELECT m.em AS c1, m.tipo AS c2, m.setor AS c3, m.peso_kg AS c4, p.nome AS c5, m.quantidade AS c6 FROM lav_movimento m LEFT JOIN lav_peca p ON p.id = m.idpeca WHERE m.unidade = :un AND " + no("m.em") + " ORDER BY m.em DESC");
        servico("residuos", "Resíduos de saúde", "pesagens",
                List.of("Gerado (kg)|n", "Infectante, grupo A (kg)|n", "Coletado por empresa (kg)|n", "Separação errada|n"),
                "SELECT coalesce(sum(peso_kg), 0) AS c1, coalesce(sum(peso_kg) FILTER (WHERE grupo LIKE 'A%'), 0) AS c2, (SELECT coalesce(sum(peso_kg), 0) FROM res_coleta WHERE unidade = :un AND " + no("data") + ") AS c3, "
                        + "count(*) FILTER (WHERE nao_conforme IS NOT NULL) AS c4 FROM res_pesagem WHERE unidade = :un AND " + no("data"),
                List.of("Data|d", "Setor", "Grupo", "Peso (kg)|n", "Separação errada"),
                "SELECT data AS c1, setor AS c2, replace(grupo, '_RECICLAVEL', ' reciclável') AS c3, peso_kg AS c4, nao_conforme AS c5 FROM res_pesagem WHERE unidade = :un AND " + no("data") + " ORDER BY data DESC, id DESC");
        // Vem da apuracao do mes (rateio incluido), nao de uma consulta: ver custos().
        servico("custos", "Custos hospitalares", "lançamentos", List.of("Custo total|r$", "Material do almoxarifado|r$", "Lançado à mão|r$", "Meses|n"), null,
                List.of("Mês", "Centro", "Tipo|c", "Material|r$", "Lançado|r$", "Após rateio|r$", "Produção|n", "Custo unitário|r$"), null);
        servico("ouvidoria", "Ouvidoria", "manifestações",
                List.of("Manifestações|n", "Denúncias|n", "Respondidas|n", "Em aberto fora do prazo|n", "Satisfação média (1 a 5)|n"),
                "SELECT count(*) AS c1, count(*) FILTER (WHERE tipo = 'DENUNCIA') AS c2, count(*) FILTER (WHERE status = 'RESPONDIDA') AS c3, count(*) FILTER (WHERE status IN ('RECEBIDA','ENCAMINHADA') AND prazo < current_date) AS c4, "
                        + "round(avg(satisfacao), 1) AS c5 FROM ouv_manifestacao WHERE unidade = :un AND " + no("recebida_em"),
                List.of("Recebida|d", "Tipo|c", "Canal|c", "Setor", "Prazo|d", "Situação|c"),
                "SELECT CAST(recebida_em AS date) AS c1, tipo AS c2, canal AS c3, CASE WHEN sigilosa OR anonima OR tipo = 'DENUNCIA' THEN 'Sigiloso' ELSE setor END AS c4, prazo AS c5, status AS c6 "
                        + "FROM ouv_manifestacao WHERE unidade = :un AND " + no("recebida_em") + " ORDER BY recebida_em DESC");
    }

    private static final Map<String, String> NOMES = Map.ofEntries(Map.entry("OBITO", "Óbito"), Map.entry("TROCA_LEITO", "Troca de leito"), Map.entry("EM_LIMPEZA", "Em limpeza"),
            Map.entry("OCUPADO_ANTES", "Ocupado antes da limpeza"), Map.entry("CALIBRACAO", "Calibração"), Map.entry("SEGURANCA", "Segurança elétrica"), Map.entry("INSTALACAO", "Instalação"),
            Map.entry("AGUARDANDO_PECA", "Aguardando peça"), Map.entry("RECLAMACAO", "Reclamação"), Map.entry("DENUNCIA", "Denúncia"), Map.entry("SUGESTAO", "Sugestão"),
            Map.entry("SOLICITACAO", "Solicitação"), Map.entry("EMAIL", "E-mail"), Map.entry("OUVSUS", "OuvSUS"), Map.entry("PALIATIVA", "Paliativa"), Map.entry("AUXILIAR", "Apoio"),
            Map.entry("FINAL", "Final (atende o paciente)"));

    @Inject
    HospDb h;
    @Inject
    CustosService custos;

    private static void conferir(LocalDate de, LocalDate ate) {
        if (ate.isBefore(de)) throw HospErro.invalido("A data final é antes da inicial.");
        if (ChronoUnit.DAYS.between(de, ate) > 366) throw HospErro.invalido("Escolha um período de até 1 ano.");
    }

    private static Object[] filtro(Ator ator, LocalDate de, LocalDate ate) {
        return new Object[] { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay() };
    }

    /** Quantos registros cada servico tem no periodo: os cartoes da tela. */
    public List<Map<String, Object>> resumo(Ator ator, LocalDate de, LocalDate ate) {
        conferir(de, ate);
        StringBuilder sql = new StringBuilder("SELECT ");
        List<String> ids = SERVICOS.keySet().stream().filter(id -> SERVICOS.get(id).linhas() != null).toList();
        ids.forEach(id -> sql.append(sql.length() > 7 ? ", " : "").append("(SELECT count(*) FROM (").append(SERVICOS.get(id).linhas()).append(") x) AS ").append(id));
        sql.append(", (SELECT count(*) FROM custo_lancamento WHERE unidade = :un AND competencia BETWEEN to_char(CAST(:de AS timestamp), 'YYYY-MM') AND to_char(CAST(:ate AS timestamp) - interval '1 day', 'YYYY-MM')) AS custos");
        Map<String, Object> n = h.um(sql.toString(), filtro(ator, de, ate));
        return SERVICOS.entrySet().stream().map(s -> p("id", s.getKey(), "titulo", s.getValue().titulo(), "total", n.get(s.getKey()), "conta", s.getValue().conta())).toList();
    }

    @Transactional
    public Map<String, Object> relatorio(Ator ator, String id, LocalDate de, LocalDate ate) {
        Servico s = SERVICOS.get(id);
        if (s == null) throw HospErro.invalido("Relatório desconhecido.");
        conferir(de, ate);
        Map<String, Object> totais;
        List<Map<String, Object>> linhas;
        if (s.linhas() == null) {
            linhas = new ArrayList<>();
            totais = custos(ator, de, ate, linhas);
        } else {
            totais = h.um(s.totais(), filtro(ator, de, ate));
            linhas = h.lista(s.linhas() + " LIMIT " + (LIMITE + 1), filtro(ator, de, ate));
        }
        boolean cortado = linhas.size() > LIMITE;
        h.log(ator, "RELATORIOS", "consultou o relatório de " + s.titulo() + " de " + DIA.format(de) + " a " + DIA.format(ate), null);
        return p("id", id, "titulo", s.titulo(), "cortado", cortado, "indicadores", campos(s.indicadores(), List.of(totais)).get(0),
                "colunas", s.colunas().stream().map(c -> p("t", c.split("\\|")[0], "tipo", tipo(c))).toList(),
                "tipos", s.indicadores().stream().map(c -> p("t", c.split("\\|")[0], "tipo", tipo(c))).toList(),
                "linhas", campos(s.colunas(), cortado ? linhas.subList(0, LIMITE) : linhas));
    }

    private static String tipo(String coluna) {
        return coluna.contains("|") ? coluna.split("\\|")[1] : "";
    }

    /** c1, c2... na ordem das colunas; codigo interno vira texto em portugues. */
    private static List<List<Object>> campos(List<String> colunas, List<Map<String, Object>> linhas) {
        return linhas.stream().map(l -> {
            List<Object> r = new ArrayList<>();
            for (int i = 0; i < colunas.size(); i++) {
                Object v = l.get("c" + (i + 1));
                r.add(v != null && "c".equals(tipo(colunas.get(i))) ? NOMES.getOrDefault(v.toString(), HospHistoricoService.nome(v)) : v);
            }
            return r;
        }).toList();
    }

    private Map<String, Object> custos(Ator ator, LocalDate de, LocalDate ate, List<Map<String, Object>> linhas) {
        double total = 0, material = 0, lancado = 0;
        int meses = 0;
        for (YearMonth m = YearMonth.from(ate); !m.isBefore(YearMonth.from(de)); m = m.minusMonths(1)) {
            Map<String, Object> a = custos.apuracao(ator, m.toString());
            meses++;
            total += ((Number) a.get("total")).doubleValue();
            for (Object o : (List<?>) a.get("centros")) {
                Map<?, ?> c = (Map<?, ?>) o;
                material += ((Number) c.get("material")).doubleValue();
                lancado += ((Number) c.get("lancado")).doubleValue();
                linhas.add(p("c1", String.format("%02d/%d", m.getMonthValue(), m.getYear()), "c2", c.get("nome"), "c3", c.get("tipo"), "c4", c.get("material"), "c5", c.get("lancado"),
                        "c6", c.get("total"), "c7", c.get("producao"), "c8", c.get("unitario")));
            }
        }
        return p("c1", total, "c2", material, "c3", lancado, "c4", meses);
    }
}
