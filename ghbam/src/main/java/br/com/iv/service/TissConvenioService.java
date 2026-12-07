package br.com.iv.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import br.com.iv.entity.PacienteConvenio;
import br.com.iv.entity.TissOperadora;
import br.com.iv.entity.TissOperadoraProfissional;
import br.com.iv.entity.TissPlano;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

/**
 * Cadastro do convenio alem da operadora (V282): planos, profissionais credenciados e a
 * carteirinha do paciente. Planos e credenciados pertencem a uma operadora da unidade da
 * sessao (conferida aqui); a carteirinha e do paciente e vale em qualquer unidade.
 */
@ApplicationScoped
public class TissConvenioService {

    /** A operadora tem de ser da unidade da sessao. */
    public TissOperadora operadoraDaUnidade(String unidade, Integer idtissoperadora) {
        TissOperadora op = idtissoperadora == null ? null : TissOperadora.findById(idtissoperadora);
        if (op == null || !unidade.equals(op.getUnidade())) {
            throw new IllegalArgumentException("Convenio nao encontrado nesta unidade");
        }
        return op;
    }

    // --- planos ---

    public List<TissPlano> planos(String unidade, int idtissoperadora) {
        operadoraDaUnidade(unidade, idtissoperadora);
        return TissPlano.list("idtissoperadora = ?1 order by nome", idtissoperadora);
    }

    @Transactional
    public TissPlano salvarPlano(String unidade, int idtissoperadora, TissPlano dados) {
        operadoraDaUnidade(unidade, idtissoperadora);
        if (dados == null || vazio(dados.getNome())) throw new IllegalArgumentException("Informe o nome do plano");
        TissPlano p = dados.getIdtissplano() == null ? null : TissPlano.findById(dados.getIdtissplano());
        if (p != null && !p.getIdtissoperadora().equals(idtissoperadora)) {
            throw new IllegalArgumentException("Plano de outro convenio");
        }
        if (p == null) {
            p = new TissPlano();
            p.setIdtissoperadora(idtissoperadora);
        }
        p.setNome(corta(dados.getNome(), 120));
        p.setCodigo(corta(dados.getCodigo(), 20));
        p.setAtivo(dados.isAtivo());
        p.persist();
        return p;
    }

    // --- profissionais credenciados ---

    public List<TissOperadoraProfissional> profissionais(String unidade, int idtissoperadora) {
        operadoraDaUnidade(unidade, idtissoperadora);
        return TissOperadoraProfissional.list("idtissoperadora = ?1 order by nome", idtissoperadora);
    }

    @Transactional
    public TissOperadoraProfissional salvarProfissional(String unidade, int idtissoperadora,
            TissOperadoraProfissional d) {
        operadoraDaUnidade(unidade, idtissoperadora);
        if (d == null || vazio(d.getNome())) throw new IllegalArgumentException("Informe o nome do profissional");
        String conselho = texto(d.getConselho()).toUpperCase();
        if (!TissXmlBuilder.CONSELHO.containsKey(conselho)) throw new IllegalArgumentException("Conselho invalido");
        String uf = texto(d.getUfConselho()).toUpperCase();
        if (!TissXmlBuilder.UF.containsKey(uf)) throw new IllegalArgumentException("UF do conselho invalida");
        if (digitos(d.getNumeroConselho()).isEmpty()) throw new IllegalArgumentException("Informe o numero no conselho");
        if (digitos(d.getCbo()).length() != 6) throw new IllegalArgumentException("CBO-S tem 6 digitos");

        TissOperadoraProfissional p = d.getIdtissoperadoraprofissional() == null ? null
                : TissOperadoraProfissional.findById(d.getIdtissoperadoraprofissional());
        if (p != null && !p.getIdtissoperadora().equals(idtissoperadora)) {
            throw new IllegalArgumentException("Profissional de outro convenio");
        }
        if (p == null) {
            p = new TissOperadoraProfissional();
            p.setIdtissoperadora(idtissoperadora);
        }
        p.setNome(corta(d.getNome(), 80));
        p.setConselho(conselho);
        p.setNumeroConselho(corta(digitos(d.getNumeroConselho()), 15));
        p.setUfConselho(uf);
        p.setCbo(digitos(d.getCbo()));
        p.setCodigoNaOperadora(corta(d.getCodigoNaOperadora(), 20));
        p.setAtivo(d.isAtivo());
        p.persist();
        return p;
    }

