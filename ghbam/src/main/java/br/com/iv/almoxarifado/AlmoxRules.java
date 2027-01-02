package br.com.iv.almoxarifado;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Regras do almoxarifado sem dependencia de banco, para teste isolado. */
public final class AlmoxRules {

    public static final String REQ_ABERTA = "ABERTA";
    public static final String REQ_ATENDIDA = "ATENDIDA";
    public static final String REQ_PARCIAL = "PARCIAL";
    public static final String REQ_RECUSADA = "RECUSADA";
    public static final String REQ_CANCELADA = "CANCELADA";

    public static final String MOV_ENTRADA = "ENTRADA";
    public static final String MOV_SAIDA = "SAIDA";
    public static final String MOV_AJUSTE = "AJUSTE";
    public static final String MOV_PERDA = "PERDA";
    public static final String MOV_DEVOLUCAO = "DEVOLUCAO";
    public static final String MOV_TRANSF_SAIDA = "TRANSF_SAIDA";
    public static final String MOV_TRANSF_ENTRADA = "TRANSF_ENTRADA";
    public static final String MOV_ESTORNO = "ESTORNO";

    public static final Set<String> MOTIVOS_PERDA = Set.of("VENCIDO", "AVARIA", "QUEBRA", "EXTRAVIO", "OUTRO");

    public record SaldoLote(Long id, LocalDate validade, BigDecimal saldo, boolean bloqueado) {
        public SaldoLote(Long id, LocalDate validade, BigDecimal saldo) {
            this(id, validade, saldo, false);
        }
    }

    /** Sugestao inicial de setores que pedem material; a gestao inclui ou remove depois. */
    public static final List<String> SETORES_COMUNS = List.of(
            "ADMINISTRAÇÃO", "ALMOXARIFADO", "CENTRO CIRÚRGICO", "CME", "DIREÇÃO", "EMERGÊNCIA", "ENFERMARIA",
            "FARMÁCIA", "FATURAMENTO", "HIGIENIZAÇÃO", "LABORATÓRIO", "MANUTENÇÃO", "MATERNIDADE", "NIR",
            "NUTRIÇÃO", "PEDIATRIA", "RAIO X", "RECEPÇÃO", "RH", "ROUPARIA", "TI", "TRIAGEM", "UTI");

    public static final Set<String> GRUPOS = Set.of("CONSUMO", "EXPEDIENTE", "LIMPEZA", "ROUPARIA", "MANUTENCAO", "NUTRICAO", "OUTRO");

    private AlmoxRules() {
    }

    public static String normalizar(String valor) {
        return valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
    }

    public static String grupo(String valor) {
        String g = normalizar(valor);
        if (g.isEmpty()) return "CONSUMO";
        if (!GRUPOS.contains(g)) throw new IllegalArgumentException("Grupo invalido.");
        return g;
    }

    public static String motivoPerda(String valor) {
        String m = normalizar(valor);
        if (!MOTIVOS_PERDA.contains(m)) throw new IllegalArgumentException("Informe o motivo da perda.");
        return m;
    }

    // ---- Inventario ----
    public static final String INV_CONTAGEM = "CONTAGEM";
    public static final String INV_FECHADO = "FECHADO";
    public static final String INV_CANCELADO = "CANCELADO";
    public static final Set<String> TIPOS_INVENTARIO = Set.of("GERAL", "GRUPO", "CLASSE_A");

    public static String tipoInventario(String valor) {
        String t = normalizar(valor);
        if (!TIPOS_INVENTARIO.contains(t)) throw new IllegalArgumentException("Escolha o que sera contado.");
        return t;
    }

