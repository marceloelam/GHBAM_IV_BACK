package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Inventario: abre, conta (sem mostrar o saldo do sistema), reconta a divergencia e fecha
 * ajustando o estoque. O almoxarifado continua entregando durante a contagem: a diferenca e
 * medida contra o saldo do momento em que a contagem foi lancada e aplicada sobre o saldo atual.
 */
@ApplicationScoped
public class AlmoxInventarioService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxLoteService lotes;

    @Inject
    AlmoxAuditoria auditoria;

    public List<Map<String, Object>> listar(String unidade) {
        return AlmoxInventario.<AlmoxInventario>find("unidade = ?1 order by idinventario desc", unidade).page(0, 60).list().stream()
                .map(this::resumo).toList();
    }

    @Transactional
    public Map<String, Object> abrir(String unidade, Map<String, Object> p, String usuario) {
        if (AlmoxInventario.count("unidade = ?1 and status = ?2", unidade, AlmoxRules.INV_CONTAGEM) > 0) {
            throw new IllegalStateException("Ja existe um inventario em contagem. Feche ou cancele antes de abrir outro.");
        }
        AlmoxInventario inv = new AlmoxInventario();
        inv.unidade = unidade;
        inv.tipo = AlmoxRules.tipoInventario(AlmoxService.texto(p, "tipo"));
        inv.grupo = "GRUPO".equals(inv.tipo) ? AlmoxRules.grupo(AlmoxService.texto(p, "grupo")) : null;
        inv.status = AlmoxRules.INV_CONTAGEM;
        inv.comissao = AlmoxService.textoOuNulo(p, "comissao");
        inv.observacao = AlmoxService.textoOuNulo(p, "observacao");
        inv.usuarioAbertura = usuario;

        Set<Long> classeA = !"CLASSE_A".equals(inv.tipo) ? Set.of() : almox.curvaAbc(unidade, 90).stream()
                .filter(l -> "A".equals(l.get("classe"))).map(l -> (Long) l.get("iditem")).collect(Collectors.toSet());
        List<AlmoxItem> itens = almox.listarItens(unidade, true).stream()
                .filter(i -> inv.grupo == null || inv.grupo.equals(i.grupo))
                .filter(i -> !"CLASSE_A".equals(inv.tipo) || classeA.contains(i.iditem)).toList();
        if (itens.isEmpty()) {
            throw new IllegalStateException("CLASSE_A".equals(inv.tipo) ? "Nenhum item classe A: nao houve consumo nos ultimos 90 dias."
                    : "Nenhum item ativo para contar.");
        }
        inv.persist();
        Map<Long, List<AlmoxLote>> porItem = lotes.comSaldo(itens.stream().map(i -> i.iditem).toList()).stream()
                .collect(Collectors.groupingBy(l -> l.iditem));
        for (AlmoxItem item : itens) {
            List<AlmoxLote> doItem = porItem.getOrDefault(item.iditem, List.of());
            if (doItem.isEmpty()) novaLinha(inv, item.iditem, null);
            doItem.forEach(l -> novaLinha(inv, item.iditem, l));
        }
        auditoria.registrar(unidade, usuario, "abriu o inventario n " + inv.idinventario + " (" + inv.tipo.toLowerCase().replace('_', ' ')
                + (inv.grupo == null ? "" : " " + inv.grupo) + ") com " + itens.size() + " item(ns)");
        return detalhe(inv);
    }

    public Map<String, Object> detalhar(String unidade, Long id) {
        AlmoxInventario inv = AlmoxInventario.<AlmoxInventario>find("idinventario = ?1 and unidade = ?2", id, unidade).firstResult();
        if (inv == null) throw new NotFoundException("Inventario nao encontrado nesta unidade.");
        return detalhe(inv);
    }

    /** Lanca contagens. Linha ja contada e lancada de novo vira recontagem; o primeiro numero fica guardado. */
    @Transactional
    public Map<String, Object> contar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxInventario inv = emContagem(unidade, id);
        Map<Long, BigDecimal> contado = new LinkedHashMap<>();
        if (p != null && p.get("linhas") instanceof List<?> lista) {
            for (Object o : lista) {
                if (!(o instanceof Map<?, ?> m)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> l = (Map<String, Object>) m;
                BigDecimal q = AlmoxService.decimal(l, "contado");
                if (q != null) contado.put(AlmoxService.longo(l, "idlinha"), AlmoxService.naoNegativo(q, "Quantidade contada"));
            }
        }
        if (contado.isEmpty()) throw new IllegalArgumentException("Informe ao menos uma contagem.");
        Map<Long, AlmoxInventarioLinha> linhas = linhasDe(inv).stream().filter(l -> contado.containsKey(l.idlinha))
                .collect(Collectors.toMap(l -> l.idlinha, Function.identity()));
        if (linhas.size() != contado.size()) throw new NotFoundException("Linha nao pertence a este inventario.");
        // Trava os itens: o saldo lido e o do instante do lancamento, sem entrega pela metade.
        Map<Long, AlmoxItem> itens = almox.travarItens(unidade, linhas.values().stream().map(l -> l.iditem).toList());
        List<String> texto = new ArrayList<>();
        contado.forEach((idlinha, q) -> {
            AlmoxInventarioLinha l = linhas.get(idlinha);
            registrarContagem(l, itens.get(l.iditem), q, usuario);
            texto.add(itens.get(l.iditem).descricao + " = " + numero(q) + (Boolean.TRUE.equals(l.recontado) ? " (recontagem, antes " + numero(l.contagemAnterior) + ")" : ""));
        });
        auditoria.registrar(unidade, usuario, "lancou contagem no inventario n " + id + ": " + String.join("; ", texto));
        return detalhe(inv);
    }

    /** Material achado na prateleira que o sistema nao tinha: entra como linha com saldo zero ja contada. */
    @Transactional
    public Map<String, Object> encontrado(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxInventario inv = emContagem(unidade, id);
        AlmoxItem item = almox.itemTravado(unidade, AlmoxService.longo(p, "iditem"));
        if (!Boolean.TRUE.equals(item.ativo)) throw new IllegalStateException(item.descricao + " esta inativo.");
        BigDecimal q = AlmoxService.positivo(AlmoxService.decimal(p, "contado"), "Quantidade encontrada");
        AlmoxLote lote = lotes.loteDe(item, AlmoxService.texto(p, "lote"), AlmoxService.data(p, "validade"));
        List<AlmoxInventarioLinha> doItem = linhasDe(inv).stream().filter(l -> l.iditem.equals(item.iditem)).toList();
        if (doItem.stream().anyMatch(l -> lote.idlote.equals(l.idlote))) {
            throw new IllegalStateException("Esse lote ja esta na lista do inventario: lance a contagem na linha dele.");
        }
        // Item que estava sem saldo tem uma linha vazia esperando: usa ela em vez de criar outra.
        AlmoxInventarioLinha linha = doItem.stream().filter(l -> l.idlote == null && l.contado == null).findFirst().orElse(null);
        if (linha == null) linha = novaLinha(inv, item.iditem, lote);
        else linha.idlote = lote.idlote;
        registrarContagem(linha, item, q, usuario);
        auditoria.registrar(unidade, usuario, "encontrou no inventario n " + id + " " + numero(q) + " " + item.unidadeMedida + " de "
                + item.descricao + " (" + lote.rotulo() + ") fora da lista");
        return detalhe(inv);
    }

    /** Aplica as diferencas no estoque e calcula a acuracia. Linha nao contada fica como esta. */
    @Transactional
    public Map<String, Object> fechar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxInventario inv = emContagem(unidade, id);
        List<AlmoxInventarioLinha> linhas = linhasDe(inv);
        List<AlmoxInventarioLinha> contadas = linhas.stream().filter(l -> l.contado != null).toList();
        if (contadas.isEmpty()) throw new IllegalStateException("Nada foi contado ainda. Para desistir, cancele o inventario.");
        int pendentes = linhas.size() - contadas.size();
        if (pendentes > 0 && !"true".equalsIgnoreCase(AlmoxService.texto(p, "confirmarPendentes"))) {
            throw new IllegalStateException("Ha " + pendentes + " linha(s) sem contagem. Conte ou confirme o fechamento assim mesmo.");
        }
        List<AlmoxInventarioLinha> divergentes = contadas.stream().filter(l -> diferenca(l).signum() != 0).toList();
        String justificativa = AlmoxService.textoOuNulo(p, "justificativa");
        if (!divergentes.isEmpty() && justificativa == null) {
            throw new IllegalArgumentException("Ha diferencas: informe a justificativa.");
        }
        Map<Long, AlmoxItem> itens = almox.travarItens(unidade, contadas.stream().map(l -> l.iditem).toList());
        BigDecimal valor = BigDecimal.ZERO;
        for (AlmoxInventarioLinha l : contadas) {
            AlmoxItem item = itens.get(l.iditem);
            BigDecimal dif = diferenca(l);
            AlmoxLote lote = AlmoxLote.findById(l.idlote);
            lote.conferir = Boolean.FALSE;
            l.valorDiferenca = dif.multiply(item.custoMedio).setScale(2, RoundingMode.HALF_UP);
            valor = valor.add(l.valorDiferenca);
            if (dif.signum() == 0) continue;
            if (dif.signum() > 0) {
                lotes.creditar(item, lote.lote, lote.validade, dif);
            } else {
                if (lote.saldo.compareTo(dif.negate()) < 0) {
                    throw new IllegalStateException(item.descricao + " (" + lote.rotulo() + ") teve saida depois da contagem. Conte essa linha de novo.");
                }
                lotes.debitar(item, dif.negate(), Map.of(lote.idlote, dif.negate()));
            }
            item.saldo = item.saldo.add(dif);
            item.dataAtualizacao = LocalDateTime.now();
            item.usuarioAtualizacao = usuario;
            AlmoxMovimentacao m = AlmoxService.mov(item, AlmoxRules.MOV_AJUSTE, dif, item.custoMedio, usuario);
            m.documento = "INVENTARIO " + inv.idinventario;
            m.justificativa = justificativa;
            AlmoxService.comLote(m, lote);
            m.persist();
        }
        Set<Long> itensContados = contadas.stream().map(l -> l.iditem).collect(Collectors.toSet());
        Set<Long> itensErrados = divergentes.stream().map(l -> l.iditem).collect(Collectors.toCollection(HashSet::new));
        inv.itensContados = itensContados.size();
        inv.itensCorretos = itensContados.size() - itensErrados.size();
        inv.valorDiferenca = valor;
        inv.justificativa = justificativa;
        inv.status = AlmoxRules.INV_FECHADO;
        inv.dataEncerramento = LocalDateTime.now();
        inv.usuarioEncerramento = usuario;
        auditoria.registrar(unidade, usuario, "fechou o inventario n " + id + ": acuracia " + AlmoxRules.acuracia(inv.itensCorretos, inv.itensContados)
                + "%, " + divergentes.size() + " linha(s) ajustada(s), diferenca de R$ " + valor + (pendentes > 0 ? ", " + pendentes + " linha(s) sem contar" : "")
                + (justificativa == null ? "" : ". Justificativa: " + justificativa));
        return detalhe(inv);
    }

    @Transactional
    public Map<String, Object> cancelar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxInventario inv = emContagem(unidade, id);
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo do cancelamento.");
        inv.status = AlmoxRules.INV_CANCELADO;
        inv.justificativa = motivo;
        inv.dataEncerramento = LocalDateTime.now();
        inv.usuarioEncerramento = usuario;
        auditoria.registrar(unidade, usuario, "cancelou o inventario n " + id + " sem mudar o estoque: " + motivo);
        return detalhe(inv);
    }

    // ---- Apoio ----

    private void registrarContagem(AlmoxInventarioLinha l, AlmoxItem item, BigDecimal q, String usuario) {
        if (l.contado != null) {
            l.contagemAnterior = l.contado;
            l.recontado = Boolean.TRUE;
        }
        AlmoxLote lote;
        if (l.idlote == null) {
            // Item estava zerado na abertura: se chegou material com lote depois, contar aqui somaria duas vezes.
            if (q.signum() > 0 && lotes.comSaldo(List.of(item.iditem)).stream().anyMatch(x -> x.lote != null || x.validade != null)) {
                throw new IllegalStateException(item.descricao + " recebeu material depois da abertura. Lance a contagem em \"Lote fora da lista\", com o lote da embalagem.");
            }
            lote = lotes.loteDe(item, null, null);
            l.idlote = lote.idlote;
        } else {
            lote = AlmoxLote.findById(l.idlote);
        }
        l.saldoContagem = lote.saldo;
        l.contado = q;
        l.usuarioContagem = usuario;
        l.dataContagem = LocalDateTime.now();
    }

    private AlmoxInventarioLinha novaLinha(AlmoxInventario inv, Long iditem, AlmoxLote lote) {
        AlmoxInventarioLinha l = new AlmoxInventarioLinha();
        l.idinventario = inv.idinventario;
        l.iditem = iditem;
        l.idlote = lote == null ? null : lote.idlote;
        l.saldoAbertura = lote == null ? BigDecimal.ZERO : lote.saldo;
        l.recontado = Boolean.FALSE;
        l.persist();
        return l;
    }

    private static BigDecimal diferenca(AlmoxInventarioLinha l) {
        return l.contado.subtract(l.saldoContagem);
    }

    private static List<AlmoxInventarioLinha> linhasDe(AlmoxInventario inv) {
        return AlmoxInventarioLinha.<AlmoxInventarioLinha>find("idinventario = ?1 order by idlinha", inv.idinventario).list();
    }

    /** Inventario travado: dois cliques em "Fechar" nao ajustam o estoque duas vezes. */
    private static AlmoxInventario emContagem(String unidade, Long id) {
        AlmoxInventario inv = id == null ? null : AlmoxInventario.<AlmoxInventario>find("idinventario = ?1 and unidade = ?2", id, unidade)
                .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (inv == null) throw new NotFoundException("Inventario nao encontrado nesta unidade.");
        if (!AlmoxRules.INV_CONTAGEM.equals(inv.status)) throw new IllegalStateException("Inventario ja esta " + inv.status.toLowerCase() + ".");
        return inv;
    }

    private Map<String, Object> resumo(AlmoxInventario inv) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("inventario", inv);
        r.put("acuracia", AlmoxRules.acuracia(inv.itensCorretos, inv.itensContados));
        return r;
    }

    private Map<String, Object> detalhe(AlmoxInventario inv) {
        List<AlmoxInventarioLinha> linhas = linhasDe(inv);
        List<Long> idItens = linhas.stream().map(l -> l.iditem).distinct().toList();
        Map<Long, AlmoxItem> itens = idItens.isEmpty() ? Map.of() : AlmoxItem.<AlmoxItem>find("iditem in ?1", idItens).list().stream()
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
        List<Long> idLotes = linhas.stream().map(l -> l.idlote).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, AlmoxLote> porLote = idLotes.isEmpty() ? new HashMap<>() : AlmoxLote.<AlmoxLote>find("idlote in ?1", idLotes).list().stream()
                .collect(Collectors.toMap(l -> l.idlote, Function.identity()));
        List<Map<String, Object>> saida = new ArrayList<>();
        for (AlmoxInventarioLinha l : linhas) {
            AlmoxItem i = itens.get(l.iditem);
            AlmoxLote lote = l.idlote == null ? null : porLote.get(l.idlote);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idlinha", l.idlinha);
            m.put("iditem", l.iditem);
            m.put("descricao", i.descricao);
            m.put("codigo", i.codigo);
            m.put("grupo", i.grupo);
            m.put("unidadeMedida", i.unidadeMedida);
            m.put("lote", lote == null ? null : lote.lote);
            m.put("validade", lote == null ? null : lote.validade);
            m.put("contado", l.contado);
            m.put("contagemAnterior", l.contagemAnterior);
            m.put("recontado", l.recontado);
            m.put("usuarioContagem", l.usuarioContagem);
            // Contagem cega: o saldo do sistema so aparece depois que a linha foi contada.
            m.put("saldoSistema", l.contado == null ? null : l.saldoContagem);
            m.put("diferenca", l.contado == null ? null : diferenca(l));
            m.put("valorDiferenca", l.contado == null ? null : l.valorDiferenca != null ? l.valorDiferenca
                    : diferenca(l).multiply(i.custoMedio).setScale(2, RoundingMode.HALF_UP));
            saida.add(m);
        }
        saida.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("descricao"))
                .thenComparing(m -> (LocalDate) m.get("validade"), Comparator.nullsLast(Comparator.naturalOrder())));
        Map<String, Object> r = resumo(inv);
        r.put("linhas", saida);
        return r;
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
