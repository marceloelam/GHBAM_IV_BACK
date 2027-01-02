package br.com.iv.hospital;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Leitura validada do corpo JSON: todo campo passa por aqui antes de chegar ao banco. */
public final class Entrada {

    private final Map<String, Object> dados;

    public Entrada(Map<String, Object> dados) {
        this.dados = dados == null ? Map.of() : dados;
    }

    public boolean tem(String campo) {
        Object v = dados.get(campo);
        return v != null && !String.valueOf(v).isBlank();
    }

    public String texto(String campo, String rotulo, int maximo) {
        if (!tem(campo)) return null;
        String v = String.valueOf(dados.get(campo)).trim();
        if (v.length() > maximo) throw HospErro.invalido(rotulo + ": no máximo " + maximo + " caracteres.");
        return v;
    }

    public String exigido(String campo, String rotulo, int maximo) {
        String v = texto(campo, rotulo, maximo);
        if (v == null) throw HospErro.invalido("Informe: " + rotulo + ".");
        return v;
    }

    /** Motivo ou justificativa: exige um texto que diga alguma coisa. */
    public String motivo(String campo, String rotulo, int maximo) {
        String v = exigido(campo, rotulo, maximo);
        if (v.length() < 5) throw HospErro.invalido(rotulo + ": explique com pelo menos 5 caracteres.");
        return v;
    }

    public String opcao(String campo, String rotulo, Collection<String> opcoes) {
        String v = opcaoLivre(campo, rotulo, opcoes);
        if (v == null) throw HospErro.invalido("Escolha: " + rotulo + ".");
        return v;
    }

    public String opcaoLivre(String campo, String rotulo, Collection<String> opcoes) {
        String v = texto(campo, rotulo, 60);
        if (v == null) return null;
        if (!opcoes.contains(v)) throw HospErro.invalido(rotulo + ": opção inválida.");
        return v;
    }

    public BigDecimal numero(String campo, String rotulo, String minimo, String maximo) {
        if (!tem(campo)) return null;
        BigDecimal v;
        try {
            v = new BigDecimal(String.valueOf(dados.get(campo)).trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw HospErro.invalido(rotulo + ": informe um número.");
        }
        if (v.compareTo(new BigDecimal(minimo)) < 0 || v.compareTo(new BigDecimal(maximo)) > 0) {
            throw HospErro.invalido(rotulo + ": valor fora do possível (" + minimo + " a " + maximo + ").");
        }
        return v;
    }

    public BigDecimal numeroExigido(String campo, String rotulo, String minimo, String maximo) {
        BigDecimal v = numero(campo, rotulo, minimo, maximo);
        if (v == null) throw HospErro.invalido("Informe: " + rotulo + ".");
        return v;
    }

    public Integer inteiro(String campo, String rotulo, int minimo, int maximo) {
        BigDecimal v = numero(campo, rotulo, String.valueOf(minimo), String.valueOf(maximo));
        if (v == null) return null;
        try {
            return v.intValueExact();
        } catch (ArithmeticException e) {
            throw HospErro.invalido(rotulo + ": informe um número inteiro.");
        }
    }

    public int inteiroExigido(String campo, String rotulo, int minimo, int maximo) {
        Integer v = inteiro(campo, rotulo, minimo, maximo);
        if (v == null) throw HospErro.invalido("Informe: " + rotulo + ".");
        return v;
    }

    public long id(String campo, String rotulo) {
        return inteiroExigido(campo, rotulo, 1, Integer.MAX_VALUE);
    }

    public boolean logico(String campo) {
        return tem(campo) && Boolean.parseBoolean(String.valueOf(dados.get(campo)));
    }

    /** Sim, nao ou nao informado. */
    public Boolean logicoLivre(String campo) {
        return tem(campo) ? Boolean.valueOf(String.valueOf(dados.get(campo))) : null;
    }

    public LocalDate data(String campo, String rotulo) {
        String v = texto(campo, rotulo, 30);
        if (v == null) return null;
        try {
            return LocalDate.parse(v.length() > 10 ? v.substring(0, 10) : v);
        } catch (DateTimeParseException e) {
            throw HospErro.invalido(rotulo + ": data inválida.");
        }
    }

    public LocalDateTime dataHora(String campo, String rotulo) {
        String v = texto(campo, rotulo, 30);
        if (v == null) return null;
        try {
            return LocalDateTime.parse(v.replace(' ', 'T')).withNano(0);
        } catch (DateTimeParseException e) {
            throw HospErro.invalido(rotulo + ": data e hora inválidas.");
        }
    }

    /** Hora em que o fato aconteceu: agora, se nao informada, e nunca no futuro. */
    public LocalDateTime momento(String campo, String rotulo) {
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        LocalDateTime v = dataHora(campo, rotulo);
        if (v == null) return agora;
        if (v.isAfter(agora.plusMinutes(5))) throw HospErro.invalido(rotulo + ": não pode ser no futuro.");
        return v;
    }

    @SuppressWarnings("unchecked")
    public List<Entrada> lista(String campo) {
        List<Entrada> saida = new ArrayList<>();
        if (dados.get(campo) instanceof List<?> itens) {
            for (Object i : itens) {
                if (i instanceof Map<?, ?> m) saida.add(new Entrada((Map<String, Object>) m));
            }
        }
        return saida;
    }

    public List<String> textos(String campo) {
        List<String> saida = new ArrayList<>();
        if (dados.get(campo) instanceof List<?> itens) itens.forEach(i -> saida.add(String.valueOf(i)));
        return saida;
    }

    /**
     * Avisar sem travar: havendo alerta, so segue com justificativa escrita.
     * Devolve o texto a gravar ("alertas | justificativa") ou null quando nao ha alerta.
     */
    public String assumir(List<String> avisos) {
        if (avisos.isEmpty()) return null;
        String j = texto("justificativa", "Justificativa", 1000);
        if (j == null || j.length() < 10) throw HospErro.avisos(avisos);
        return String.join(" ", avisos) + " | Justificativa: " + j;
    }
}
