package br.com.iv.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import br.com.iv.dto.TissGuiaConsultaDto;
import br.com.iv.entity.FinanceiroConsultorio;
import br.com.iv.entity.ProcedimentoConsultorio;
import br.com.iv.entity.Servidor;
import br.com.iv.entity.TissOperadora;
import br.com.iv.entity.TissPlano;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * Ponte do financeiro do consultório com o TISS: a cobrança de convênio vira uma guia de consulta
 * (mesma rotina da tela TISS), e o lote XML sai pela tela de lotes existente. A guia fica ligada à
 * cobrança (idtissconta) para não duplicar e para o retorno do convênio ter de onde partir.
 */
@ApplicationScoped
public class ConsultorioTissService {

    private static final Pattern REGISTRO = Pattern.compile("^\\s*([A-Za-z]{2,6})?\\D*(\\d+)\\D*([A-Za-z]{2})?\\s*$");

    @Inject
    TissLoteService loteService;

    @Inject
    TissContaService contaService;

    @Inject
    ModoFaturamentoService modoFaturamentoService;

    @Transactional
    public Map<String, Object> gerarGuia(int id, String unidade, String usuario) {
        String u = texto(unidade).toUpperCase();
        FinanceiroConsultorio c = FinanceiroConsultorio.findById(id);
        if (c == null) {
            throw new IllegalArgumentException("Cobrança não encontrada");
        }
        if (!u.equals(texto(c.getUnidade()).toUpperCase())) {
            throw new IllegalArgumentException("Cobrança de outra unidade");
        }
        if (ModoFaturamentoService.SUS.equals(modoFaturamentoService.modoDaUnidade(u))) {
            throw new IllegalArgumentException("A unidade " + u + " é 100% SUS e não fatura convênio");
        }
        if (!"CONVENIO".equalsIgnoreCase(texto(c.getTipoCobranca()))) {
            throw new IllegalArgumentException("Só cobrança de convênio gera guia TISS");
        }
        if ("CANCELADO".equalsIgnoreCase(texto(c.getStatus()))) {
            throw new IllegalArgumentException("Cobrança cancelada não gera guia");
        }
        if (c.getDataAtendimento() == null) {
            throw new IllegalArgumentException("Cobrança sem data de atendimento");
        }

        String convenio = texto(c.getConvenio()).toUpperCase();
        TissOperadora op = TissOperadora.find("unidade = ?1 and upper(nome) = ?2 and ativo = true", u, convenio).firstResult();
        if (op == null) {
            throw new IllegalArgumentException("O convênio \"" + texto(c.getConvenio())
                    + "\" não está cadastrado como operadora TISS desta unidade. Cadastre em Convênios.");
        }

        TissGuiaConsultaDto d = new TissGuiaConsultaDto();
        if (c.getIdtissconta() != null && c.getIdtissconta() > 0) {
            d.setIdtissconta(c.getIdtissconta());
        }
        d.setRegistroans(op.getRegistroans());
        d.setIdpaciente(c.getIdpaciente());
        d.setNomepaciente(c.getPaciente());
        d.setNumerocarteira(c.getNumeroCarteira());
        d.setNumeroGuiaOperadora(c.getGuiaAutorizacao());
        d.setDataConsulta(c.getDataAtendimento().toString());
        d.setValor(devidoConvenio(c));
        d.setObservacao(c.getObservacao());
        d.setIndicacaoAcidente("9");
        d.setTipoConsulta("1");
        d.setRegimeAtendimento(op.getRegimeAtendimentoPadrao());

        String plano = texto(c.getPlano()).toUpperCase();
        if (!plano.isEmpty() && !"TODOS".equals(plano)) {
            TissPlano p = TissPlano.find("idtissoperadora = ?1 and upper(nome) = ?2", op.getIdtissoperadora(), plano).firstResult();
            if (p != null) {
                d.setIdtissplano(p.getIdtissplano());
            }
        }

        if (c.getIdprocedimentoConsultorio() > 0) {
            ProcedimentoConsultorio proc = ProcedimentoConsultorio.findById(c.getIdprocedimentoConsultorio());
            if (proc != null) {
                d.setCodigoProcedimento(proc.getCodigo());
                d.setDescricaoProcedimento(proc.getNome());
            }
        }

        d.setExecutante(c.getProfissional());
        String profissional = texto(c.getProfissional()).toUpperCase();
        if (!profissional.isEmpty()) {
            Servidor s = Servidor.<Servidor>find("upper(nome) = ?1", profissional).firstResult();
            if (s != null) {
                d.setCbo(s.getCbo());
                Matcher m = REGISTRO.matcher(texto(s.getCrm()));
                if (m.matches()) {
                    d.setConselho(m.group(1) == null ? "CRM" : m.group(1).toUpperCase());
                    d.setNumeroConselho(m.group(2));
                    d.setUfConselho(m.group(3) == null ? "" : m.group(3).toUpperCase());
                }
            }
        }

        Map<String, Object> resultado = loteService.salvarGuiaConsulta(u, d, texto(usuario), contaService.cnesDaUnidade(u));
        Object conta = resultado.get("conta");
        if (conta instanceof br.com.iv.entity.TissConta tc) {
            c.setIdtissconta(tc.getIdtissconta());
        }
        Map<String, Object> resposta = new LinkedHashMap<>(resultado);
        resposta.put("idtissconta", c.getIdtissconta());
        return resposta;
    }

    /** O que o convênio deve: valor líquido da consulta menos a coparticipação paga pelo paciente. */
    static BigDecimal devidoConvenio(FinanceiroConsultorio c) {
        BigDecimal liquido = valor(c.getValorConsulta()).subtract(valor(c.getValorDesconto()));
        BigDecimal devido = liquido.subtract(valor(c.getValorCoparticipacao()));
        return devido.signum() < 0 ? BigDecimal.ZERO : devido;
    }

    private static BigDecimal valor(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String texto(String v) {
        return v == null ? "" : v.trim();
    }
}