    /** Percentual de itens cujo saldo estava certo; null se nada foi contado. */
    public static BigDecimal acuracia(Integer corretos, Integer contados) {
        if (contados == null || contados == 0) return null;
        return BigDecimal.valueOf(corretos == null ? 0 : corretos).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(contados), 1, RoundingMode.HALF_UP);
    }

    public static String loteLimpo(String valor) {
        String l = normalizar(valor);
        if (l.length() > 60) throw new IllegalArgumentException("Numero do lote muito longo.");
        return l.isEmpty() ? null : l;
    }

    public static boolean vencido(LocalDate validade, LocalDate hoje) {
        return validade != null && validade.isBefore(hoje);
    }

    /**
     * De quais lotes tirar a quantidade: primeiro o que vence antes, depois o que nao tem
     * validade e, so se nada disso bastar, o que ja venceu e por fim o bloqueado. Devolve idlote -> quantidade.
     */
    public static Map<Long, BigDecimal> separarPorValidade(List<SaldoLote> lotes, BigDecimal quantidade, LocalDate hoje) {
        List<SaldoLote> ordem = new ArrayList<>(lotes);
        ordem.sort(Comparator.comparing(SaldoLote::bloqueado)
                .thenComparing(l -> vencido(l.validade(), hoje))
                .thenComparing(SaldoLote::validade, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(SaldoLote::id));
        Map<Long, BigDecimal> plano = new LinkedHashMap<>();
        BigDecimal falta = quantidade;
        for (SaldoLote l : ordem) {
            BigDecimal parte = falta.min(l.saldo());
            if (parte.signum() <= 0) continue;
            plano.put(l.id(), parte);
            falta = falta.subtract(parte);
        }
        if (falta.signum() > 0) throw new IllegalStateException("Saldo insuficiente nos lotes.");
        return plano;
    }

    /** "2027-01" vira 1 de janeiro de 2027. */
    public static LocalDate competencia(String valor) {
        try {
            return java.time.YearMonth.parse(valor == null ? "" : valor.trim()).atDay(1);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Mes invalido (use aaaa-MM).");
        }
    }

    /** Custo medio ponderado apos uma entrada. */
    public static BigDecimal custoMedio(BigDecimal saldo, BigDecimal custoAtual, BigDecimal qtdEntrada, BigDecimal custoEntrada) {
        BigDecimal s = saldo == null || saldo.signum() < 0 ? BigDecimal.ZERO : saldo;
        BigDecimal c = custoAtual == null ? BigDecimal.ZERO : custoAtual;
        BigDecimal ce = custoEntrada == null ? c : custoEntrada;
        BigDecimal total = s.add(qtdEntrada);
        if (total.signum() <= 0) return ce.setScale(4, RoundingMode.HALF_UP);
        return s.multiply(c).add(qtdEntrada.multiply(ce)).divide(total, 4, RoundingMode.HALF_UP);
    }

    /** Custo medio sem uma entrada estornada. Se a conta nao fechar (parte ja saiu por outro custo), mantem o atual. */
    public static BigDecimal custoSemEntrada(BigDecimal saldo, BigDecimal custoAtual, BigDecimal quantidade, BigDecimal custoEntrada) {
        BigDecimal resta = saldo.subtract(quantidade);
        if (resta.signum() <= 0 || custoEntrada == null) return custoAtual;
        BigDecimal valor = saldo.multiply(custoAtual).subtract(quantidade.multiply(custoEntrada));
        return valor.signum() < 0 ? custoAtual : valor.divide(resta, 4, RoundingMode.HALF_UP);
    }

    public static boolean abaixoDoMinimo(BigDecimal saldo, BigDecimal minimo) {
        return minimo != null && minimo.signum() > 0 && saldo != null && saldo.compareTo(minimo) <= 0;
    }

    /** O que o setor de compras enxerga: saldo na prateleira mais o que ja foi comprado e ainda vai chegar. */
    public static BigDecimal posicaoEstoque(BigDecimal saldo, BigDecimal emPedido) {
        return (saldo == null ? BigDecimal.ZERO : saldo).add(emPedido == null ? BigDecimal.ZERO : emPedido);
    }

    /** Situacao do pedido depois do atendimento, pelo que foi entregue de cada item. */
    public static String statusAtendimento(List<BigDecimal[]> solicitadoAtendido) {
        boolean tudo = true;
        boolean algum = false;
        for (BigDecimal[] par : solicitadoAtendido) {
            BigDecimal atendido = par[1] == null ? BigDecimal.ZERO : par[1];
            if (atendido.signum() > 0) algum = true;
            if (atendido.compareTo(par[0]) < 0) tudo = false;
        }
        if (tudo && algum) return REQ_ATENDIDA;
        return algum ? REQ_PARCIAL : REQ_RECUSADA;
    }

    // ---- Compras ----
    public static final String COMPRA_ABERTO = "ABERTO";
    public static final String COMPRA_ENVIADO = "ENVIADO";
    public static final String COMPRA_RECEBIDO = "RECEBIDO";
    public static final String COMPRA_PARCIAL = "PARCIAL";
    public static final String COMPRA_CANCELADO = "CANCELADO";
    /** Recebido em parte e encerrado: o restante nao vem mais. */
    public static final String COMPRA_ENCERRADO = "ENCERRADO";

    public static final List<String> COMPRAS_RECEBIVEIS = List.of(COMPRA_ABERTO, COMPRA_ENVIADO, COMPRA_PARCIAL);

    /** Pedido de compra que ainda aceita recebimento. */
    public static boolean compraRecebivel(String status) {
        return status != null && COMPRAS_RECEBIVEIS.contains(status);
    }

    /** CNPJ sem mascara, em maiusculas (numerico ou alfanumerico). */
    public static String cnpjLimpo(String valor) {
        return valor == null ? "" : valor.replaceAll("[^0-9A-Za-z]", "").toUpperCase(Locale.ROOT);
    }

    /**
     * CNPJ com digitos verificadores corretos (aceita mascara). Vale tambem o
     * alfanumerico: letra conta pelo codigo ASCII menos 48; os dois DVs sao numericos.
     */
    public static boolean cnpjValido(String valor) {
        String d = cnpjLimpo(valor);
        if (!d.matches("[0-9A-Z]{12}[0-9]{2}") || d.chars().distinct().count() == 1) return false;
        int[] pesos = {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        for (int tamanho = 12; tamanho <= 13; tamanho++) {
            int soma = 0;
            for (int i = 0; i < tamanho; i++) {
                soma += (d.charAt(i) - '0') * pesos[pesos.length - tamanho + i];
            }
            int resto = soma % 11;
            int dv = resto < 2 ? 0 : 11 - resto;
            if (dv != d.charAt(tamanho) - '0') return false;
        }
        return true;
    }

    /** Quanto comprar para voltar ao maximo (ou ao dobro do minimo, se nao houver maximo). */
    public static BigDecimal quantidadeSugerida(BigDecimal saldo, BigDecimal minimo, BigDecimal maximo) {
        BigDecimal alvo = maximo != null && maximo.signum() > 0 ? maximo
                : (minimo == null ? BigDecimal.ZERO : minimo.multiply(BigDecimal.valueOf(2)));
        BigDecimal falta = alvo.subtract(saldo == null ? BigDecimal.ZERO : saldo);
        return falta.signum() > 0 ? falta : BigDecimal.ZERO;
    }

    // ---- Consumo medio e reposicao ----

    /** Com menos historico que isto a media engana: mostra o consumo, mas nao sugere minimo. */
    public static final int HISTORICO_MINIMO = 30;

    /** Dias considerados na media: a janela toda ou, para item novo, desde a primeira movimentacao. */
    public static int diasDeHistorico(LocalDate primeira, LocalDate hoje, int janela) {
        if (primeira == null) return 0;
        return (int) Math.max(1, Math.min(janela, java.time.temporal.ChronoUnit.DAYS.between(primeira, hoje)));
    }

    /** Quanto se gasta em "cobrir" dias no ritmo do periodo, arredondado para cima; null = sem base para sugerir. */
    public static BigDecimal consumoEm(BigDecimal consumo, int dias, int cobrir) {
        if (consumo == null || consumo.signum() <= 0 || dias < HISTORICO_MINIMO) return null;
        return consumo.multiply(BigDecimal.valueOf(cobrir)).divide(BigDecimal.valueOf(dias), 0, RoundingMode.CEILING);
    }

    /** Para quantos dias a quantidade da, no ritmo do periodo; null = nao ha consumo. */
    public static Integer diasDeEstoque(BigDecimal quantidade, BigDecimal consumo, int dias) {
        if (consumo == null || consumo.signum() <= 0 || dias <= 0) return null;
        return quantidade.max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(dias)).divide(consumo, 0, RoundingMode.FLOOR)
                .min(BigDecimal.valueOf(9999)).intValue();
    }

    // ---- Empenho e recebimento ----
    public static final String EMPENHO_ATIVO = "ATIVO";
    public static final String EMPENHO_ENCERRADO = "ENCERRADO";
    public static final String REC_PROVISORIO = "PROVISORIO";
    public static final String REC_DEFINITIVO = "DEFINITIVO";
    public static final String REC_RECUSADO = "RECUSADO";
    public static final String REC_ESTORNADO = "ESTORNADO";
    public static final String NOTA_ATIVA = "ATIVA";
    public static final String NOTA_RECUSADA = "RECUSADA";
    public static final String NOTA_ESTORNADA = "ESTORNADA";

    /** Seguir sem saldo no empenho exige motivo; quem ja estava negativo e nao piorou nao e perguntado de novo. */
    public static boolean empenhoPiorou(BigDecimal antes, BigDecimal depois) {
        return depois.signum() < 0 && depois.compareTo(antes) < 0;
    }

    // ---- Transferencia entre unidades ----
    public static final String TR_ENVIADA = "ENVIADA";
    public static final String TR_RECEBIDA = "RECEBIDA";
    public static final String TR_DIVERGENTE = "DIVERGENTE";
    public static final String TR_CANCELADA = "CANCELADA";

    /** Mesmo material em outra unidade: mesma medida e mesmo codigo ou mesma descricao. */
    public static boolean mesmoMaterial(String codigoA, String descricaoA, String medidaA, String codigoB, String descricaoB, String medidaB) {
        if (!normalizar(medidaA).equals(normalizar(medidaB))) return false;
        String codigo = normalizar(codigoA);
        return !codigo.isEmpty() && codigo.equals(normalizar(codigoB)) || normalizar(descricaoA).equals(normalizar(descricaoB));
    }

    // ---- Codigo de barras ----

    /** Leitura de um codigo; lote e validade so vem no padrao GS1 (GS1-128 e DataMatrix das embalagens). */
    public record Leitura(String codigo, String lote, LocalDate validade) { }

    /** GTIN (EAN-8, UPC, EAN-13, DUN-14) com digito verificador certo. */
    public static boolean gtinValido(String valor) {
        if (valor == null || !valor.matches("\\d{8}|\\d{12,14}") || valor.matches("0+")) return false;
        int soma = 0;
        for (int i = valor.length() - 2, peso = 3; i >= 0; i--, peso = 4 - peso) soma += (valor.charAt(i) - '0') * peso;
        return (10 - soma % 10) % 10 == valor.charAt(valor.length() - 1) - '0';
    }

    /** Forma unica de guardar: o mesmo produto sai do leitor com 13 ou com 14 digitos. */
    public static String codigoBarras(String valor) {
        String c = normalizar(valor).replaceAll("\\s+", "");
        return gtinValido(c) ? "0".repeat(14 - c.length()) + c : c;
    }

    public static Leitura lerCodigo(String lido) {
        // Alguns leitores mandam antes o tipo do codigo (]C1, ]d2...).
        String t = lido == null ? "" : lido.trim();
        boolean gs1 = t.matches("(?s)\\](C1|d2|Q3|e0).*");
        if (t.matches("(?s)\\][A-Za-z][0-9A-Za-z].*")) t = t.substring(3);
        while (!t.isEmpty() && t.charAt(0) == SEPARADOR) t = t.substring(1);
        if (t.matches("\\(\\d{2,4}\\).*")) return gs1ComParenteses(t);
        boolean parece = t.length() > 16 && t.startsWith("01") && t.substring(2, 16).matches("\\d{14}") && gtinValido(t.substring(2, 16));
        Leitura l = gs1 || parece ? gs1(t) : null;
        return l == null ? new Leitura(codigoBarras(t), null, null) : l;
    }

    private static final char SEPARADOR = '\u001d';

    private static Leitura gs1ComParenteses(String t) {
        StringBuilder corrido = new StringBuilder();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\((\\d{2,4})\\)([^(]*)").matcher(t);
        while (m.find()) corrido.append(m.group(1)).append(m.group(2).trim()).append(SEPARADOR);
        Leitura l = gs1(corrido.toString());
        return l == null ? new Leitura(codigoBarras(t), null, null) : l;
    }

    /** Campos GS1 em sequencia; null se nao houver produto (01). */
    private static Leitura gs1(String t) {
        String produto = null;
        String lote = null;
        LocalDate validade = null;
        int i = 0;
        while (i < t.length()) {
            if (t.charAt(i) == SEPARADOR) {
                i++;
                continue;
            }
            if (i + 2 > t.length()) break;
            String ai = t.substring(i, i + 2);
            int fixo = switch (ai) {
                case "01", "02" -> 14;
                case "11", "12", "13", "15", "16", "17" -> 6;
                case "00" -> 18;
                case "20" -> 2;
                default -> 0;
            };
            int inicio = i + 2;
            if (fixo == 0) {
                // 240, 241, 250, 251 e 710 a 719 (registro do medicamento) tem tres digitos.
                if (ai.equals("24") || ai.equals("25") || ai.equals("71")) inicio = i + 3;
                else if (!List.of("10", "21", "22", "30", "37").contains(ai) && !ai.startsWith("9")) break;
            }
            int fim = fixo > 0 ? inicio + fixo : t.indexOf(SEPARADOR, inicio);
            if (fim < 0) fim = t.length();
            if (inicio > t.length() || fim > t.length()) break;
            String valor = t.substring(inicio, fim);
            switch (ai) {
                case "01" -> produto = valor;
                case "10" -> lote = valor;
                case "17" -> validade = validadeGs1(valor);
                case "15" -> validade = validade == null ? validadeGs1(valor) : validade;
                default -> { }
            }
            i = fim;
        }
        if (produto == null) return null;
        return new Leitura(codigoBarras(produto), lote == null || lote.length() > 60 ? null : loteLimpo(lote), validade);
    }

    /** AAMMDD; dia 00 quer dizer o ultimo dia do mes. */
    private static LocalDate validadeGs1(String v) {
        if (!v.matches("\\d{6}")) return null;
        try {
            java.time.YearMonth mes = java.time.YearMonth.of(2000 + Integer.parseInt(v.substring(0, 2)), Integer.parseInt(v.substring(2, 4)));
            int dia = Integer.parseInt(v.substring(4));
            return dia == 0 ? mes.atEndOfMonth() : mes.atDay(dia);
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    // ---- Patrimonio ----
    public static final String BEM_EM_USO = "EM_USO";
    public static final String BEM_MANUTENCAO = "MANUTENCAO";
    public static final String BEM_BAIXADO = "BAIXADO";
    public static final Set<String> CATEGORIAS_BEM = Set.of(
            "EQUIPAMENTO_MEDICO", "MOBILIARIO", "INFORMATICA", "ELETRODOMESTICO", "VEICULO", "OUTRO");

    public static String categoriaBem(String valor) {
        String c = normalizar(valor);
        if (c.isEmpty()) return "OUTRO";
        if (!CATEGORIAS_BEM.contains(c)) throw new IllegalArgumentException("Categoria de bem invalida.");
        return c;
    }

    /** Motivo que impede a acao no bem, ou null. Baixa e definitiva. */
    public static String bloqueioBem(String status, String acao) {
        String s = normalizar(status);
        String a = normalizar(acao);
        if (!Set.of("TRANSFERIR", "MANUTENCAO", "RETORNO", "BAIXA").contains(a)) throw new IllegalArgumentException("Acao invalida.");
        if (BEM_BAIXADO.equals(s)) return "Bem baixado nao aceita mais movimentacao.";
        return switch (a) {
            case "TRANSFERIR", "MANUTENCAO" -> BEM_EM_USO.equals(s) ? null : "O bem precisa estar em uso.";
            case "RETORNO" -> BEM_MANUTENCAO.equals(s) ? null : "O bem nao esta em manutencao.";
            case "BAIXA" -> null;
            default -> throw new IllegalArgumentException("Acao invalida.");
        };
    }

    /**
     * Curva ABC pelo valor consumido: A ate 80% do valor acumulado, B ate 95%, C o resto.
     * Recebe iditem -> valor e devolve iditem -> classe, do mais caro para o mais barato.
     */
    public static Map<Long, String> curvaAbc(Map<Long, BigDecimal> valorPorItem) {
        List<Map.Entry<Long, BigDecimal>> ordem = new ArrayList<>(valorPorItem.entrySet());
        ordem.sort((a, b) -> b.getValue().compareTo(a.getValue()));
        BigDecimal total = ordem.stream().map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<Long, String> classes = new LinkedHashMap<>();
        BigDecimal acumulado = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal> e : ordem) {
            if (total.signum() <= 0 || e.getValue().signum() <= 0) {
                classes.put(e.getKey(), "C");
                continue;
            }
            // Classe pela fatia acumulada ANTES do item: o item que cruza 80% ainda e A.
            BigDecimal antes = acumulado.multiply(BigDecimal.valueOf(100)).divide(total, 4, RoundingMode.HALF_UP);
            classes.put(e.getKey(), antes.compareTo(BigDecimal.valueOf(80)) < 0 ? "A"
                    : antes.compareTo(BigDecimal.valueOf(95)) < 0 ? "B" : "C");
            acumulado = acumulado.add(e.getValue());
        }
        return classes;
    }
}
