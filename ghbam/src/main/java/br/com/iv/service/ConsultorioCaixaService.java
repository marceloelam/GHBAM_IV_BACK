package br.com.iv.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import br.com.iv.entity.ConsultorioCaixa;
import br.com.iv.entity.ConsultorioCaixaMov;
import br.com.iv.entity.FinanceiroConsultorio;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

/**
 * Caixa do dia do consultório. Os recebimentos de paciente entram sozinhos (a partir da cobrança);
 * a pessoa só abre o caixa, lança sangria/suprimento e confere o dinheiro no fechamento.
 */
@ApplicationScoped
public class ConsultorioCaixaService {

    public static final String RECEBIMENTO = "RECEBIMENTO";
    public static final String ESTORNO = "ESTORNO";
    public static final String SANGRIA = "SANGRIA";
    public static final String SUPRIMENTO = "SUPRIMENTO";

    /** Grava a diferença do valor recebido do paciente como movimento do caixa de hoje. */
    @Transactional
    public void registrarRecebimento(FinanceiroConsultorio financeiro, BigDecimal anterior, String usuario) {
        if (financeiro == null) {
            return;
        }
        BigDecimal atual = valor(financeiro.getValorRecebido());
        BigDecimal delta = atual.subtract(valor(anterior));
        if (delta.signum() == 0) {
            return;
        }
        ConsultorioCaixaMov mov = new ConsultorioCaixaMov();
        mov.setUnidade(texto(financeiro.getUnidade()).toUpperCase());
        mov.setData(LocalDate.now());
        mov.setIdfinanceiroConsultorio(financeiro.getIdfinanceiroconsultorio());
        mov.setPaciente(limitar(financeiro.getPaciente(), 100));
        mov.setTipo(delta.signum() > 0 ? RECEBIMENTO : ESTORNO);
        mov.setFormaPagamento(texto(financeiro.getFormaPagamento()).isEmpty() ? "NAO_INFORMADO" : financeiro.getFormaPagamento());
        mov.setValor(delta.abs());
        mov.setUsuario(limitar(texto(usuario).isEmpty() ? "-" : usuario, 80));
        mov.setCriadoEm(LocalDateTime.now());
        mov.persist();
    }

    public Map<String, Object> resumo(String unidade, LocalDate data) {
        String u = texto(unidade).toUpperCase();
        Optional<ConsultorioCaixa> caixa = buscarCaixa(u, data);
        List<ConsultorioCaixaMov> movimentos = ConsultorioCaixaMov
                .<ConsultorioCaixaMov>find("unidade = ?1 and data = ?2 order by criadoEm", u, data).list();

        Map<String, BigDecimal> porForma = new LinkedHashMap<>();
        BigDecimal sangria = BigDecimal.ZERO;
        BigDecimal suprimento = BigDecimal.ZERO;
        for (ConsultorioCaixaMov mov : movimentos) {
            BigDecimal v = valor(mov.getValor());
            switch (texto(mov.getTipo())) {
                case RECEBIMENTO -> porForma.merge(texto(mov.getFormaPagamento()), v, BigDecimal::add);
                case ESTORNO -> porForma.merge(texto(mov.getFormaPagamento()), v.negate(), BigDecimal::add);
                case SANGRIA -> sangria = sangria.add(v);
                case SUPRIMENTO -> suprimento = suprimento.add(v);
                default -> { }
            }
        }
        BigDecimal totalRecebido = porForma.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal troco = caixa.map(c -> valor(c.getTrocoInicial())).orElse(BigDecimal.ZERO);
        BigDecimal dinheiroEsperado = troco.add(porForma.getOrDefault("DINHEIRO", BigDecimal.ZERO))
                .add(suprimento).subtract(sangria);

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("data", data);
        resposta.put("caixa", caixa.orElse(null));
        resposta.put("movimentos", movimentos);
        resposta.put("porForma", porForma);
        resposta.put("totalRecebido", totalRecebido);
        resposta.put("sangria", sangria);
        resposta.put("suprimento", suprimento);
        resposta.put("dinheiroEsperado", dinheiroEsperado);
        return resposta;
    }

