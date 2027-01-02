package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Lotes e validade na gestao: consulta, identificacao do saldo antigo, perda e devolucao do setor. */
@ApplicationScoped
public class AlmoxPerdaDevolucaoService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxLoteService lotes;

    @Inject
    AlmoxAuditoria auditoria;

    public List<Map<String, Object>> listarLotes(String unidade) {
        Map<Long, AlmoxItem> itens = AlmoxItem.<AlmoxItem>find("unidade = ?1 and saldo > 0", unidade).list().stream()
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
        return lotes.comSaldo(new ArrayList<>(itens.keySet())).stream()
                .sorted(Comparator.comparing((AlmoxLote l) -> l.validade, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(l -> itens.get(l.iditem).descricao))
                .map(l -> {
                    AlmoxItem i = itens.get(l.iditem);
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("lote", l);
                    r.put("descricao", i.descricao);
                    r.put("unidadeMedida", i.unidadeMedida);
                    r.put("valor", l.saldo.multiply(i.custoMedio).setScale(2, RoundingMode.HALF_UP));
                    return r;
                }).toList();
    }

    /** Diz de qual lote e validade e o material (todo ou parte) de uma linha. O saldo do item nao muda. */
    @Transactional
    public AlmoxLote identificar(String unidade, Long idlote, Map<String, Object> p, String usuario) {
        AlmoxLote origem = loteComItemTravado(unidade, idlote);
        AlmoxItem item = almox.itemTravado(unidade, origem.iditem);
        BigDecimal qtd = AlmoxService.decimal(p, "quantidade");
        if (qtd == null) qtd = origem.saldo;
        AlmoxService.positivo(qtd, "Quantidade");
        if (qtd.compareTo(origem.saldo) > 0) {
            throw new IllegalArgumentException("So ha " + numero(origem.saldo) + " " + item.unidadeMedida + " nessa linha.");
        }
        String nome = AlmoxRules.loteLimpo(AlmoxService.texto(p, "lote"));
        LocalDate validade = AlmoxService.data(p, "validade");
        String de = origem.rotulo();
        AlmoxLote destino = lotes.loteDe(item, nome, validade);
        if (destino.idlote.equals(origem.idlote)) {
            // Confirmou o que ja estava anotado: so tira a marca de "conferir".
            origem.conferir = Boolean.FALSE;
        } else {
            if (origem.bloqueio != null && destino.bloqueio == null) {
                throw new IllegalStateException("Esse lote esta bloqueado: " + origem.bloqueio + ". Libere antes de trocar o numero do lote.");
            }
            origem.saldo = origem.saldo.subtract(qtd);
            destino.saldo = destino.saldo.add(qtd);
            destino.conferir = Boolean.FALSE;
        }
        auditoria.registrar(unidade, usuario, "conferiu na prateleira " + numero(qtd) + " " + item.unidadeMedida + " de " + item.descricao
                + ": " + de + " -> " + destino.rotulo());
        return destino;
    }

    /** Baixa por vencimento, avaria, quebra ou extravio. Nao conta como consumo de setor. */
    @Transactional
    public AlmoxItem perda(String unidade, Long idlote, Map<String, Object> p, String usuario) {
        AlmoxLote lote = loteComItemTravado(unidade, idlote);
        AlmoxItem item = almox.itemTravado(unidade, lote.iditem);
        BigDecimal qtd = AlmoxService.positivo(AlmoxService.decimal(p, "quantidade"), "Quantidade");
        String motivo = AlmoxRules.motivoPerda(AlmoxService.texto(p, "motivo"));
        String justificativa = AlmoxService.textoOuNulo(p, "justificativa");
        if (justificativa == null && !"VENCIDO".equals(motivo)) {
            throw new IllegalArgumentException("Descreva o que aconteceu com o material.");
        }
        if ("VENCIDO".equals(motivo) && (lote.validade == null || !lote.validade.isBefore(LocalDate.now()))) {
            throw new IllegalArgumentException("Esse lote nao esta vencido. Escolha outro motivo ou corrija a validade.");
        }
        lotes.debitar(item, qtd, Map.of(lote.idlote, qtd));
        item.saldo = item.saldo.subtract(qtd);
        item.dataAtualizacao = LocalDateTime.now();
        item.usuarioAtualizacao = usuario;
        AlmoxMovimentacao m = AlmoxService.mov(item, AlmoxRules.MOV_PERDA, qtd.negate(), item.custoMedio, usuario);
        m.motivo = motivo;
        m.justificativa = justificativa;
        AlmoxService.comLote(m, lote);
        m.persist();
        auditoria.registrar(unidade, usuario, "deu baixa por " + motivo.toLowerCase() + " em " + numero(qtd) + " " + item.unidadeMedida + " de "
                + item.descricao + " (" + lote.rotulo() + ")" + (justificativa == null ? "" : ": " + justificativa)
                + "; saldo agora " + numero(item.saldo));
        return item;
    }

    /** Separa o lote do uso (recolhimento, suspeita). Vale para todas as validades desse numero de lote no item. */
    @Transactional
    public List<AlmoxLote> bloquear(String unidade, Long idlote, Map<String, Object> p, String usuario) {
        AlmoxLote lote = loteComItemTravado(unidade, idlote);
        String motivo = motivoBloqueio(p);
        if (lote.bloqueio != null) throw new IllegalStateException("Esse lote ja esta bloqueado: " + lote.bloqueio + ".");
        List<AlmoxLote> mesmos = mesmoNumero(lote);
        for (AlmoxLote l : mesmos) {
            l.bloqueio = motivo;
            l.bloqueadoEm = LocalDateTime.now();
            l.bloqueadoPor = usuario;
        }
        auditoria.registrar(unidade, usuario, "bloqueou " + rotulos(lote, mesmos) + ". Motivo: " + motivo);
        return mesmos;
    }

    @Transactional
    public List<AlmoxLote> liberar(String unidade, Long idlote, Map<String, Object> p, String usuario) {
        AlmoxLote lote = loteComItemTravado(unidade, idlote);
        String motivo = motivoBloqueio(p);
        if (lote.bloqueio == null) throw new IllegalStateException("Esse lote nao esta bloqueado.");
        List<AlmoxLote> mesmos = mesmoNumero(lote);
        String era = lote.bloqueio;
        for (AlmoxLote l : mesmos) {
            l.bloqueio = null;
            l.bloqueadoEm = null;
            l.bloqueadoPor = null;
        }
        auditoria.registrar(unidade, usuario, "liberou " + rotulos(lote, mesmos) + " (estava bloqueado: " + era + "). Motivo: " + motivo);
        return mesmos;
    }

    /** Onde foi parar um lote: o que resta aqui, quem forneceu e quais setores e unidades receberam. */
    public List<Map<String, Object>> rastrear(String unidade, String numero) {
        String nome = AlmoxRules.loteLimpo(numero);
        if (nome == null) throw new IllegalArgumentException("Informe o numero do lote.");
        Map<Long, List<AlmoxLote>> porItem = AlmoxLote.<AlmoxLote>find("unidade = ?1 and lote = ?2 order by iditem, idlote", unidade, nome)
                .list().stream().collect(Collectors.groupingBy(l -> l.iditem, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> resposta = new ArrayList<>();
        porItem.forEach((iditem, lista) -> {
            AlmoxItem item = AlmoxItem.findById(iditem);
            List<Long> ids = lista.stream().map(l -> l.idlote).toList();
            List<AlmoxMovimentacao> movs = AlmoxMovimentacao.<AlmoxMovimentacao>find(
                    "iditem = ?1 and (idlote in ?2 or lote = ?3) order by idmovimentacao", iditem, ids, nome).list();
            Map<String, Map<String, Object>> destinos = new LinkedHashMap<>();
            List<Map<String, Object>> origens = new ArrayList<>();
            for (AlmoxMovimentacao m : movs) {
                if (AlmoxRules.MOV_SAIDA.equals(m.tipo) || AlmoxRules.MOV_DEVOLUCAO.equals(m.tipo)) {
                    somar(destinos, m.setor == null ? "SEM SETOR" : m.setor, false, m.quantidade.negate(), m.dataMovimentacao);
                } else if (AlmoxRules.MOV_ENTRADA.equals(m.tipo)) {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("fornecedor", m.fornecedor);
                    o.put("documento", m.documento);
                    o.put("quantidade", m.quantidade);
                    o.put("data", m.dataMovimentacao);
                    origens.add(o);
                }
            }
            AlmoxTransferencia.getEntityManager().createQuery(
                    "select t.destino, coalesce(ti.quantidadeRecebida, ti.quantidade), t.dataEnvio from AlmoxTransferenciaItem ti, AlmoxTransferencia t "
                            + "where t.idtransferencia = ti.idtransferencia and t.origem = :un and t.status <> :cancelada and ti.iditem = :item and ti.lote = :lote "
                            + "order by t.idtransferencia", Object[].class)
                    .setParameter("un", unidade).setParameter("cancelada", AlmoxRules.TR_CANCELADA).setParameter("item", iditem).setParameter("lote", nome)
                    .getResultList().forEach(l -> somar(destinos, (String) l[0], true, (BigDecimal) l[1], (LocalDateTime) l[2]));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("idlote", lista.get(0).idlote);
            r.put("lote", nome);
            r.put("descricao", item.descricao);
            r.put("unidadeMedida", item.unidadeMedida);
            r.put("validades", lista.stream().map(l -> l.validade).filter(java.util.Objects::nonNull).distinct().sorted().toList());
            r.put("saldo", lista.stream().map(l -> l.saldo).reduce(BigDecimal.ZERO, BigDecimal::add));
            r.put("bloqueio", lista.stream().map(l -> l.bloqueio).filter(java.util.Objects::nonNull).findFirst().orElse(null));
            r.put("origens", origens);
            // Devolveu tudo: o setor nao esta mais com o material.
            r.put("destinos", destinos.values().stream().filter(d -> ((BigDecimal) d.get("quantidade")).signum() > 0).toList());
            resposta.add(r);
        });
        return resposta;
    }

    private static void somar(Map<String, Map<String, Object>> destinos, String nome, boolean outraUnidade, BigDecimal q, LocalDateTime quando) {
        Map<String, Object> d = destinos.computeIfAbsent((outraUnidade ? "U:" : "S:") + nome, k -> {
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("destino", nome);
            n.put("outraUnidade", outraUnidade);
            n.put("quantidade", BigDecimal.ZERO);
            return n;
        });
        d.put("quantidade", ((BigDecimal) d.get("quantidade")).add(q));
        if (q.signum() > 0) d.put("ultima", quando);
    }

    private static String motivoBloqueio(Map<String, Object> p) {
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo.");
        if (motivo.length() > 300) throw new IllegalArgumentException("Motivo muito longo (ate 300 letras).");
        return motivo;
    }

    private static List<AlmoxLote> mesmoNumero(AlmoxLote lote) {
        return lote.lote == null ? List.of(lote)
                : AlmoxLote.<AlmoxLote>find("iditem = ?1 and lote = ?2 order by idlote", lote.iditem, lote.lote).list();
    }

    private static String rotulos(AlmoxLote lote, List<AlmoxLote> mesmos) {
        AlmoxItem item = AlmoxItem.findById(lote.iditem);
        BigDecimal saldo = mesmos.stream().map(l -> l.saldo).reduce(BigDecimal.ZERO, BigDecimal::add);
        return (lote.lote == null ? "o material " + lote.rotulo() : "o lote " + lote.lote) + " de " + item.descricao
                + " (" + numero(saldo) + " " + item.unidadeMedida + " em estoque)";
    }

    /** O setor devolveu material de um pedido ja entregue: volta ao mesmo lote e pelo mesmo custo da saida. */
    @Transactional
    public Map<String, Object> devolver(String unidade, Long idrequisicao, Map<String, Object> p, String usuario) {
        AlmoxRequisicao req = almox.requisicaoTravada(unidade, idrequisicao);
        if (!AlmoxRules.REQ_ATENDIDA.equals(req.status) && !AlmoxRules.REQ_PARCIAL.equals(req.status)) {
            throw new IllegalStateException("So pedido entregue aceita devolucao.");
        }
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo da devolucao.");
        Map<Long, BigDecimal> devolvido = new HashMap<>();
        if (p.get("itens") instanceof List<?> lista) {
            for (Object o : lista) {
                if (o instanceof Map<?, ?> linha) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> l = (Map<String, Object>) linha;
                    BigDecimal q = AlmoxService.naoNegativo(AlmoxService.decimal(l, "quantidade"), "Quantidade devolvida");
                    if (q.signum() > 0) devolvido.put(AlmoxService.longo(l, "idrequisicaoitem"), q);
                }
            }
        }
        if (devolvido.isEmpty()) throw new IllegalArgumentException("Informe a quantidade devolvida de ao menos um item.");
        List<AlmoxRequisicaoItem> itens = AlmoxRequisicaoItem.<AlmoxRequisicaoItem>find("idrequisicao", idrequisicao).list();
        if (!itens.stream().map(i -> i.idrequisicaoitem).toList().containsAll(devolvido.keySet())) {
            throw new NotFoundException("Item nao pertence a este pedido.");
        }
        Map<Long, AlmoxItem> travados = almox.travarItens(unidade, itens.stream().map(i -> i.iditem).toList());
        List<String> resumo = new ArrayList<>();
        for (AlmoxRequisicaoItem ri : itens) {
            BigDecimal q = devolvido.get(ri.idrequisicaoitem);
            if (q == null) continue;
            AlmoxItem item = travados.get(ri.iditem);
            if (item == null) throw new NotFoundException("Item nao encontrado nesta unidade.");
            BigDecimal ja = ri.quantidadeDevolvida == null ? BigDecimal.ZERO : ri.quantidadeDevolvida;
            BigDecimal comSetor = (ri.quantidadeAtendida == null ? BigDecimal.ZERO : ri.quantidadeAtendida).subtract(ja);
            if (q.compareTo(comSetor) > 0) {
                throw new IllegalArgumentException("Devolucao maior que o entregue de " + item.descricao + " (com o setor: " + numero(comSetor) + ").");
            }
            ri.quantidadeDevolvida = ja.add(q);
            devolverAosLotes(req, item, q, motivo, usuario);
            resumo.add(numero(q) + " " + item.unidadeMedida + " de " + item.descricao);
        }
        auditoria.registrar(unidade, usuario, "recebeu de volta do setor " + req.setor + " (pedido n " + req.idrequisicao + "): "
                + String.join(", ", resumo) + ". Motivo: " + motivo);
        almox.avisarMovimento(req, usuario);
        return almox.detalhar(req);
    }

    private void devolverAosLotes(AlmoxRequisicao req, AlmoxItem item, BigDecimal quantidade, String motivo, String usuario) {
        List<AlmoxMovimentacao> movs = AlmoxMovimentacao.<AlmoxMovimentacao>find(
                "idrequisicao = ?1 and iditem = ?2 order by idmovimentacao", req.idrequisicao, item.iditem).list();
        // Quanto de cada lote ainda esta com o setor (saidas menos devolucoes anteriores).
        Map<Long, BigDecimal> comSetor = new LinkedHashMap<>();
        Map<Long, BigDecimal> custo = new HashMap<>();
        for (AlmoxMovimentacao m : movs) {
            Long id = m.idlote == null ? 0L : m.idlote;
            if (AlmoxRules.MOV_SAIDA.equals(m.tipo) || AlmoxRules.MOV_DEVOLUCAO.equals(m.tipo)) {
                comSetor.merge(id, m.quantidade.negate(), BigDecimal::add);
                custo.putIfAbsent(id, m.custoUnitario);
            }
        }
        BigDecimal falta = quantidade;
        for (Map.Entry<Long, BigDecimal> e : comSetor.entrySet()) {
            BigDecimal parte = falta.min(e.getValue());
            if (parte.signum() <= 0) continue;
            AlmoxLote origem = e.getKey() == 0L ? null : AlmoxLote.findById(e.getKey());
            AlmoxLote lote = lotes.creditar(item, origem == null ? null : origem.lote, origem == null ? null : origem.validade, parte);
            BigDecimal c = custo.get(e.getKey());
            item.custoMedio = AlmoxRules.custoMedio(item.saldo, item.custoMedio, parte, c);
            item.saldo = item.saldo.add(parte);
            item.dataAtualizacao = LocalDateTime.now();
            item.usuarioAtualizacao = usuario;
            AlmoxMovimentacao m = AlmoxService.mov(item, AlmoxRules.MOV_DEVOLUCAO, parte, c == null ? item.custoMedio : c, usuario);
            m.setor = req.setor;
            m.idrequisicao = req.idrequisicao;
            m.justificativa = motivo;
            AlmoxService.comLote(m, lote);
            m.persist();
            falta = falta.subtract(parte);
        }
        if (falta.signum() > 0) throw new IllegalStateException("Nao ha saida registrada para devolver " + item.descricao + ".");
    }

    /** Trava o item antes de ler o lote, para o saldo do lote lido ja ser o definitivo. */
    private AlmoxLote loteComItemTravado(String unidade, Long idlote) {
        Long iditem = idlote == null ? null : AlmoxLote.getEntityManager()
                .createQuery("select l.iditem from AlmoxLote l where l.idlote = :id and l.unidade = :un", Long.class)
                .setParameter("id", idlote).setParameter("un", unidade).getResultStream().findFirst().orElse(null);
        if (iditem == null) throw new NotFoundException("Lote nao encontrado nesta unidade.");
        almox.itemTravado(unidade, iditem);
        return AlmoxLote.findById(idlote);
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
