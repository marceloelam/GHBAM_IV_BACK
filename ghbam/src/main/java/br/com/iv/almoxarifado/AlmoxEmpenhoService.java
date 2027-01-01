package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Empenho do almoxarifado. Disponivel = valor + reforcos - anulacoes - ja recebido - o que ainda
 * falta chegar dos pedidos ligados. Sem saldo o sistema avisa e so segue com motivo, que vai ao log.
 */
@ApplicationScoped
public class AlmoxEmpenhoService {

    /** A tela reconhece este prefixo para pedir o motivo e repetir o envio. */
    static final String SEM_SALDO = "EMPENHO: ";

    /** Os valores de um empenho. */
    public record Saldo(BigDecimal atual, BigDecimal recebido, BigDecimal comprometido) {
        public BigDecimal disponivel() {
            return atual.subtract(recebido).subtract(comprometido);
        }
    }

    @Inject
    AlmoxGestaoService gestao;

    @Inject
    AlmoxAuditoria auditoria;

    public List<Map<String, Object>> listar(String unidade) {
        List<AlmoxEmpenho> lista = AlmoxEmpenho.<AlmoxEmpenho>find("unidade = ?1 order by status, dataEmpenho desc, idempenho desc", unidade).page(0, 300).list();
        if (lista.isEmpty()) return List.of();
        List<Long> ids = lista.stream().map(e -> e.idempenho).toList();
        Map<Long, Saldo> saldos = saldos(lista);
        Map<Long, String> nomes = AlmoxFornecedor.<AlmoxFornecedor>find("idfornecedor in ?1", lista.stream().map(e -> e.idfornecedor).distinct().toList())
                .list().stream().collect(Collectors.toMap(f -> f.idfornecedor, f -> f.nome));
        Map<Long, List<AlmoxEmpenhoMov>> movs = AlmoxEmpenhoMov.<AlmoxEmpenhoMov>find("idempenho in ?1 order by idempenhomov", ids).list().stream()
                .collect(Collectors.groupingBy(m -> m.idempenho));
        Map<Long, List<Long>> compras = AlmoxCompra.<AlmoxCompra>find("idempenho in ?1 order by idcompra", ids).list().stream()
                .collect(Collectors.groupingBy(c -> c.idempenho, Collectors.mapping(c -> c.idcompra, Collectors.toList())));
        return lista.stream().map(e -> {
            Saldo s = saldos.get(e.idempenho);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("empenho", e);
            r.put("fornecedor", nomes.get(e.idfornecedor));
            r.put("atual", s.atual());
            r.put("recebido", s.recebido());
            r.put("comprometido", s.comprometido());
            r.put("disponivel", s.disponivel());
            r.put("movimentos", movs.getOrDefault(e.idempenho, List.of()));
            r.put("compras", compras.getOrDefault(e.idempenho, List.of()));
            return r;
        }).toList();
    }