    // --- carteirinha do paciente ---

    public List<PacienteConvenio> carteiras(int idpaciente) {
        return PacienteConvenio.list("idpaciente = ?1 and ativo = true order by idpacienteconvenio desc", idpaciente);
    }

    @Transactional
    public PacienteConvenio salvarCarteira(String unidade, PacienteConvenio d, String usuario) {
        if (d == null || d.getIdpaciente() == null || d.getIdpaciente() <= 0) {
            throw new IllegalArgumentException("Informe o paciente");
        }
        TissOperadora op = TissOperadora.find("unidade = ?1 and registroans = ?2", unidade, digitos(d.getRegistroans()))
                .firstResult();
        if (op == null) throw new IllegalArgumentException("Convenio nao cadastrado nesta unidade");
        PacienteConvenio c = guardarCarteira(d.getIdpaciente(), op, d.getPlano(), d.getNumeroCarteira(),
                d.getValidade(), d.getDataAdesao(), usuario);
        c.setAtivo(d.isAtivo());
        return c;
    }

    /** Cria ou atualiza a carteirinha (paciente + ANS + numero). Dado vazio nao apaga o que ja havia. */
    @Transactional
    public PacienteConvenio guardarCarteira(int idpaciente, TissOperadora op, String plano, String numero,
            String validade, String dataAdesao, String usuario) {
        String n = corta(numero, 40);
        if (n.isEmpty()) throw new IllegalArgumentException("Informe o numero da carteira");
        if (!vazio(validade) && TissXmlBuilder.data(validade) == null) {
            throw new IllegalArgumentException("Validade da carteira invalida (dd/mm/aaaa)");
        }
        PacienteConvenio c = PacienteConvenio.find("idpaciente = ?1 and registroans = ?2 and numeroCarteira = ?3",
                idpaciente, op.getRegistroans(), n).firstResult();
        if (c == null) {
            c = new PacienteConvenio();
            c.setIdpaciente(idpaciente);
            c.setRegistroans(op.getRegistroans());
            c.setNumeroCarteira(n);
        }
        c.setOperadora(op.getNome());
        if (!vazio(plano)) c.setPlano(corta(plano, 120));
        if (!vazio(validade)) c.setValidade(corta(validade, 10));
        if (!vazio(dataAdesao)) {
            if (TissXmlBuilder.data(dataAdesao) == null) throw new IllegalArgumentException("Data de adesao invalida");
            c.setDataAdesao(TissXmlBuilder.data(dataAdesao).toString());
        }
        c.setAtivo(true);
        c.setAtualizadoPor(usuario);
        c.persist();
        return c;
    }

    private static final java.time.format.DateTimeFormatter BR = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** Avisos (nao bloqueiam): carteira vencida e atendimento dentro da carencia. */
    static List<String> avisosCarteira(PacienteConvenio c, TissOperadora op, LocalDate atendimento) {
        List<String> a = new ArrayList<>();
        if (c == null || atendimento == null) return a;
        LocalDate validade = TissXmlBuilder.data(c.getValidade());
        if (validade != null && validade.isBefore(atendimento)) {
            a.add("Carteira vencida em " + BR.format(validade) + ": confirme com a operadora antes de enviar.");
        }
        LocalDate adesao = TissXmlBuilder.data(c.getDataAdesao());
        if (adesao != null && op != null && op.getCarenciaDias() > 0) {
            LocalDate fim = adesao.plusDays(op.getCarenciaDias());
            if (atendimento.isBefore(fim)) {
                a.add("Atendimento dentro da carência de " + op.getCarenciaDias() + " dias (termina em " + BR.format(fim) + ").");
            }
        }
        return a;
    }

    private static boolean vazio(String s) {
        return s == null || s.isBlank();
    }

    private static String texto(String s) {
        return s == null ? "" : s.trim();
    }

    private static String digitos(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    private static String corta(String s, int max) {
        String t = texto(s);
        return t.length() <= max ? t : t.substring(0, max);
    }
}
