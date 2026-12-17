package br.com.iv.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.entity.ConsultorioDespesa;
import br.com.iv.entity.FinanceiroConsultorio;
import br.com.iv.entity.TissOperadora;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Fluxo de caixa projetado do consultório: a receber (cobranças em aberto, do paciente e do
 * convênio) e a pagar (despesas em aberto), distribuídos em vencido / 0-30 / 31-60 / 61-90 / 90+.
 * O vencimento do convênio = data do atendimento + prazo_pagamento_dias da operadora.
 */
@ApplicationScoped
public class ConsultorioFluxoCaixaService {

    private static final int PRAZO_CONVENIO_PADRAO = 30;

    public Map<String, Object> projetar(String unidade) {
        String u = texto(unidade).toUpperCase();
        if (u.isEmpty() || u.equals("-")) {
            throw new IllegalArgumentException("Unidade não informada");
        }
        LocalDate hoje = LocalDate.now();
        Map<String, Integer> prazoConvenio = prazosOperadora();

        Balde aReceber = new Balde();
        List<FinanceiroConsultorio> cobrancas = FinanceiroConsultorio
                .<FinanceiroConsultorio>find("unidade = ?1 and (status is null or status <> 'CANCELADO')", u).list();
        for (FinanceiroConsultorio c : cobrancas) {
            boolean ehConvenio = "CONVENIO".equalsIgnoreCase(texto(c.getTipoCobranca()));
            BigDecimal totalClinica = valor(c.getValorConsulta()).subtract(valor(c.getValorDesconto()));
            BigDecimal jaRecebido = valor(c.getValorRecebido()).add(valor(c.getValorRecebidoConvenio()));
            BigDecimal glosaNaoRecuperada = valor(c.getValorGlosado()).subtract(valor(c.getValorRecuperado()));
            if (glosaNaoRecuperada.signum() < 0) {
                glosaNaoRecuperada = BigDecimal.ZERO;
            }
            BigDecimal aReceberTotal = totalClinica.subtract(jaRecebido).subtract(glosaNaoRecuperada);
            if (aReceberTotal.signum() <= 0) {
                continue;
            }
            BigDecimal pacienteDevido = ehConvenio ? valor(c.getValorCoparticipacao())
                    : valor(c.getValorConsulta()).subtract(valor(c.getValorDesconto()));
            BigDecimal pendentePaciente = pacienteDevido.subtract(valor(c.getValorRecebido()));
            if (pendentePaciente.signum() < 0) {
                pendentePaciente = BigDecimal.ZERO;
            }
            if (pendentePaciente.compareTo(aReceberTotal) > 0) {
                pendentePaciente = aReceberTotal;
            }
            BigDecimal pendenteConvenio = aReceberTotal.subtract(pendentePaciente);

            LocalDate baseAtend = c.getDataAtendimento() == null ? hoje : c.getDataAtendimento();
            if (pendentePaciente.signum() > 0) {
                aReceber.lancar(dias(hoje, baseAtend), pendentePaciente,
                        item(c.getIdfinanceiroconsultorio(), c.getPaciente(), "Paciente",
                                pendentePaciente, baseAtend));
            }
            if (pendenteConvenio.signum() > 0) {
                int prazo = prazoConvenio.getOrDefault(texto(c.getConvenio()).toUpperCase(), PRAZO_CONVENIO_PADRAO);
                LocalDate venc = baseAtend.plusDays(prazo);
                aReceber.lancar(dias(hoje, venc), pendenteConvenio,
                        item(c.getIdfinanceiroconsultorio(), c.getPaciente(),
                                texto(c.getConvenio()).isEmpty() ? "Convênio" : c.getConvenio(),
                                pendenteConvenio, venc));
            }
        }

        Balde aPagar = new Balde();
        List<ConsultorioDespesa> despesas = ConsultorioDespesa
                .<ConsultorioDespesa>find("unidade = ?1 and status = 'ABERTA'", u).list();
        for (ConsultorioDespesa d : despesas) {
            BigDecimal v = valor(d.getValor());
            if (v.signum() <= 0) {
                continue;
            }
            LocalDate venc = d.getDataVencimento() == null ? hoje : d.getDataVencimento();
            aPagar.lancar(dias(hoje, venc), v,
                    item(d.getIdconsultoriodespesa(), d.getDescricao(),
                            texto(d.getFornecedor()).isEmpty() ? texto(d.getCategoria()) : d.getFornecedor(),
                            v, venc));
        }

        BigDecimal saldo = aReceber.total().subtract(aPagar.total());

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("unidade", u);
        resposta.put("hoje", hoje);
        resposta.put("aReceber", aReceber.toMap());
        resposta.put("aPagar", aPagar.toMap());
        resposta.put("saldoProjetado", saldo);
        return resposta;
    }

    private Map<String, Integer> prazosOperadora() {
        Map<String, Integer> mapa = new HashMap<>();
        List<TissOperadora> operadoras = TissOperadora.listAll();
        for (TissOperadora o : operadoras) {
            if (o.getNome() != null && o.getPrazoPagamentoDias() != null) {
                mapa.put(o.getNome().trim().toUpperCase(), o.getPrazoPagamentoDias());
            }
        }
        return mapa;
    }

    private static long dias(LocalDate hoje, LocalDate venc) {
        return ChronoUnit.DAYS.between(hoje, venc);
    }

    private static Map<String, Object> item(Object id, String titulo, String contraparte, BigDecimal valor, LocalDate vencimento) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("titulo", titulo);
        m.put("contraparte", contraparte);
        m.put("valor", valor);
        m.put("vencimento", vencimento);
        return m;
    }

    private static BigDecimal valor(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String texto(String v) {
        return v == null ? "" : v.trim();
    }

    /** Acumula valores por faixa de vencimento e guarda os itens de cada faixa. */
    private static final class Balde {
        private final Map<String, BigDecimal> totais = new LinkedHashMap<>();
        private final Map<String, List<Map<String, Object>>> itens = new LinkedHashMap<>();

        Balde() {
            for (String f : new String[] { "vencido", "d0_30", "d31_60", "d61_90", "d90_mais" }) {
                totais.put(f, BigDecimal.ZERO);
                itens.put(f, new ArrayList<>());
            }
        }

        void lancar(long dias, BigDecimal valor, Map<String, Object> item) {
            String faixa;
            if (dias < 0) {
                faixa = "vencido";
            } else if (dias <= 30) {
                faixa = "d0_30";
            } else if (dias <= 60) {
                faixa = "d31_60";
            } else if (dias <= 90) {
                faixa = "d61_90";
            } else {
                faixa = "d90_mais";
            }
            totais.merge(faixa, valor, BigDecimal::add);
            itens.get(faixa).add(item);
        }

        BigDecimal total() {
            return totais.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("faixas", totais);
            m.put("itens", itens);
            m.put("total", total());
            return m;
        }
    }
}
