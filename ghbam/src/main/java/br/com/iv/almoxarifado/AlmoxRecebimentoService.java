package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Recebimento da compra (pode vir em varias entregas). Provisorio: o material chegou e espera a
 * conferencia, fora do estoque. Definitivo: o que foi aceito entra no estoque. O recebimento
 * direto faz os dois passos de uma vez.
 */
@ApplicationScoped
public class AlmoxRecebimentoService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxGestaoService gestao;

    @Inject
    AlmoxEmpenhoService empenhos;

    @Inject
    AlmoxAuditoria auditoria;

    @Transactional
    public Map<String, Object> receber(String unidade, Long idcompra, Map<String, Object> p, String usuario) {
        boolean provisorio = "true".equalsIgnoreCase(AlmoxService.texto(p, "provisorio"));
        AlmoxCompra c = gestao.compraTravada(unidade, idcompra);
        if (!AlmoxRules.compraRecebivel(c.status)) {
            throw new IllegalStateException("Pedido " + c.status.toLowerCase() + " nao pode ser recebido.");
        }
        Map<Long, List<Map<String, Object>>> linhas = entregas(p);
        List<AlmoxCompraItem> itensCompra = gestao.itensDaCompra(idcompra);
        AlmoxEmpenho empenho = c.idempenho == null ? null : empenhos.travado(unidade, c.idempenho);
        BigDecimal antes = empenho == null ? null : empenhos.saldo(empenho).disponivel();
        Map<Long, AlmoxItem> cadastro = almox.travarItens(unidade, itensCompra.stream().map(i -> i.iditem).toList());
        Map<Long, BigDecimal> faltas = faltas(idcompra, itensCompra);

        String nf = AlmoxService.textoOuNulo(p, "notaFiscal");
        if (nf != null && nf.length() > 60) throw new IllegalArgumentException("Nota fiscal muito longa.");
        AlmoxRecebimento rec = new AlmoxRecebimento();
        rec.unidade = unidade;
        rec.idcompra = idcompra;
        rec.status = AlmoxRules.REC_PROVISORIO;
        rec.notaFiscal = nf;
        rec.dataProvisorio = LocalDateTime.now();
        rec.usuarioProvisorio = usuario;
        rec.persist();
        AlmoxAuditoria.Diferencas precos = new AlmoxAuditoria.Diferencas();
        List<AlmoxRecebimentoItem> entregues = new ArrayList<>();
        for (AlmoxCompraItem ci : itensCompra) for (Map<String, Object> l : linhas.getOrDefault(ci.idcompraitem, List.of())) {
            BigDecimal q = AlmoxService.naoNegativo(AlmoxService.decimal(l, "quantidadeRecebida"), "Quantidade recebida");
            if (q.signum() == 0) continue;
            String nome = cadastro.get(ci.iditem).descricao;
            BigDecimal falta = faltas.get(ci.idcompraitem);
            if (q.compareTo(falta) > 0) {
                throw new IllegalArgumentException("Recebimento acima do pedido: faltavam " + numero(falta) + " de " + nome + ".");
            }
            faltas.put(ci.idcompraitem, falta.subtract(q));
            // Preco da nota so vale para o que chegou nesta entrega.
            BigDecimal custo = AlmoxService.decimal(l, "custoUnitario");
            if (custo != null) {
                AlmoxService.naoNegativo(custo, "Preco");
                precos.campo("preco de " + nome, ci.custoUnitario, custo);
                ci.custoUnitario = custo;
            }
            AlmoxRecebimentoItem ri = new AlmoxRecebimentoItem();
            ri.idrecebimento = rec.idrecebimento;
            ri.idcompraitem = ci.idcompraitem;
            ri.quantidade = q;
            ri.custoUnitario = ci.custoUnitario;
            ri.lote = AlmoxRules.loteLimpo(AlmoxService.texto(l, "lote"));
            ri.validade = AlmoxService.data(l, "validade");
            ri.persist();
            entregues.add(ri);
        }
        if (entregues.isEmpty()) throw new IllegalArgumentException("Informe a quantidade recebida de ao menos um item.");
        // A coluna do pedido guarda ate 60 caracteres; cada entrega tem a nota dela no recebimento.
        if (nf != null && c.notaFiscal == null) c.notaFiscal = nf;
        else if (nf != null && !c.notaFiscal.contains(nf) && c.notaFiscal.length() + nf.length() + 2 <= 60) c.notaFiscal = c.notaFiscal + "; " + nf;

        String detalhe = (nf == null ? "" : ", nota fiscal " + nf) + (precos.vazio() ? "" : "; " + precos);
        if (provisorio) {
            auditoria.registrar(unidade, usuario, "recebeu provisoriamente material do pedido de compra n " + idcompra + " (aguarda conferencia)" + detalhe);
        } else {
            entregues.forEach(ri -> ri.quantidadeAceita = ri.quantidade);
            efetivar(c, rec, entregues, itensCompra, usuario);
            auditoria.registrar(unidade, usuario, "recebeu o pedido de compra n " + idcompra + " (" + c.status.toLowerCase() + ")" + detalhe);
        }
        if (empenho != null) empenhos.conferirSaldo(empenho, antes, p, usuario);
        return gestao.detalharCompra(c);
    }

    /** Conferencia do que chegou: o aceito entra no estoque; o recusado continua pendente no pedido. */
    @Transactional
    public Map<String, Object> conferir(String unidade, Long id, Map<String, Object> p, String usuario) {
        Long idcompra = id == null ? null : AlmoxRecebimento.getEntityManager()
                .createQuery("select r.idcompra from AlmoxRecebimento r where r.idrecebimento = :id and r.unidade = :un", Long.class)
                .setParameter("id", id).setParameter("un", unidade).getResultStream().findFirst().orElse(null);
        if (idcompra == null) throw new NotFoundException("Recebimento nao encontrado nesta unidade.");
        // Trava a compra antes de ler o recebimento: dois aceites ao mesmo tempo nao entram duas vezes.
        AlmoxCompra c = gestao.compraTravada(unidade, idcompra);
        AlmoxRecebimento rec = AlmoxRecebimento.findById(id);
        if (!AlmoxRules.REC_PROVISORIO.equals(rec.status)) throw new IllegalStateException("Esse recebimento ja foi conferido.");
        Map<Long, Map<String, Object>> linhas = linhas(p, "idrecebimentoitem");
        List<AlmoxRecebimentoItem> entregues = AlmoxRecebimentoItem.<AlmoxRecebimentoItem>find("idrecebimento = ?1 order by idrecebimentoitem", id).list();
        List<AlmoxCompraItem> itensCompra = gestao.itensDaCompra(idcompra);
        almox.travarItens(unidade, itensCompra.stream().map(i -> i.iditem).toList());
        boolean recusou = false;
        for (AlmoxRecebimentoItem ri : entregues) {
            Map<String, Object> l = linhas.get(ri.idrecebimentoitem);
            BigDecimal aceita = l == null ? null : AlmoxService.decimal(l, "quantidadeAceita");
            if (aceita == null) throw new IllegalArgumentException("Informe a quantidade aceita de cada item (zero se recusou tudo).");
            AlmoxService.naoNegativo(aceita, "Quantidade aceita");
            if (aceita.compareTo(ri.quantidade) > 0) throw new IllegalArgumentException("Quantidade aceita maior que a entregue.");
            ri.quantidadeAceita = aceita;
            if (aceita.compareTo(ri.quantidade) < 0) recusou = true;
            if (l.containsKey("lote")) ri.lote = AlmoxRules.loteLimpo(AlmoxService.texto(l, "lote"));
            if (l.containsKey("validade")) ri.validade = AlmoxService.data(l, "validade");
        }
        rec.motivo = AlmoxService.textoOuNulo(p, "motivo");
        if (recusou && rec.motivo == null) throw new IllegalArgumentException("Informe por que parte do material foi recusada.");
        rec.comissao = AlmoxService.textoOuNulo(p, "comissao");
        efetivar(c, rec, entregues, itensCompra, usuario);
        auditoria.registrar(unidade, usuario, (AlmoxRules.REC_RECUSADO.equals(rec.status) ? "recusou o material" : "recebeu definitivamente o material")
                + " do pedido de compra n " + idcompra + (rec.notaFiscal == null ? "" : ", nota fiscal " + rec.notaFiscal)
                + (recusou ? ". Recusa: " + rec.motivo : ""));
        return gestao.detalharCompra(c);
    }

    private void efetivar(AlmoxCompra c, AlmoxRecebimento rec, List<AlmoxRecebimentoItem> entregues, List<AlmoxCompraItem> itensCompra, String usuario) {
        Map<Long, AlmoxCompraItem> porId = itensCompra.stream().collect(Collectors.toMap(i -> i.idcompraitem, Function.identity()));
        String fornecedor = c.idfornecedor == null ? null
                : AlmoxFornecedor.<AlmoxFornecedor>findByIdOptional(c.idfornecedor).map(f -> f.nome).orElse(null);
        BigDecimal valor = BigDecimal.ZERO;
        boolean aceitou = false;
        for (AlmoxRecebimentoItem ri : entregues) {
            if (ri.quantidadeAceita.signum() == 0) continue;
            aceitou = true;
            AlmoxCompraItem ci = porId.get(ri.idcompraitem);
            ci.quantidadeRecebida = zero(ci.quantidadeRecebida).add(ri.quantidadeAceita);
            valor = valor.add(ri.quantidadeAceita.multiply(zero(ri.custoUnitario)));
            Map<String, Object> entrada = new HashMap<>();
            entrada.put("iditem", ci.iditem);
            entrada.put("quantidade", ri.quantidadeAceita);
            entrada.put("custoUnitario", ri.custoUnitario);
            entrada.put("documento", rec.notaFiscal == null ? "PEDIDO DE COMPRA " + c.idcompra : rec.notaFiscal);
            entrada.put("fornecedor", fornecedor);
            entrada.put("lote", ri.lote);
            entrada.put("validade", ri.validade);
            almox.entrada(c.unidade, entrada, ri.idrecebimentoitem, usuario);
        }
        rec.valor = valor.setScale(2, RoundingMode.HALF_UP);
        rec.status = aceitou ? AlmoxRules.REC_DEFINITIVO : AlmoxRules.REC_RECUSADO;
        rec.dataDefinitivo = LocalDateTime.now();
        rec.usuarioDefinitivo = usuario;
        if (!aceitou) {
            AlmoxNota.liberar(rec.idrecebimento, AlmoxRules.NOTA_RECUSADA);
            return;
        }
        c.status = AlmoxRules.REQ_ATENDIDA.equals(AlmoxRules.statusAtendimento(itensCompra.stream()
                .map(i -> new BigDecimal[] {i.quantidade, i.quantidadeRecebida}).toList())) ? AlmoxRules.COMPRA_RECEBIDO : AlmoxRules.COMPRA_PARCIAL;
        c.dataRecebimento = rec.dataDefinitivo;
        c.usuarioRecebimento = usuario;
    }

    /** idcompraitem -> quanto o pedido ainda espera (fora o que esta em conferencia). */
    Map<Long, BigDecimal> faltas(Long idcompra, List<AlmoxCompraItem> itensCompra) {
        List<AlmoxRecebimento> abertos = AlmoxRecebimento.<AlmoxRecebimento>find("idcompra = ?1 and status = ?2", idcompra, AlmoxRules.REC_PROVISORIO).list();
        Map<Long, BigDecimal> emConferencia = emConferencia(abertos, abertos.isEmpty() ? List.of()
                : AlmoxRecebimentoItem.<AlmoxRecebimentoItem>find("idrecebimento in ?1", abertos.stream().map(r -> r.idrecebimento).toList()).list());
        Map<Long, BigDecimal> r = new HashMap<>();
        itensCompra.forEach(i -> r.put(i.idcompraitem, i.quantidade.subtract(zero(i.quantidadeRecebida)).subtract(emConferencia.getOrDefault(i.idcompraitem, BigDecimal.ZERO))));
        return r;
    }

    /** O mesmo item do pedido pode chegar em varios lotes, cada um numa linha. */
    private static Map<Long, List<Map<String, Object>>> entregas(Map<String, Object> p) {
        Map<Long, List<Map<String, Object>>> r = new HashMap<>();
        if (p != null && p.get("itens") instanceof List<?> lista) {
            for (Object o : lista) {
                if (!(o instanceof Map<?, ?> m)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> l = (Map<String, Object>) m;
                r.computeIfAbsent(AlmoxService.longo(l, "idcompraitem"), k -> new ArrayList<>()).add(l);
            }
        }
        return r;
    }

    /** idcompraitem -> quantidade entregue que ainda espera conferencia. */
    static Map<Long, BigDecimal> emConferencia(List<AlmoxRecebimento> recebimentos, List<AlmoxRecebimentoItem> itens) {
        Set<Long> provisorios = recebimentos.stream().filter(r -> AlmoxRules.REC_PROVISORIO.equals(r.status)).map(r -> r.idrecebimento).collect(Collectors.toSet());
        Map<Long, BigDecimal> r = new HashMap<>();
        itens.stream().filter(i -> provisorios.contains(i.idrecebimento)).forEach(i -> r.merge(i.idcompraitem, i.quantidade, BigDecimal::add));
        return r;
    }

    static Map<Long, Map<String, Object>> linhas(Map<String, Object> p, String chave) {
        Map<Long, Map<String, Object>> r = new HashMap<>();
        if (p != null && p.get("itens") instanceof List<?> lista) {
            for (Object o : lista) {
                if (!(o instanceof Map<?, ?> m)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> l = (Map<String, Object>) m;
                r.put(AlmoxService.longo(l, chave), l);
            }
        }
        return r;
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String numero(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
