package br.com.iv.cdss.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * "O que voce precisa saber hoje": os internados da unidade da sessao agrupados pelo que
 * pede atencao agora, em vez de leito a leito. Reaproveita o painel do plantao (NEWS2,
 * valor critico sem ciencia, aprazamento atrasado, reconciliacao) e acrescenta exame de
 * laboratorio sem resultado e internado sem evolucao medica no dia.
 *
 * Regras deterministicas, sem IA e sem tabela nova; cada item diz de onde veio.
 * So leitura. Apoio a organizacao do trabalho: nao classifica risco clinico por conta propria.
 */
@ApplicationScoped
public class PainelHojeService {
    static final int HORAS_COLETADO_SEM_RESULTADO = 4;
    static final int HORAS_AGUARDANDO_COLETA = 2;
    static final int JANELA_PEDIDOS_DIAS = 3;
    static final int HORAS_NEWS2_RECENTE = 24;

    // Estrito: 31/02 e data invalida, nao 28/02.
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final DateTimeFormatter BR_HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm");

    @Inject
    EntityManager em;

    @Inject
    PlantaoEnfermagemService plantaoService;

    record PedidoPendente(int idbam, String exame, boolean aguardandoColeta, LocalDateTime pedidoEm) { }

    @SuppressWarnings("unchecked")
    public Map<String, Object> montar(String unidade) {
        Map<String, Object> plantao = plantaoService.montar(unidade);
        List<Map<String, Object>> pacientes = (List<Map<String, Object>>) plantao.get("pacientes");
        List<Integer> bams = pacientes.stream().map(p -> (Integer) p.get("idbam")).toList();
        LocalDateTime agora = LocalDateTime.now();

        Map<Integer, List<PedidoPendente>> pedidos = pedidosLaboratorioPendentes(bams, agora);
        Set<Integer> comEvolucaoHoje = comEvolucaoMedica(bams, agora.toLocalDate());

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("unidade", plantao.get("unidade"));
        resposta.put("geradoEm", agora);
        resposta.put("totalInternados", pacientes.size());
        resposta.put("grupos", agrupar(pacientes, pedidos, comEvolucaoHoje, agora));
        return resposta;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> agrupar(List<Map<String, Object>> pacientes,
            Map<Integer, List<PedidoPendente>> pedidos, Set<Integer> comEvolucaoHoje, LocalDateTime agora) {
        List<Map<String, Object>> grupos = new ArrayList<>();

        grupos.add(grupo("NEWS2_ALTO", "CRITICO", "NEWS2 médio ou alto sem ciência",
                "Escore de deterioração das últimas 24 h que ainda não teve ciência do Time de Resposta Rápida.",
                "Sinais vitais da enfermagem",
                itens(pacientes, p -> {
                    Map<String, Object> n = news2Recente(p);
                    if (n == null || p.get("cienciaNews2") != null) return null;
                    String risco = String.valueOf(n.get("risco"));
                    if (!"MEDIO".equals(risco) && !"ALTO".equals(risco)) return null;
                    return "NEWS2 " + n.get("total") + " (" + ("ALTO".equals(risco) ? "alto" : "médio")
                            + ") aferido em " + n.get("aferidoEm");
                })));

        grupos.add(grupo("CRITICO_LAB", "CRITICO", "Valor crítico de laboratório sem ciência",
                "Resultado fora do limite crítico que nenhum profissional marcou como ciente.",
                "Laudos de laboratório",
                itens(pacientes, p -> juntar((List<String>) p.get("criticosPendentes")))));

        grupos.add(grupo("NEWS2_PIORA", "ATENCAO", "NEWS2 piorando",
                "Subiu 2 pontos ou mais entre as duas últimas aferições.",
                "Sinais vitais da enfermagem",
                itens(pacientes, p -> {
                    Map<String, Object> n = news2Recente(p);
                    if (n == null || !"PIORA".equals(n.get("tendencia"))) return null;
                    Map<String, Object> ant = (Map<String, Object>) n.get("anterior");
                    return "De " + (ant == null ? "?" : ant.get("total")) + " para " + n.get("total");
                })));

        grupos.add(grupo("COLETADO_SEM_RESULTADO", "ATENCAO", "Exame coletado sem resultado",
                "Coletado há mais de " + HORAS_COLETADO_SEM_RESULTADO + " h e ainda sem laudo.",
                "Pedidos de laboratório",
                itens(pacientes, p -> descreverPedidos(pedidos.get((Integer) p.get("idbam")), false,
                        HORAS_COLETADO_SEM_RESULTADO, agora))));

        grupos.add(grupo("MEDICACAO_ATRASADA", "ATENCAO", "Medicação aprazada não checada",
                "Horário aprazado passou da tolerância sem checagem.",
                "Aprazamento da prescrição",
                itens(pacientes, p -> {
                    List<String> h = (List<String>) p.get("aprazamentosAtrasados");
                    return h == null || h.isEmpty() ? null : "Horários: " + String.join(", ", h);
                })));

        grupos.add(grupo("SEM_EVOLUCAO", "PENDENCIA", "Sem evolução médica hoje",
                "Internado sem evolução médica registrada na data de hoje.",
                "Evolução médica",
                itens(pacientes, p -> comEvolucaoHoje.contains((Integer) p.get("idbam")) ? null
                        : "Nenhuma evolução em " + agora.toLocalDate().format(BR))));

        grupos.add(grupo("AGUARDANDO_COLETA", "PENDENCIA", "Exame aguardando coleta",
                "Pedido há mais de " + HORAS_AGUARDANDO_COLETA + " h e ainda não coletado.",
                "Pedidos de laboratório",
                itens(pacientes, p -> descreverPedidos(pedidos.get((Integer) p.get("idbam")), true,
                        HORAS_AGUARDANDO_COLETA, agora))));

        grupos.add(grupo("RECONCILIACAO", "PENDENCIA", "Reconciliação medicamentosa pendente",
                "Medicamento de uso domiciliar sem decisão (manter, suspender ou substituir).",
                "Reconciliação medicamentosa",
                itens(pacientes, p -> {
                    Object n = p.get("reconciliacaoPendente");
                    return n instanceof Number num && num.longValue() > 0
                            ? num.longValue() + " medicamento(s) sem decisão" : null;
                })));

        return grupos;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> news2Recente(Map<String, Object> p) {
        Object v = p.get("news2");
        if (!(v instanceof Map)) return null;
        Map<String, Object> n = (Map<String, Object>) v;
        Object horas = n.get("horasDesdeAfericao");
        if (horas instanceof Number h && h.doubleValue() > HORAS_NEWS2_RECENTE) return null;
        return n.get("total") == null ? null : n;
    }

    private static List<Map<String, Object>> itens(List<Map<String, Object>> pacientes,
            Function<Map<String, Object>, String> detalhe) {
        List<Map<String, Object>> lista = new ArrayList<>();
        for (Map<String, Object> p : pacientes) {
            String d;
            try {
                d = detalhe.apply(p);
            } catch (RuntimeException e) {
                continue; // um paciente com dado estranho nao derruba o painel
            }
            if (d == null || d.isBlank()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("idbam", p.get("idbam"));
            item.put("idpaciente", p.get("idpaciente"));
            item.put("nome", p.get("nome"));
            item.put("prontuario", p.get("prontuario"));
            item.put("setor", p.get("setor"));
            item.put("leito", p.get("leito"));
            item.put("detalhe", d);
            lista.add(item);
        }
        return lista;
    }

    private static Map<String, Object> grupo(String codigo, String nivel, String titulo, String descricao,
            String origem, List<Map<String, Object>> itens) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("codigo", codigo);
        g.put("nivel", nivel);
        g.put("titulo", titulo);
        g.put("descricao", descricao);
        g.put("origem", origem);
        g.put("total", itens.size());
        g.put("itens", itens);
        return g;
    }

    private static String juntar(Collection<String> valores) {
        return valores == null || valores.isEmpty() ? null : String.join("; ", valores);
    }

    static String descreverPedidos(List<PedidoPendente> lista, boolean aguardandoColeta, int horasMinimas,
            LocalDateTime agora) {
        if (lista == null) return null;
        List<String> partes = new ArrayList<>();
        for (PedidoPendente p : lista) {
            if (p.aguardandoColeta() != aguardandoColeta || p.pedidoEm() == null) continue;
            if (Duration.between(p.pedidoEm(), agora).toMinutes() < horasMinimas * 60L) continue;
            partes.add(p.exame() + " (pedido " + p.pedidoEm().format(BR_HORA) + ")");
        }
        if (partes.isEmpty()) return null;
        return partes.size() <= 3 ? String.join("; ", partes)
                : String.join("; ", partes.subList(0, 3)) + " e mais " + (partes.size() - 3);
    }

    /** Laboratorio sem resultado (efetuado = false); coletar = true ainda espera a coleta. */
    @SuppressWarnings("unchecked")
    Map<Integer, List<PedidoPendente>> pedidosLaboratorioPendentes(List<Integer> bams, LocalDateTime agora) {
        Map<Integer, List<PedidoPendente>> porBam = new HashMap<>();
        if (bams.isEmpty()) return porBam;
        List<Object[]> linhas = em.createNativeQuery(
                "select p.bam, p.pedido, p.coletar, p.dt, p.hr from pedidomedico2 p "
                        + "where p.bam in (:bams) and p.efetuado = false and p.local = 'LABORATORIO' "
                        + "order by p.bam, p.idpedidomedico")
                .setParameter("bams", bams)
                .getResultList();
        LocalDateTime limite = agora.minusDays(JANELA_PEDIDOS_DIAS);
        for (Object[] l : linhas) {
            LocalDateTime quando = dataHora(l[3] == null ? null : l[3].toString(), l[4] == null ? null : l[4].toString());
            if (quando == null || quando.isBefore(limite)) continue; // pedido antigo nao vira alarme eterno
            String exame = l[1] == null ? "Exame" : l[1].toString().trim();
            porBam.computeIfAbsent(((Number) l[0]).intValue(), k -> new ArrayList<>())
                    .add(new PedidoPendente(((Number) l[0]).intValue(), exame.isEmpty() ? "Exame" : exame,
                            Boolean.TRUE.equals(l[2]), quando));
        }
        return porBam;
    }

    @SuppressWarnings("unchecked")
    Set<Integer> comEvolucaoMedica(List<Integer> bams, LocalDate dia) {
        Set<Integer> r = new HashSet<>();
        if (bams.isEmpty()) return r;
        for (Object o : (List<Object>) em.createNativeQuery(
                "select distinct e.nbam from evolucaopaciente e "
                        + "where e.nbam in (:bams) and e.data = :dia and e.inativo is not true")
                .setParameter("bams", bams)
                .setParameter("dia", dia)
                .getResultList()) {
            r.add(((Number) o).intValue());
        }
        return r;
    }

    /** dt chega como dd/MM/aaaa (quase todo o legado) ou aaaa-MM-dd; hr como HH:mm. */
    static LocalDateTime dataHora(String dt, String hr) {
        if (dt == null || dt.isBlank()) return null;
        String d = dt.trim();
        LocalDate data;
        try {
            if (d.matches("^\\d{2}/\\d{2}/\\d{4}.*")) {
                data = LocalDate.parse(d.substring(0, 10), BR);
            } else if (d.matches("^\\d{4}-\\d{2}-\\d{2}.*")) {
                data = LocalDate.parse(d.substring(0, 10));
            } else if (d.matches("^\\d{4}/\\d{2}/\\d{2}.*")) {
                data = LocalDate.parse(d.substring(0, 10).replace('/', '-'));
            } else {
                return null;
            }
        } catch (DateTimeParseException e) {
            return null;
        }
        LocalTime hora = LocalTime.MIDNIGHT;
        if (hr != null && hr.trim().matches("^\\d{1,2}:\\d{2}.*")) {
            String h = hr.trim();
            int dois = h.indexOf(':');
            try {
                hora = LocalTime.of(Integer.parseInt(h.substring(0, dois)), Integer.parseInt(h.substring(dois + 1, dois + 3)));
            } catch (RuntimeException e) {
                hora = LocalTime.MIDNIGHT;
            }
        }
        return data.atTime(hora);
    }
}