    @Transactional
    public Map<String, Object> abrir(String unidade, BigDecimal trocoInicial, String usuario) {
        String u = obrigatorio(unidade);
        LocalDate hoje = LocalDate.now();
        if (buscarCaixa(u, hoje).isPresent()) {
            throw new IllegalArgumentException("O caixa de hoje ja foi aberto");
        }
        if (valor(trocoInicial).signum() < 0) {
            throw new IllegalArgumentException("Troco inicial nao pode ser negativo");
        }
        ConsultorioCaixa caixa = new ConsultorioCaixa();
        caixa.setUnidade(u);
        caixa.setData(hoje);
        caixa.setStatus("ABERTO");
        caixa.setTrocoInicial(valor(trocoInicial));
        caixa.setAbertoPor(limitar(usuario, 80));
        caixa.setAbertoEm(LocalDateTime.now());
        caixa.persist();
        return resumo(u, hoje);
    }

    @Transactional
    public Map<String, Object> lancar(String unidade, String tipo, BigDecimal valor, String observacao, String usuario) {
        String u = obrigatorio(unidade);
        String t = texto(tipo).toUpperCase();
        if (!t.equals(SANGRIA) && !t.equals(SUPRIMENTO)) {
            throw new IllegalArgumentException("Lancamento manual so pode ser sangria ou suprimento");
        }
        if (valor(valor).signum() <= 0) {
            throw new IllegalArgumentException("Informe um valor maior que zero");
        }
        LocalDate hoje = LocalDate.now();
        ConsultorioCaixa caixa = buscarCaixa(u, hoje)
                .orElseThrow(() -> new IllegalArgumentException("Abra o caixa de hoje antes de lancar"));
        if (!"ABERTO".equals(caixa.getStatus())) {
            throw new IllegalArgumentException("O caixa de hoje ja foi fechado");
        }
        if (texto(observacao).isEmpty()) {
            throw new IllegalArgumentException("Informe o motivo do lancamento");
        }
        ConsultorioCaixaMov mov = new ConsultorioCaixaMov();
        mov.setUnidade(u);
        mov.setData(hoje);
        mov.setIdfinanceiroConsultorio(0);
        mov.setTipo(t);
        mov.setFormaPagamento("DINHEIRO");
        mov.setValor(valor(valor));
        mov.setObservacao(limitar(observacao, 200));
        mov.setUsuario(limitar(usuario, 80));
        mov.setCriadoEm(LocalDateTime.now());
        mov.persist();
        return resumo(u, hoje);
    }

    @Transactional
    public Map<String, Object> fechar(String unidade, LocalDate data, BigDecimal dinheiroContado, String observacao, String usuario) {
        String u = obrigatorio(unidade);
        LocalDate dia = data == null ? LocalDate.now() : data;
        ConsultorioCaixa caixa = buscarCaixa(u, dia)
                .orElseThrow(() -> new IllegalArgumentException("Nao ha caixa aberto nesta data"));
        if (!"ABERTO".equals(caixa.getStatus())) {
            throw new IllegalArgumentException("Este caixa ja foi fechado");
        }
        if (dinheiroContado == null || dinheiroContado.signum() < 0) {
            throw new IllegalArgumentException("Informe o dinheiro contado na gaveta");
        }
        Map<String, Object> resumo = resumo(u, dia);
        BigDecimal esperado = (BigDecimal) resumo.get("dinheiroEsperado");
        BigDecimal diferenca = dinheiroContado.subtract(esperado);
        if (diferenca.signum() != 0 && texto(observacao).isEmpty()) {
            throw new IllegalArgumentException("Ha diferenca no caixa: explique na observacao");
        }
        caixa.setStatus("FECHADO");
        caixa.setTotalSistema((BigDecimal) resumo.get("totalRecebido"));
        caixa.setDinheiroEsperado(esperado);
        caixa.setDinheiroContado(dinheiroContado);
        caixa.setDiferenca(diferenca);
        caixa.setObservacao(limitar(observacao, 500));
        caixa.setFechadoPor(limitar(usuario, 80));
        caixa.setFechadoEm(LocalDateTime.now());
        return resumo(u, dia);
    }

    private Optional<ConsultorioCaixa> buscarCaixa(String unidade, LocalDate data) {
        return ConsultorioCaixa.<ConsultorioCaixa>find("unidade = ?1 and data = ?2", unidade, data).firstResultOptional();
    }

    private String obrigatorio(String unidade) {
        String u = texto(unidade).toUpperCase();
        if (u.isEmpty() || u.equals("-")) {
            throw new IllegalArgumentException("Unidade nao informada");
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
