package br.com.iv.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.entity.ConsultorioDespesa;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

/** Contas a pagar do consultório (V292): cadastro, baixa (pagamento) e cancelamento. */
@ApplicationScoped
public class ConsultorioDespesaService {

    public static final String ABERTA = "ABERTA";
    public static final String PAGA = "PAGA";
    public static final String CANCELADA = "CANCELADA";

    /** Lista as despesas da unidade; se status vier preenchido, filtra por ele. */
    public Map<String, Object> listar(String unidade, String status) {
        String u = obrigatorio(unidade);
        List<ConsultorioDespesa> despesas;
        if (texto(status).isEmpty()) {
            despesas = ConsultorioDespesa
                    .<ConsultorioDespesa>find("unidade = ?1 order by dataVencimento", u).list();
        } else {
            despesas = ConsultorioDespesa
                    .<ConsultorioDespesa>find("unidade = ?1 and status = ?2 order by dataVencimento",
                            u, texto(status).toUpperCase()).list();
        }

        LocalDate hoje = LocalDate.now();
        BigDecimal aberto = BigDecimal.ZERO;
        BigDecimal vencido = BigDecimal.ZERO;
        BigDecimal pagoMes = BigDecimal.ZERO;
        for (ConsultorioDespesa d : despesas) {
            BigDecimal v = valor(d.getValor());
            if (ABERTA.equals(d.getStatus())) {
                aberto = aberto.add(v);
                if (d.getDataVencimento() != null && d.getDataVencimento().isBefore(hoje)) {
                    vencido = vencido.add(v);
                }
            } else if (PAGA.equals(d.getStatus()) && d.getDataPagamento() != null
                    && d.getDataPagamento().getYear() == hoje.getYear()
                    && d.getDataPagamento().getMonthValue() == hoje.getMonthValue()) {
                pagoMes = pagoMes.add(v);
            }
        }

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("despesas", despesas);
        resposta.put("totalAberto", aberto);
        resposta.put("totalVencido", vencido);
        resposta.put("pagoNoMes", pagoMes);
        return resposta;
    }

    @Transactional
    public ConsultorioDespesa salvar(ConsultorioDespesa dados, String usuario) {
        String u = obrigatorio(dados == null ? null : dados.getUnidade());
        if (dados.getIdconsultoriodespesa() != null && dados.getIdconsultoriodespesa() > 0) {
            ConsultorioDespesa atual = ConsultorioDespesa.findById(dados.getIdconsultoriodespesa());
            if (atual == null) {
                throw new IllegalArgumentException("Despesa não encontrada");
            }
            exigirMesmaUnidade(atual, u);
            copiar(dados, atual);
            atual.setAtualizadoPor(limitar(usuario, 80));
            atual.setAtualizadoEm(LocalDateTime.now());
            return atual;
        }
        ConsultorioDespesa nova = new ConsultorioDespesa();
        nova.setUnidade(u);
        copiar(dados, nova);
        nova.setStatus(ABERTA);
        nova.setCriadoPor(limitar(usuario, 80));
        nova.setCriadoEm(LocalDateTime.now());
        nova.persist();
        return nova;
    }

    @Transactional
    public ConsultorioDespesa pagar(Integer id, String unidade, LocalDate dataPagamento, String formaPagamento, String usuario) {
        ConsultorioDespesa d = carregar(id, unidade);
        if (CANCELADA.equals(d.getStatus())) {
            throw new IllegalArgumentException("Despesa cancelada não pode ser paga");
        }
        d.setStatus(PAGA);
        d.setDataPagamento(dataPagamento == null ? LocalDate.now() : dataPagamento);
        if (!texto(formaPagamento).isEmpty()) {
            d.setFormaPagamento(texto(formaPagamento).toUpperCase());
        }
        d.setAtualizadoPor(limitar(usuario, 80));
        d.setAtualizadoEm(LocalDateTime.now());
        return d;
    }

    @Transactional
    public ConsultorioDespesa cancelar(Integer id, String unidade, String usuario) {
        ConsultorioDespesa d = carregar(id, unidade);
        if (PAGA.equals(d.getStatus())) {
            throw new IllegalArgumentException("Despesa já paga não pode ser cancelada");
        }
        d.setStatus(CANCELADA);
        d.setAtualizadoPor(limitar(usuario, 80));
        d.setAtualizadoEm(LocalDateTime.now());
        return d;
    }

    private ConsultorioDespesa carregar(Integer id, String unidade) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException("Despesa não informada");
        }
        ConsultorioDespesa d = ConsultorioDespesa.findById(id);
        if (d == null) {
            throw new IllegalArgumentException("Despesa não encontrada");
        }
        exigirMesmaUnidade(d, obrigatorio(unidade));
        return d;
    }

    private void copiar(ConsultorioDespesa de, ConsultorioDespesa para) {
        if (texto(de.getDescricao()).isEmpty()) {
            throw new IllegalArgumentException("Informe a descrição da despesa");
        }
        if (valor(de.getValor()).signum() <= 0) {
            throw new IllegalArgumentException("Informe um valor maior que zero");
        }
        if (de.getDataVencimento() == null) {
            throw new IllegalArgumentException("Informe o vencimento");
        }
        para.setDescricao(limitar(de.getDescricao(), 150));
        para.setCategoria(limitar(texto(de.getCategoria()).toUpperCase(), 20));
        para.setFornecedor(limitar(de.getFornecedor(), 120));
        para.setValor(valor(de.getValor()));
        para.setDataVencimento(de.getDataVencimento());
        para.setFormaPagamento(limitar(texto(de.getFormaPagamento()).toUpperCase(), 20));
        para.setRecorrente(Boolean.TRUE.equals(de.getRecorrente()));
        para.setObservacao(limitar(de.getObservacao(), 300));
    }

    private void exigirMesmaUnidade(ConsultorioDespesa d, String unidade) {
        if (!texto(d.getUnidade()).equalsIgnoreCase(unidade)) {
            throw new IllegalArgumentException("Despesa de outra unidade");
        }
    }

    private String obrigatorio(String unidade) {
        String u = texto(unidade).toUpperCase();
        if (u.isEmpty() || u.equals("-")) {
            throw new IllegalArgumentException("Unidade não informada");
        }
        return u;
    }

    private static BigDecimal valor(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String texto(String v) {
        return v == null ? "" : v.trim();
    }

    private static String limitar(String v, int max) {
        String t = texto(v);
        return t.length() > max ? t.substring(0, max) : t;
    }
}