    @Transactional
    public AlmoxEmpenho salvar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxEmpenho e = id == null ? new AlmoxEmpenho() : ativo(unidade, id);
        String numero = AlmoxRules.normalizar(AlmoxService.texto(p, "numero"));
        if (numero.isEmpty()) throw new IllegalArgumentException("Informe o numero do empenho.");
        if (numero.length() > 40) throw new IllegalArgumentException("Numero do empenho muito longo.");
        LocalDate data = AlmoxService.data(p, "dataEmpenho");
        if (data == null) throw new IllegalArgumentException("Informe a data do empenho.");
        if (data.isAfter(LocalDate.now())) throw new IllegalArgumentException("Data do empenho no futuro.");
        BigDecimal valor = dinheiro(p, "valor");
        Long fornecedor = gestao.fornecedorDaUnidade(unidade, AlmoxService.longo(p, "idfornecedor")).idfornecedor;
        long repetido = id == null ? AlmoxEmpenho.count("unidade = ?1 and ano = ?2 and numero = ?3", unidade, data.getYear(), numero)
                : AlmoxEmpenho.count("unidade = ?1 and ano = ?2 and numero = ?3 and idempenho <> ?4", unidade, data.getYear(), numero, id);
        if (repetido > 0) throw new IllegalStateException("O empenho " + numero + "/" + data.getYear() + " ja esta cadastrado.");
        boolean emUso = id != null && (AlmoxCompra.count("idempenho = ?1", id) > 0 || AlmoxEmpenhoMov.count("idempenho = ?1", id) > 0);
        if (emUso && (e.valor.compareTo(valor) != 0 || !e.idfornecedor.equals(fornecedor))) {
            throw new IllegalStateException("Empenho ja em uso: o fornecedor nao muda, e o valor muda por reforco ou anulacao.");
        }
        AlmoxAuditoria.Diferencas d = new AlmoxAuditoria.Diferencas().campo("numero", e.numero, numero).campo("valor", e.valor, valor)
                .campo("data", e.dataEmpenho == null ? null : e.dataEmpenho.toString(), data.toString())
                .campo("processo", e.processo, AlmoxService.textoOuNulo(p, "processo"));
        e.unidade = unidade;
        e.numero = numero;
        e.ano = data.getYear();
        e.dataEmpenho = data;
        e.valor = valor;
        e.idfornecedor = fornecedor;
        e.processo = AlmoxService.textoOuNulo(p, "processo");
        e.observacao = AlmoxService.textoOuNulo(p, "observacao");
        if (id == null) {
            e.status = AlmoxRules.EMPENHO_ATIVO;
            e.usuarioRegistro = usuario;
            e.persist();
            auditoria.registrar(unidade, usuario, "cadastrou o empenho " + nome(e) + " de R$ " + valor);
        } else if (!d.vazio()) {
            auditoria.registrar(unidade, usuario, "alterou o empenho " + nome(e) + ": " + d);
        }
        return e;
    }

    /** Reforco aumenta o empenho; anulacao diminui, sem passar do que ainda nao foi recebido. */
    @Transactional
    public AlmoxEmpenhoMov movimentar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxEmpenho e = ativo(unidade, id);
        String tipo = AlmoxRules.normalizar(AlmoxService.texto(p, "tipo"));
        boolean reforco = "REFORCO".equals(tipo);
        if (!reforco && !"ANULACAO".equals(tipo)) throw new IllegalArgumentException("Escolha reforco ou anulacao.");
        BigDecimal valor = dinheiro(p, "valor");
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo.");
        Saldo s = saldo(e);
        if (!reforco && valor.compareTo(s.disponivel()) > 0) {
            throw new IllegalStateException("So da para anular o que esta disponivel (R$ " + s.disponivel().max(BigDecimal.ZERO) + ").");
        }
        AlmoxEmpenhoMov m = new AlmoxEmpenhoMov();
        m.idempenho = id;
        m.tipo = tipo;
        m.valor = reforco ? valor : valor.negate();
        m.motivo = motivo;
        m.usuario = usuario;
        m.persist();
        auditoria.registrar(unidade, usuario, (reforco ? "reforcou o" : "anulou parte do") + " empenho " + nome(e) + " em R$ " + valor + ": " + motivo);
        return m;
    }

    @Transactional
    public AlmoxEmpenho encerrar(String unidade, Long id, Map<String, Object> p, String usuario) {
        AlmoxEmpenho e = ativo(unidade, id);
        String motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (motivo == null) throw new IllegalArgumentException("Informe o motivo.");
        if (AlmoxCompra.count("idempenho = ?1 and status in ?2", id, AlmoxRules.COMPRAS_RECEBIVEIS) > 0) {
            throw new IllegalStateException("Ha pedido de compra em andamento neste empenho.");
        }
        e.status = AlmoxRules.EMPENHO_ENCERRADO;
        auditoria.registrar(unidade, usuario, "encerrou o empenho " + nome(e) + ": " + motivo);
        return e;
    }

    /** Liga o pedido de compra ao empenho (ou desliga, com idempenho vazio). */
    @Transactional
    public Map<String, Object> vincular(String unidade, Long idcompra, Map<String, Object> p, String usuario) {
        AlmoxCompra c = gestao.compraTravada(unidade, idcompra);
        if (!AlmoxRules.compraRecebivel(c.status)) throw new IllegalStateException("Pedido " + c.status.toLowerCase() + " nao muda de empenho.");
        if (c.idempenho != null && AlmoxRecebimento.count("idcompra = ?1 and status = ?2", idcompra, AlmoxRules.REC_DEFINITIVO) > 0) {
            throw new IllegalStateException("Ja houve recebimento por este empenho: o pedido nao pode mudar de empenho.");
        }
        if (AlmoxService.textoOuNulo(p, "idempenho") == null) {
            c.idempenho = null;
            auditoria.registrar(unidade, usuario, "desligou o pedido de compra n " + idcompra + " do empenho");
            return gestao.detalharCompra(c);
        }
        AlmoxEmpenho e = ativo(unidade, AlmoxService.longo(p, "idempenho"));
        if (c.idfornecedor != null && !c.idfornecedor.equals(e.idfornecedor)) {
            throw new IllegalStateException("O empenho " + nome(e) + " e de outro fornecedor.");
        }
        if (e.idempenho.equals(c.idempenho)) return gestao.detalharCompra(c);
        BigDecimal antes = saldo(e).disponivel();
        c.idfornecedor = e.idfornecedor;
        c.idempenho = e.idempenho;
        auditoria.registrar(unidade, usuario, "ligou o pedido de compra n " + idcompra + " ao empenho " + nome(e));
        conferirSaldo(e, antes, p, usuario);
        return gestao.detalharCompra(c);
    }

    /** Avisa se a operacao deixou o empenho sem saldo; com motivo, segue e registra. */
    void conferirSaldo(AlmoxEmpenho e, BigDecimal antes, Map<String, Object> p, String usuario) {
        BigDecimal depois = saldo(e).disponivel();
        if (!AlmoxRules.empenhoPiorou(antes, depois)) return;
        String motivo = AlmoxService.textoOuNulo(p, "motivoEmpenho");
        if (motivo == null) {
            throw new IllegalStateException(SEM_SALDO + "o saldo de " + nome(e) + " nao cobre este pedido. Faltam R$ " + depois.negate() + ".");
        }
        auditoria.registrar(e.unidade, usuario, "seguiu sem saldo no empenho " + nome(e) + " (faltam R$ " + depois.negate() + "): " + motivo);
    }

    /** Empenho travado: dois pedidos ao mesmo tempo nao usam o mesmo saldo. */
    AlmoxEmpenho travado(String unidade, Long id) {
        AlmoxEmpenho e = id == null ? null : AlmoxEmpenho.<AlmoxEmpenho>find("idempenho = ?1 and unidade = ?2", id, unidade)
                .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (e == null) throw new NotFoundException("Empenho nao encontrado nesta unidade.");
        return e;
    }

    private AlmoxEmpenho ativo(String unidade, Long id) {
        AlmoxEmpenho e = travado(unidade, id);
        if (!AlmoxRules.EMPENHO_ATIVO.equals(e.status)) throw new IllegalStateException("O empenho " + nome(e) + " esta encerrado.");
        return e;
    }

    Saldo saldo(AlmoxEmpenho e) {
        return saldos(List.of(e)).get(e.idempenho);
    }

    private Map<Long, Saldo> saldos(List<AlmoxEmpenho> lista) {
        List<Long> ids = lista.stream().map(e -> e.idempenho).toList();
        Map<Long, BigDecimal> movs = somar("select m.idempenho, sum(m.valor) from AlmoxEmpenhoMov m where m.idempenho in :ids group by m.idempenho", ids, null);
        Map<Long, BigDecimal> recebido = somar("select c.idempenho, sum(r.valor) from AlmoxRecebimento r, AlmoxCompra c "
                + "where c.idcompra = r.idcompra and c.idempenho in :ids group by c.idempenho", ids, null);
        Map<Long, BigDecimal> aChegar = somar("select c.idempenho, sum((i.quantidade - coalesce(i.quantidadeRecebida, 0)) * coalesce(i.custoUnitario, 0)) "
                + "from AlmoxCompraItem i, AlmoxCompra c where c.idcompra = i.idcompra and c.idempenho in :ids and c.status in :st group by c.idempenho",
                ids, AlmoxRules.COMPRAS_RECEBIVEIS);
        return lista.stream().collect(Collectors.toMap(e -> e.idempenho, e -> new Saldo(e.valor.add(movs.getOrDefault(e.idempenho, BigDecimal.ZERO)),
                recebido.getOrDefault(e.idempenho, BigDecimal.ZERO), aChegar.getOrDefault(e.idempenho, BigDecimal.ZERO))));
    }

    private static Map<Long, BigDecimal> somar(String hql, List<Long> ids, List<String> status) {
        var q = AlmoxEmpenho.getEntityManager().createQuery(hql, Object[].class).setParameter("ids", ids);
        if (status != null) q.setParameter("st", status);
        Map<Long, BigDecimal> r = new HashMap<>();
        q.getResultList().forEach(l -> r.put((Long) l[0], new BigDecimal(String.valueOf(l[1])).setScale(2, RoundingMode.HALF_UP)));
        return r;
    }

    private static BigDecimal dinheiro(Map<String, Object> p, String campo) {
        return AlmoxService.positivo(AlmoxService.decimal(p, campo), "Valor").setScale(2, RoundingMode.HALF_UP);
    }

    static String nome(AlmoxEmpenho e) {
        return e.numero + "/" + e.ano;
    }
}
