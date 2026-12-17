package br.com.iv.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.entity.FinanceiroConsultorio;
import br.com.iv.entity.Pacientes;
import br.com.iv.entity.Servidor;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Base do Receita Saúde / IRPF: pagamentos recebidos do PACIENTE no período, com CPF do paciente e
 * CPF/CRM do profissional. Só lê; aponta pendências de cadastro (CPF ausente ou inválido) para
 * a clínica corrigir antes de emitir/exportar.
 */
@ApplicationScoped
public class ConsultorioReceitaSaudeService {

    public Map<String, Object> relatorio(String unidade, LocalDate inicio, LocalDate fim) {
        String u = texto(unidade).toUpperCase();
        if (u.isEmpty() || u.equals("-")) {
            throw new IllegalArgumentException("Unidade não informada");
        }
        if (inicio == null || fim == null || fim.isBefore(inicio)) {
            throw new IllegalArgumentException("Período inválido");
        }

        List<FinanceiroConsultorio> cobrancas = FinanceiroConsultorio.<FinanceiroConsultorio>find(
                "unidade = ?1 and dataAtendimento between ?2 and ?3 and (status is null or status <> 'CANCELADO') "
                        + "and valorRecebido > 0 order by dataAtendimento, idfinanceiroconsultorio",
                u, inicio, fim).list();

        Map<Integer, String> cpfPaciente = new HashMap<>();
        Map<String, String[]> profissionais = new HashMap<>();

        List<Map<String, Object>> linhas = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int semCpfPaciente = 0;
        int semCpfProfissional = 0;

        for (FinanceiroConsultorio c : cobrancas) {
            String cpfPac = cpfPaciente.computeIfAbsent(c.getIdpaciente(), id -> {
                Pacientes p = id > 0 ? Pacientes.findById(id) : null;
                return p == null ? "" : somenteDigitos(p.getCpf());
            });
            String[] prof = profissionais.computeIfAbsent(texto(c.getProfissional()).toUpperCase(), this::dadosProfissional);

            List<String> pendencias = new ArrayList<>();
            if (!cpfValido(cpfPac)) {
                pendencias.add("CPF do paciente ausente ou inválido");
                semCpfPaciente++;
            }
            if (!cpfValido(prof[0])) {
                pendencias.add("CPF do profissional ausente ou inválido");
                semCpfProfissional++;
            }

            BigDecimal valor = c.getValorRecebido() == null ? BigDecimal.ZERO : c.getValorRecebido();
            total = total.add(valor);

            Map<String, Object> l = new LinkedHashMap<>();
            l.put("id", c.getIdfinanceiroconsultorio());
            l.put("data", c.getDataAtendimento());
            l.put("paciente", c.getPaciente());
            l.put("cpfPaciente", cpfPac);
            l.put("profissional", c.getProfissional());
            l.put("cpfProfissional", prof[0]);
            l.put("registroProfissional", prof[1]);
            l.put("procedimento", c.getProcedimento());
            l.put("valor", valor);
            l.put("formaPagamento", c.getFormaPagamento());
            l.put("recibo", c.getReciboNumero());
            l.put("pendencias", pendencias);
            linhas.add(l);
        }

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("inicio", inicio);
        resposta.put("fim", fim);
        resposta.put("linhas", linhas);
        resposta.put("total", total);
        resposta.put("quantidade", linhas.size());
        resposta.put("semCpfPaciente", semCpfPaciente);
        resposta.put("semCpfProfissional", semCpfProfissional);
        return resposta;
    }

    /** Retorna {cpf, registro}; vazio quando o profissional não é achado pelo nome. */
    private String[] dadosProfissional(String nomeMaiusculo) {
        if (nomeMaiusculo.isEmpty()) {
            return new String[] { "", "" };
        }
        Servidor s = Servidor.<Servidor>find("upper(nome) = ?1", nomeMaiusculo).firstResult();
        if (s == null) {
            return new String[] { "", "" };
        }
        return new String[] { somenteDigitos(s.getCpf()), texto(s.getCrm()) };
    }

    static boolean cpfValido(String cpf) {
        if (cpf == null || cpf.length() != 11 || cpf.chars().distinct().count() == 1) {
            return false;
        }
        return digito(cpf, 9) == cpf.charAt(9) - '0' && digito(cpf, 10) == cpf.charAt(10) - '0';
    }

    private static int digito(String cpf, int tamanho) {
        int soma = 0;
        for (int i = 0; i < tamanho; i++) {
            soma += (cpf.charAt(i) - '0') * (tamanho + 1 - i);
        }
        int resto = (soma * 10) % 11;
        return resto == 10 ? 0 : resto;
    }

    private static String somenteDigitos(String v) {
        return v == null ? "" : v.replaceAll("\\D", "");
    }

    private static String texto(String v) {
        return v == null ? "" : v.trim();
    }
}
