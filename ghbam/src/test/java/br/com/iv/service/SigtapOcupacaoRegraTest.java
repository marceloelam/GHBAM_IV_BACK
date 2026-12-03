package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;

import org.junit.jupiter.api.Test;

import br.com.iv.dto.ValidacaoResultado;
import br.com.iv.entity.Afaturar;
import br.com.iv.enums.ResultadoValidacao;

// Regra CBO x procedimento (rl_procedimento_ocupacao do SIGTAP) no motor do faturamento.
// O SigtapOcupacaoService e substituido por uma lista fixa, como no teste de CID.
class SigtapOcupacaoRegraTest {

    private static final String ACOLHIMENTO = "0301060118";

    private final FaturamentoValidationService service = new FaturamentoValidationService();

    SigtapOcupacaoRegraTest() {
        service.sigtapOcupacaoService = new SigtapOcupacaoService() {
            @Override
            public Set<String> cbosAceitos(String procedimento, String competencia) {
                return SigtapCidService.chave(procedimento).equals("030106011") ? Set.of("223505", "322205") : Set.of();
            }
        };
    }

    private ValidacaoResultado regra(String instrumento, String procedimento, String cbo) {
        Afaturar p = new Afaturar();
        p.setInstrumentoRegistro(instrumento);
        p.setProcedimento(procedimento);
        p.setCbo(cbo);
        return service.validarCboCompativel(p);
    }

    @Test
    void cboForaDaListaEmBpaViraAlerta() {
        ValidacaoResultado r = regra("BPA_I", ACOLHIMENTO, "225125");
        assertEquals("CBO_INCOMPATIVEL", r.codigo());
        assertEquals(ResultadoValidacao.ALERTA, r.resultado());
        assertEquals(ResultadoValidacao.ALERTA, regra("BPA_C", ACOLHIMENTO, "225125").resultado());
    }

    @Test
    void cboAceitoPassaMesmoComMascaraOuDescricao() {
        assertEquals(ResultadoValidacao.SUCESSO, regra("BPA_I", ACOLHIMENTO, "223505").resultado());
        assertEquals(ResultadoValidacao.SUCESSO, regra("BPA_I", ACOLHIMENTO, "2235-05").resultado());
        assertEquals(ResultadoValidacao.SUCESSO, regra("BPA_C", ACOLHIMENTO, "322205 - TECNICO DE ENFERMAGEM").resultado());
    }

    @Test
    void naoCriticaForaDoBpaSemCboOuSemListaNoSigtap() {
        assertEquals(ResultadoValidacao.SUCESSO, regra("AIH", ACOLHIMENTO, "225125").resultado());
        assertEquals(ResultadoValidacao.SUCESSO, regra("BPA_I", ACOLHIMENTO, "").resultado());
        assertEquals(ResultadoValidacao.SUCESSO, regra("BPA_I", "0202010473", "225125").resultado());
    }

    @Test
    void layoutDoArquivoDoDatasus() {
        SigtapOcupacaoService.Linha l = SigtapOcupacaoService.interpretar("0301060118223505202611", "202611");
        assertEquals("0301060118", l.procedimento());
        assertEquals("223505", l.ocupacao());
        assertNull(SigtapOcupacaoService.interpretar("0301060118223505202610", "202611"));
        assertNull(SigtapOcupacaoService.interpretar("0301060118", "202611"));
    }
}
