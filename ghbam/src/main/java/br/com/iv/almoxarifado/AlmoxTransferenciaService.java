package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Transferencia entre unidades do mesmo municipio. Ao enviar, sai do estoque da origem; so entra
 * no destino quando ele confere e confirma. Faltou algo, a origem decide: voltou ou se perdeu.
 */
@ApplicationScoped
public class AlmoxTransferenciaService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxLoteService lotes;

    @Inject
    AlmoxUnidades unidades;

    @Inject
    AlmoxAuditoria auditoria;

    public List<String> destinos(String unidade) {
        return unidades.doMunicipio().stream().filter(u -> !u.equals(unidade)).toList();
    }

    public List<Map<String, Object>> listar(String unidade) {
        List<AlmoxTransferencia> lista = AlmoxTransferencia.<AlmoxTransferencia>find("origem = ?1 or destino = ?1 order by idtransferencia desc", unidade)
                .page(0, 200).list();
        // So busca o catalogo da unidade se houver material a receber.
        boolean aReceber = lista.stream().anyMatch(t -> aguarda(t, unidade));
        List<AlmoxItem> meus = aReceber ? itensAtivos(unidade) : List.of();
        return lista.stream().map(t -> detalhar(t, aguarda(t, unidade) ? meus : List.of())).toList();
    }

    @Transactional
    public Map<String, Object> enviar(String unidade, Map<String, Object> p, String usuario) {
        String destino = AlmoxRules.normalizar(AlmoxService.texto(p, "destino"));
        if (destino.equals(unidade)) throw new IllegalArgumentException("Escolha uma unidade diferente da sua.");
        if (!destinos(unidade).contains(destino)) throw new IllegalArgumentException("Escolha a unidade de destino.");
        Map<Long, BigDecimal> escolha = new LinkedHashMap<>();
        if (p.get("itens") instanceof List<?> lista) {
            for (Object o : lista) {
                if (!(o instanceof Map<?, ?> m)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> l = (Map<String, Object>) m;
                escolha.merge(AlmoxService.longo(l, "idlote"), AlmoxService.positivo(AlmoxService.decimal(l, "quantidade"), "Quantidade"), BigDecimal::add);
            }
        }
        if (escolha.isEmpty()) throw new IllegalArgumentException("Inclua ao menos um material.");
        // Trava os itens antes de ler os lotes, para o saldo lido ja ser o definitivo.
        List<Object[]> donos = AlmoxLote.getEntityManager().createQuery("select l.idlote, l.iditem from AlmoxLote l where l.idlote in :ids and l.unidade = :un", Object[].class)
                .setParameter("ids", escolha.keySet()).setParameter("un", unidade).getResultList();
        if (donos.size() != escolha.size()) throw new NotFoundException("Lote nao encontrado nesta unidade.");
        Map<Long, Long> itemDoLote = donos.stream().collect(Collectors.toMap(d -> (Long) d[0], d -> (Long) d[1]));
        Map<Long, AlmoxItem> itens = almox.travarItens(unidade, new ArrayList<>(itemDoLote.values()));

        AlmoxTransferencia t = new AlmoxTransferencia();
        t.origem = unidade;
        t.destino = destino;
        t.status = AlmoxRules.TR_ENVIADA;
        t.observacao = AlmoxService.textoOuNulo(p, "observacao");
        t.usuarioEnvio = usuario;
        t.persist();
        List<String> texto = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> e : escolha.entrySet()) {
            AlmoxItem item = itens.get(itemDoLote.get(e.getKey()));
            AlmoxLote lote = lotes.debitar(item, e.getValue(), Map.of(e.getKey(), e.getValue())).get(0).lote();
            if (lote.bloqueio != null) {
                throw new IllegalStateException(item.descricao + " (" + lote.rotulo() + ") esta bloqueado: " + lote.bloqueio + ".");
            }
            if (AlmoxRules.vencido(lote.validade, LocalDate.now())) {
                throw new IllegalStateException(item.descricao + " (" + lote.rotulo() + ") esta vencido: de baixa em Lotes e validade.");
            }
            item.saldo = item.saldo.subtract(e.getValue());
            AlmoxTransferenciaItem ti = new AlmoxTransferenciaItem();
            ti.idtransferencia = t.idtransferencia;
            ti.iditem = item.iditem;
            ti.idlote = lote.idlote;
            ti.lote = lote.lote;
            ti.validade = lote.validade;
            ti.quantidade = e.getValue();
            ti.custoUnitario = item.custoMedio;
            ti.persist();
            movimentar(t, item, lote, AlmoxRules.MOV_TRANSF_SAIDA, e.getValue().negate(), ti.custoUnitario, "ENVIADO PARA " + destino, usuario);
            texto.add(numero(e.getValue()) + " " + item.unidadeMedida + " de " + item.descricao + " (" + lote.rotulo() + ")");
        }
        auditoria.registrar(unidade, usuario, "enviou para " + destino + " (transferencia n " + t.idtransferencia + "): " + String.join("; ", texto));
        return detalhar(t, List.of());
    }

    /** O destino confere o que chegou e diz a qual item dele corresponde ("NOVO" cadastra). */
    @Transactional
    public Map<String, Object> receber(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxTransferencia t = travada(id);
        if (!t.destino.equals(unidade)) throw new NotFoundException("Transferencia nao encontrada para esta unidade.");
        exigir(t, AlmoxRules.TR_ENVIADA);
        List<AlmoxTransferenciaItem> itens = itensDe(t);
        Map<Long, Map<String, Object>> linhas = AlmoxRecebimentoService.linhas(p, "idtransferenciaitem");
        Map<Long, AlmoxItem> daOrigem = porId(itens.stream().map(i -> i.iditem).toList());
        // Trava o catalogo ja na leitura: item lido antes da trava poderia regravar um saldo antigo.
        List<AlmoxItem> meus = AlmoxItem.<AlmoxItem>find("unidade = ?1 order by iditem", unidade).withLock(LockModeType.PESSIMISTIC_WRITE).list()
                .stream().filter(i -> Boolean.TRUE.equals(i.ativo)).toList();
        // Dois lotes do mesmo material novo viram um cadastro so.
        Map<Long, Long> novos = new HashMap<>();
        boolean faltou = false;
        for (AlmoxTransferenciaItem ti : itens) {
            Map<String, Object> l = linhas.get(ti.idtransferenciaitem);
            BigDecimal q = l == null ? null : AlmoxService.decimal(l, "quantidadeRecebida");
            if (q == null) throw new IllegalArgumentException("Informe quanto chegou de cada material (zero se nao chegou).");
            AlmoxService.naoNegativo(q, "Quantidade recebida");
            if (q.compareTo(ti.quantidade) > 0) throw new IllegalArgumentException("Quantidade recebida maior que a enviada.");
            ti.quantidadeRecebida = q;
            if (q.compareTo(ti.quantidade) < 0) faltou = true;
            if (q.signum() == 0) continue;
            AlmoxItem origem = daOrigem.get(ti.iditem);
            String escolhido = AlmoxService.textoOuNulo(l, "iditemDestino");
            if (escolhido != null && !"NOVO".equals(escolhido)) {
                AlmoxItem meu = meus.stream().filter(i -> escolhido.equals(String.valueOf(i.iditem))).findFirst()
                        .orElseThrow(() -> new NotFoundException("Item nao encontrado nesta unidade."));
                if (!AlmoxRules.normalizar(meu.unidadeMedida).equals(AlmoxRules.normalizar(origem.unidadeMedida))) {
                    throw new IllegalStateException(origem.descricao + " veio em " + origem.unidadeMedida + " e " + meu.descricao + " e controlado em "
                            + meu.unidadeMedida + ". Escolha outro item ou cadastre como novo.");
                }
                ti.iditemDestino = meu.iditem;
                continue;
            }
            AlmoxItem igual = sugestao(meus, origem);
            if (escolhido == null && igual != null) ti.iditemDestino = igual.iditem;
            else ti.iditemDestino = novos.computeIfAbsent(ti.iditem, k -> cadastrar(unidade, origem, usuario).iditem);
        }
        t.motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (faltou && t.motivo == null) throw new IllegalArgumentException("Chegou menos que o enviado: informe o que aconteceu.");
        Map<Long, AlmoxItem> travados = almox.travarItens(unidade, itens.stream().map(i -> i.iditemDestino).filter(Objects::nonNull).toList());
        List<String> texto = new ArrayList<>();
        for (AlmoxTransferenciaItem ti : itens) {
            if (ti.quantidadeRecebida.signum() == 0) continue;
            AlmoxItem item = travados.get(ti.iditemDestino);
            entrar(t, item, ti, ti.quantidadeRecebida, "RECEBIDO DE " + t.origem, usuario);
            texto.add(numero(ti.quantidadeRecebida) + " " + item.unidadeMedida + " de " + item.descricao);
        }
        t.status = faltou ? AlmoxRules.TR_DIVERGENTE : AlmoxRules.TR_RECEBIDA;
        t.dataRecebimento = LocalDateTime.now();
        t.usuarioRecebimento = usuario;
        auditoria.registrar(unidade, usuario, "recebeu de " + t.origem + " (transferencia n " + id + "): " + (texto.isEmpty() ? "nada" : String.join("; ", texto))
                + (faltou ? ". Faltou material: " + t.motivo : ""));
        return detalhar(t, List.of());
    }

    /** A origem decide sobre o que nao chegou: VOLTOU ao estoque ou PERDA. */
    @Transactional
    public Map<String, Object> resolver(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxTransferencia t = daOrigem(unidade, id);
        exigir(t, AlmoxRules.TR_DIVERGENTE);
        String decisao = AlmoxRules.normalizar(AlmoxService.texto(p, "decisao"));
        boolean perda = "PERDA".equals(decisao);
        if (!perda && !"VOLTOU".equals(decisao)) throw new IllegalArgumentException("Diga se o material voltou ou se perdeu.");
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o que foi apurado.");
        devolverOrigem(t, perda, motivo, usuario);
        t.status = AlmoxRules.TR_RECEBIDA;
        t.resolucao = (perda ? "Perda: " : "Voltou ao estoque: ") + motivo;
        auditoria.registrar(unidade, usuario, "resolveu a diferenca da transferencia n " + id + " para " + t.destino + ". " + t.resolucao);
        return detalhar(t, List.of());
    }

    /** Antes de o destino confirmar, a origem pode desistir: tudo volta aos lotes. */
    @Transactional
    public Map<String, Object> cancelar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxTransferencia t = daOrigem(unidade, id);
        exigir(t, AlmoxRules.TR_ENVIADA);
        t.motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (t.motivo == null) throw new IllegalArgumentException("Informe o motivo do cancelamento.");
        devolverOrigem(t, false, t.motivo, usuario);
        t.status = AlmoxRules.TR_CANCELADA;
        auditoria.registrar(unidade, usuario, "cancelou a transferencia n " + id + " para " + t.destino + "; o material voltou ao estoque: " + t.motivo);
        return detalhar(t, List.of());
    }

    // ---- Apoio ----

    private void devolverOrigem(AlmoxTransferencia t, boolean perda, String motivo, String usuario) {
        List<AlmoxTransferenciaItem> itens = itensDe(t);
        Map<Long, AlmoxItem> travados = almox.travarItens(t.origem, itens.stream().map(i -> i.iditem).toList());
        for (AlmoxTransferenciaItem ti : itens) {
            BigDecimal falta = ti.quantidade.subtract(ti.quantidadeRecebida == null ? BigDecimal.ZERO : ti.quantidadeRecebida);
            if (falta.signum() == 0) continue;
            AlmoxItem item = travados.get(ti.iditem);
            // Perda: volta e sai na mesma hora, para aparecer como perda da origem no fechamento do mes.
            AlmoxLote lote = entrar(t, item, ti, falta, "VOLTOU DE " + t.destino, usuario);
            if (!perda) {
                item.ativo = Boolean.TRUE;
                continue;
            }
            lotes.debitar(item, falta, Map.of(lote.idlote, falta));
            item.saldo = item.saldo.subtract(falta);
            AlmoxMovimentacao m = movimentar(t, item, lote, AlmoxRules.MOV_PERDA, falta.negate(), item.custoMedio, motivo, usuario);
            m.motivo = "EXTRAVIO";
        }
    }

    private AlmoxLote entrar(AlmoxTransferencia t, AlmoxItem item, AlmoxTransferenciaItem ti, BigDecimal q, String texto, String usuario) {
        AlmoxLote lote = lotes.creditar(item, ti.lote, ti.validade, q);
        item.custoMedio = AlmoxRules.custoMedio(item.saldo, item.custoMedio, q, ti.custoUnitario);
        item.saldo = item.saldo.add(q);
        movimentar(t, item, lote, AlmoxRules.MOV_TRANSF_ENTRADA, q, ti.custoUnitario, texto, usuario);
        return lote;
    }

    private static AlmoxMovimentacao movimentar(AlmoxTransferencia t, AlmoxItem item, AlmoxLote lote, String tipo, BigDecimal q, BigDecimal custo, String texto, String usuario) {
        item.dataAtualizacao = LocalDateTime.now();
        item.usuarioAtualizacao = usuario;
        AlmoxMovimentacao m = AlmoxService.mov(item, tipo, q, custo, usuario);
        m.documento = "TRANSFERENCIA " + t.idtransferencia;
        m.justificativa = texto;
        AlmoxService.comLote(m, lote);
        m.persist();
        return m;
    }

    private AlmoxItem cadastrar(String unidade, AlmoxItem origem, String usuario) {
        String nome = origem.descricao;
        for (int vez = 0; vez < 2; vez++) {
            AlmoxItem existe = AlmoxItem.<AlmoxItem>find("unidade = ?1 and descricao = ?2", unidade, nome).firstResult();
            if (existe == null) {
                Map<String, Object> p = new HashMap<>();
                p.put("descricao", nome);
                p.put("codigo", origem.codigo);
                p.put("unidadeMedida", origem.unidadeMedida);
                p.put("grupo", origem.grupo);
                return almox.salvarItem(unidade, null, p, usuario);
            }
            if (AlmoxRules.normalizar(existe.unidadeMedida).equals(AlmoxRules.normalizar(origem.unidadeMedida))) {
                existe.ativo = Boolean.TRUE;
                return existe;
            }
            // Mesmo nome em outra medida: o novo item leva a medida no nome.
            String sufixo = " (" + origem.unidadeMedida + ")";
            nome = nome.substring(0, Math.min(nome.length(), 160 - sufixo.length())) + sufixo;
        }
        throw new IllegalStateException("Ja existe " + nome + " em outra medida. Ajuste o cadastro do item.");
    }

    private static AlmoxItem sugestao(List<AlmoxItem> meus, AlmoxItem origem) {
        return meus.stream().filter(i -> AlmoxRules.mesmoMaterial(i.codigo, i.descricao, i.unidadeMedida, origem.codigo, origem.descricao, origem.unidadeMedida))
                .findFirst().orElse(null);
    }

    private Map<String, Object> detalhar(AlmoxTransferencia t, List<AlmoxItem> meus) {
        List<AlmoxTransferenciaItem> itens = itensDe(t);
        Map<Long, AlmoxItem> cadastro = porId(itens.stream().map(i -> i.iditem).toList());
        List<Map<String, Object>> linhas = new ArrayList<>();
        for (AlmoxTransferenciaItem ti : itens) {
            AlmoxItem origem = cadastro.get(ti.iditem);
            AlmoxItem igual = sugestao(meus, origem);
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("idtransferenciaitem", ti.idtransferenciaitem);
            l.put("descricao", origem.descricao);
            l.put("unidadeMedida", origem.unidadeMedida);
            l.put("lote", ti.lote);
            l.put("validade", ti.validade);
            l.put("quantidade", ti.quantidade);
            l.put("quantidadeRecebida", ti.quantidadeRecebida);
            l.put("custoUnitario", ti.custoUnitario);
            l.put("iditemSugerido", igual == null ? null : igual.iditem);
            linhas.add(l);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("transferencia", t);
        r.put("itens", linhas);
        return r;
    }

    private static boolean aguarda(AlmoxTransferencia t, String unidade) {
        return t.destino.equals(unidade) && AlmoxRules.TR_ENVIADA.equals(t.status);
    }

    private static List<AlmoxItem> itensAtivos(String unidade) {
        return AlmoxItem.<AlmoxItem>find("unidade = ?1 and ativo = true order by descricao", unidade).list();
    }

    private static List<AlmoxTransferenciaItem> itensDe(AlmoxTransferencia t) {
        return AlmoxTransferenciaItem.<AlmoxTransferenciaItem>find("idtransferencia = ?1 order by idtransferenciaitem", t.idtransferencia).list();
    }

    private static Map<Long, AlmoxItem> porId(List<Long> ids) {
        return ids.isEmpty() ? Map.of() : AlmoxItem.<AlmoxItem>find("iditem in ?1", ids.stream().distinct().toList()).list().stream()
                .collect(Collectors.toMap(i -> i.iditem, Function.identity()));
    }

    private static AlmoxTransferencia travada(Long id) {
        AlmoxTransferencia t = id == null ? null : AlmoxTransferencia.<AlmoxTransferencia>find("idtransferencia = ?1", id)
                .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (t == null) throw new NotFoundException("Transferencia nao encontrada.");
        return t;
    }

    private static AlmoxTransferencia daOrigem(String unidade, Long id) {
        AlmoxTransferencia t = travada(id);
        if (!t.origem.equals(unidade)) throw new NotFoundException("Transferencia nao encontrada nesta unidade.");
        return t;
    }

    private static void exigir(AlmoxTransferencia t, String status) {
        if (!status.equals(t.status)) throw new IllegalStateException("A transferencia ja esta " + t.status.toLowerCase() + ".");
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
