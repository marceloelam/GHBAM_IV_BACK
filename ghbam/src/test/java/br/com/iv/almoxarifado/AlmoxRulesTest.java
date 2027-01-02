package br.com.iv.almoxarifado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AlmoxRulesTest {

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @Test
    void custoMedioPonderado() {
        // 10 un a 2,00 + 10 un a 4,00 = 3,00
        assertEquals(0, n("3.0000").compareTo(AlmoxRules.custoMedio(n("10"), n("2"), n("10"), n("4"))));
        // estoque zerado: vale o custo da entrada
        assertEquals(0, n("5.5000").compareTo(AlmoxRules.custoMedio(n("0"), n("2"), n("4"), n("5.5"))));
    }

    @Test
    void pontoDePedido() {
        assertTrue(AlmoxRules.abaixoDoMinimo(n("5"), n("5")));
        assertFalse(AlmoxRules.abaixoDoMinimo(n("6"), n("5")));
        assertFalse(AlmoxRules.abaixoDoMinimo(n("0"), n("0")));
    }

    @Test
    void situacaoDoPedido() {
        assertEquals("ATENDIDA", AlmoxRules.statusAtendimento(List.<BigDecimal[]>of(new BigDecimal[] {n("2"), n("2")})));
        assertEquals("PARCIAL", AlmoxRules.statusAtendimento(List.of(new BigDecimal[] {n("2"), n("1")}, new BigDecimal[] {n("3"), n("0")})));
        assertEquals("RECUSADA", AlmoxRules.statusAtendimento(List.<BigDecimal[]>of(new BigDecimal[] {n("2"), n("0")})));
    }

    @Test
    void curvaAbc() {
        Map<Long, BigDecimal> valores = new LinkedHashMap<>();
        valores.put(1L, n("700"));
        valores.put(2L, n("200"));
        valores.put(3L, n("60"));
        valores.put(4L, n("40"));
        valores.put(5L, n("0"));
        Map<Long, String> abc = AlmoxRules.curvaAbc(valores);
        assertEquals("A", abc.get(1L));
        assertEquals("A", abc.get(2L));
        assertEquals("B", abc.get(3L));
        assertEquals("C", abc.get(4L));
        assertEquals("C", abc.get(5L));
    }

    @Test
    void sugestaoDeCompra() {
        assertEquals(0, n("70").compareTo(AlmoxRules.quantidadeSugerida(n("30"), n("50"), n("100"))));
        assertEquals(0, n("67").compareTo(AlmoxRules.quantidadeSugerida(n("33"), n("50"), null)));
        assertEquals(0, BigDecimal.ZERO.compareTo(AlmoxRules.quantidadeSugerida(n("200"), n("50"), n("100"))));
    }

    @Test
    void compraEmAndamentoContaComoEstoque() {
        // saldo 30, minimo 50: precisa comprar; com 70 ja pedidos, nao compra de novo.
        assertTrue(AlmoxRules.abaixoDoMinimo(AlmoxRules.posicaoEstoque(n("30"), null), n("50")));
        assertFalse(AlmoxRules.abaixoDoMinimo(AlmoxRules.posicaoEstoque(n("30"), n("70")), n("50")));
        // pedido pequeno nao cobre o minimo: compra so a diferenca ate o maximo.
        BigDecimal posicao = AlmoxRules.posicaoEstoque(n("30"), n("10"));
        assertTrue(AlmoxRules.abaixoDoMinimo(posicao, n("50")));
        assertEquals(0, n("60").compareTo(AlmoxRules.quantidadeSugerida(posicao, n("50"), n("100"))));
    }

    @Test
    void venceAntesSaiAntes() {
        LocalDate hoje = LocalDate.of(2027, 1, 1);
        List<AlmoxRules.SaldoLote> lotes = List.of(
                new AlmoxRules.SaldoLote(1L, null, n("10")),
                new AlmoxRules.SaldoLote(2L, LocalDate.of(2027, 6, 1), n("5")),
                new AlmoxRules.SaldoLote(3L, LocalDate.of(2027, 2, 1), n("3")),
                new AlmoxRules.SaldoLote(4L, LocalDate.of(2026, 12, 31), n("7")));
        // 3 do que vence em fevereiro, 1 do que vence em junho; vencido nao sai.
        assertEquals(Map.of(3L, n("3"), 2L, n("1")), AlmoxRules.separarPorValidade(lotes, n("4"), hoje));
        // vencido so entra quando o resto acabou.
        assertEquals(Map.of(3L, n("3"), 2L, n("5"), 1L, n("10"), 4L, n("2")), AlmoxRules.separarPorValidade(lotes, n("20"), hoje));
        assertThrows(IllegalStateException.class, () -> AlmoxRules.separarPorValidade(lotes, n("26"), hoje));
        // vale ate o fim do dia da validade.
        assertFalse(AlmoxRules.vencido(hoje, hoje));
    }

    @Test
    void empenhoETransferencia() {
        assertTrue(AlmoxRules.empenhoPiorou(n("10"), n("-1")));
        assertFalse(AlmoxRules.empenhoPiorou(n("-5"), n("-5")));
        assertFalse(AlmoxRules.empenhoPiorou(n("-5"), n("-1")));
        assertFalse(AlmoxRules.empenhoPiorou(n("10"), n("0")));
        assertTrue(AlmoxRules.mesmoMaterial("L1", "LUVA", "CX", "l1", "LUVA M", "CX"));
        assertTrue(AlmoxRules.mesmoMaterial(null, "LUVA", "CX", "L9", "luva", "CX"));
        assertFalse(AlmoxRules.mesmoMaterial("L1", "LUVA", "CX", "L1", "LUVA", "UN"));
        assertFalse(AlmoxRules.mesmoMaterial(null, "LUVA", "CX", null, "PAPEL", "CX"));
    }

    @Test
    void inventarioECompetencia() {
        assertEquals(0, n("66.7").compareTo(AlmoxRules.acuracia(2, 3)));
        assertEquals(null, AlmoxRules.acuracia(0, 0));
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.tipoInventario("X"));
        assertEquals(LocalDate.of(2027, 2, 1), AlmoxRules.competencia("2027-02"));
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.competencia("2027-13"));
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.competencia(null));
    }

    @Test
    void motivoDaPerdaELote() {
        assertEquals("VENCIDO", AlmoxRules.motivoPerda(" vencido "));
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.motivoPerda(null));
        assertEquals("A12", AlmoxRules.loteLimpo(" a12 "));
        assertEquals(null, AlmoxRules.loteLimpo("  "));
    }

    @Test
    void transicoesDoPatrimonio() {
        assertEquals(null, AlmoxRules.bloqueioBem("EM_USO", "TRANSFERIR"));
        assertEquals(null, AlmoxRules.bloqueioBem("EM_USO", "MANUTENCAO"));
        assertEquals(null, AlmoxRules.bloqueioBem("MANUTENCAO", "RETORNO"));
        assertTrue(AlmoxRules.bloqueioBem("MANUTENCAO", "TRANSFERIR") != null);
        assertTrue(AlmoxRules.bloqueioBem("EM_USO", "RETORNO") != null);
        assertTrue(AlmoxRules.bloqueioBem("BAIXADO", "BAIXA") != null);
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.categoriaBem("NAVE"));
        // Acao inexistente e erro de requisicao mesmo com o bem baixado.
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.bloqueioBem("BAIXADO", "XPTO"));
    }

    @Test
    void cnpj() {
        assertTrue(AlmoxRules.cnpjValido("11.222.333/0001-81"));
        assertFalse(AlmoxRules.cnpjValido("11.222.333/0001-80"));
        assertFalse(AlmoxRules.cnpjValido("11111111111111"));
        assertFalse(AlmoxRules.cnpjValido("123"));
        // Alfanumerico (exemplo da Receita Federal).
        assertTrue(AlmoxRules.cnpjValido("12.ABC.345/01DE-35"));
        assertFalse(AlmoxRules.cnpjValido("12.ABC.345/01DE-36"));
        assertEquals("12ABC34501DE35", AlmoxRules.cnpjLimpo("12.abc.345/01de-35"));
    }

    @Test
    void compraRecebivel() {
        assertTrue(AlmoxRules.compraRecebivel("ENVIADO"));
        assertTrue(AlmoxRules.compraRecebivel("PARCIAL"));
        assertFalse(AlmoxRules.compraRecebivel("RECEBIDO"));
        assertFalse(AlmoxRules.compraRecebivel("ENCERRADO"));
    }

    @Test
    void grupos() {
        assertEquals("CONSUMO", AlmoxRules.grupo(null));
        assertEquals("LIMPEZA", AlmoxRules.grupo(" limpeza "));
        assertThrows(IllegalArgumentException.class, () -> AlmoxRules.grupo("ARMAS"));
    }

    @Test
    void codigoDeBarras() {
        assertEquals("07891234567895", AlmoxRules.codigoBarras(" 7891234567895 "));
        assertEquals("ABC-1", AlmoxRules.codigoBarras("abc-1"));
        assertFalse(AlmoxRules.gtinValido("7891234567890"));
        LocalDate fim = LocalDate.of(2028, 2, 29);
        // Sem separador o lote vai ate o fim; dia 00 e o ultimo do mes.
        assertEquals(new AlmoxRules.Leitura("07891234567895", "L9", fim), AlmoxRules.lerCodigo("01078912345678951728020010L9"));
        assertEquals(new AlmoxRules.Leitura("07891234567895", "L9", fim), AlmoxRules.lerCodigo("]C1010789123456789510l9\u001d17280200"));
        assertEquals(new AlmoxRules.Leitura("07891234567895", "L9", fim), AlmoxRules.lerCodigo("(01)07891234567895(10)L9(17)280200"));
        assertEquals(new AlmoxRules.Leitura("07891234567895", "L9", null), AlmoxRules.lerCodigo("\u001d0107891234567895713123456\u001d10L9"));
        assertEquals(new AlmoxRules.Leitura("07891234567895", null, null), AlmoxRules.lerCodigo("7891234567895"));
        assertEquals(new AlmoxRules.Leitura("ALML12", null, null), AlmoxRules.lerCodigo("alml12"));
    }

    @Test
    void custoDepoisDoEstorno() {
        assertEquals(new BigDecimal("2.0000"), AlmoxRules.custoSemEntrada(new BigDecimal("20"), new BigDecimal("3"), BigDecimal.TEN, new BigDecimal("4")));
        // A conta daria valor negativo: mantem o custo atual.
        assertEquals(BigDecimal.ONE, AlmoxRules.custoSemEntrada(BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("5"), new BigDecimal("9")));
    }

    @Test
    void loteBloqueadoSaiPorUltimo() {
        LocalDate hoje = LocalDate.of(2027, 1, 1);
        var plano = AlmoxRules.separarPorValidade(List.of(
                new AlmoxRules.SaldoLote(1L, LocalDate.of(2027, 2, 1), n("5"), true),
                new AlmoxRules.SaldoLote(2L, LocalDate.of(2026, 2, 1), n("2")),
                new AlmoxRules.SaldoLote(3L, LocalDate.of(2028, 2, 1), n("4"))), n("7"), hoje);
        assertEquals(List.of(3L, 2L, 1L), List.copyOf(plano.keySet()));
        assertEquals(n("1"), plano.get(1L));
    }

    @Test
    void consumoMedioSugereMinimoEDiasDeEstoque() {
        LocalDate hoje = LocalDate.of(2027, 1, 1);
        assertEquals(90, AlmoxRules.diasDeHistorico(LocalDate.of(2025, 1, 1), hoje, 90));
        assertEquals(40, AlmoxRules.diasDeHistorico(hoje.minusDays(40), hoje, 90));
        assertEquals(1, AlmoxRules.diasDeHistorico(hoje, hoje, 90));
        assertEquals(0, AlmoxRules.diasDeHistorico(null, hoje, 90));
        // 100 em 90 dias: 45 dias gastam 50; 46 dias gastam 51,1 e sobe para 52.
        assertEquals(0, n("50").compareTo(AlmoxRules.consumoEm(n("100"), 90, 45)));
        assertEquals(0, n("52").compareTo(AlmoxRules.consumoEm(n("100"), 90, 46)));
        org.junit.jupiter.api.Assertions.assertNull(AlmoxRules.consumoEm(n("100"), 29, 45));
        org.junit.jupiter.api.Assertions.assertNull(AlmoxRules.consumoEm(n("0"), 90, 45));
        assertEquals(9, AlmoxRules.diasDeEstoque(n("10.5"), n("100"), 90));
        org.junit.jupiter.api.Assertions.assertNull(AlmoxRules.diasDeEstoque(n("10"), n("0"), 90));
    }
}
