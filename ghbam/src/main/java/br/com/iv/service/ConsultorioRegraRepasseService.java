package br.com.iv.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import br.com.iv.entity.ConsultorioRegraRepasse;
import br.com.iv.entity.ProcedimentoConsultorio;
import br.com.iv.entity.ProcedimentoConsultorioPreco;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;

/**
 * Regras de repasse do consultório. Ordem de decisão do repasse de uma cobrança:
 * 1) regra ativa e vigente mais específica (profissional vale 4, procedimento 2, convênio 1; empate: a mais nova);
 * 2) sem regra: valorrepasse da tabela de preços (comportamento anterior, ninguém perde o cálculo de hoje).
 */
@ApplicationScoped
public class ConsultorioRegraRepasseService {

    @Inject
    ProcedimentoConsultorioPrecoService precoService;

    public List<ConsultorioRegraRepasse> listar(String unidade) {
        return ConsultorioRegraRepasse.list("unidade = ?1 order by ativo desc, profissional, convenio, idconsultorioregrarepasse desc",
                obrigatorio(unidade, "Unidade"));
    }

    @Transactional
    public ConsultorioRegraRepasse salvar(String unidade, ConsultorioRegraRepasse dados, String usuario) {
        ConsultorioRegraRepasse regra = new ConsultorioRegraRepasse();
        regra.setUnidade(obrigatorio(unidade, "Unidade"));
        regra.setAtivo("S");
        regra.setCriadoEm(LocalDateTime.now());
        regra.setCriadoPor(usuario);
        preencher(regra, dados, usuario);
        regra.persist();
        return regra;
    }

    @Transactional
    public ConsultorioRegraRepasse atualizar(int id, String unidade, ConsultorioRegraRepasse dados, String usuario) {
        ConsultorioRegraRepasse regra = buscarDaUnidade(id, unidade);
        preencher(regra, dados, usuario);
        return regra;
    }

    @Transactional
    public ConsultorioRegraRepasse alterarAtivo(int id, String unidade, boolean ativo, String usuario) {
        ConsultorioRegraRepasse regra = buscarDaUnidade(id, unidade);
        regra.setAtivo(ativo ? "S" : "N");
        regra.setAtualizadoEm(LocalDateTime.now());
        regra.setAtualizadoPor(usuario);
        return regra;
    }

    /** Repasse de uma cobrança: devolve o valor e de onde ele veio, para a tela explicar o cálculo. */
    public Map<String, Object> calcular(String unidade, String profissional, String convenio, Integer idprocedimento,
            String tipoCobranca, String plano, BigDecimal valorBase, LocalDate data) {
        String uni = obrigatorio(unidade, "Unidade");
        BigDecimal base = valorBase == null || valorBase.signum() < 0 ? BigDecimal.ZERO : valorBase;
        LocalDate dia = data == null ? LocalDate.now() : data;
        Map<String, Object> resposta = new LinkedHashMap<>();

        Optional<ConsultorioRegraRepasse> regra = ConsultorioRegraRepasse.<ConsultorioRegraRepasse>list("unidade = ?1 and ativo = 'S'", uni)
                .stream()
                .filter(r -> casa(r.getProfissional(), profissional) && casa(r.getConvenio(), convenio)
                        && (r.getIdprocedimentoConsultorio() == null || r.getIdprocedimentoConsultorio() == 0
                                || r.getIdprocedimentoConsultorio().equals(idprocedimento)))
                .filter(r -> (r.getVigenciaInicio() == null || !dia.isBefore(r.getVigenciaInicio()))
                        && (r.getVigenciaFim() == null || !dia.isAfter(r.getVigenciaFim())))
                .max(Comparator.comparingInt(ConsultorioRegraRepasseService::especificidade)
                        .thenComparingInt(ConsultorioRegraRepasse::getIdconsultorioregrarepasse));

        if (regra.isPresent()) {
            ConsultorioRegraRepasse r = regra.get();
            BigDecimal valor = r.getValor() == null ? BigDecimal.ZERO : r.getValor();
            BigDecimal repasse = "FIXO".equalsIgnoreCase(r.getTipo())
                    ? valor
                    : base.multiply(valor).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            resposta.put("valorRepasse", repasse.setScale(2, RoundingMode.HALF_UP));
            resposta.put("origem", "REGRA");
            resposta.put("idregra", r.getIdconsultorioregrarepasse());
            resposta.put("tipo", r.getTipo());
            resposta.put("valorRegra", valor);
            resposta.put("descricao", descrever(r));
            return resposta;
        }

        BigDecimal daTabela = BigDecimal.ZERO;
        if (idprocedimento != null && idprocedimento > 0) {
            daTabela = precoService.buscarMelhorPreco(idprocedimento, uni, tipoCobranca, convenio, plano)
                    .map(ProcedimentoConsultorioPreco::getValorRepasse)
                    .orElse(BigDecimal.ZERO);
        }
        resposta.put("valorRepasse", daTabela == null ? BigDecimal.ZERO : daTabela);
        resposta.put("origem", "TABELA_PRECO");
        resposta.put("descricao", "Repasse da tabela de preços (nenhuma regra de repasse se aplica)");
        return resposta;
    }

    private static int especificidade(ConsultorioRegraRepasse r) {
        int pontos = 0;
        if (preenchido(r.getProfissional())) pontos += 4;
        if (r.getIdprocedimentoConsultorio() != null && r.getIdprocedimentoConsultorio() > 0) pontos += 2;
        if (preenchido(r.getConvenio())) pontos += 1;
        return pontos;
    }

    private static String descrever(ConsultorioRegraRepasse r) {
        BigDecimal v = r.getValor() == null ? BigDecimal.ZERO : r.getValor();
        String valor = "FIXO".equalsIgnoreCase(r.getTipo())
                ? java.text.NumberFormat.getCurrencyInstance(new java.util.Locale("pt", "BR")).format(v).replace(' ', ' ')
                : v.stripTrailingZeros().toPlainString().replace('.', ',') + "%";
        StringBuilder escopo = new StringBuilder();
        if (preenchido(r.getProfissional())) escopo.append(" · ").append(r.getProfissional());
        if (r.getIdprocedimentoConsultorio() != null && r.getIdprocedimentoConsultorio() > 0) {
            ProcedimentoConsultorio p = ProcedimentoConsultorio.findById(r.getIdprocedimentoConsultorio());
            escopo.append(" · ").append(p != null && preenchido(p.getNome()) ? p.getNome() : "procedimento " + r.getIdprocedimentoConsultorio());
        }
        if (preenchido(r.getConvenio())) escopo.append(" · ").append(r.getConvenio());
        return "Regra " + valor + (escopo.length() > 0 ? escopo : " · todos");
    }

    private void preencher(ConsultorioRegraRepasse regra, ConsultorioRegraRepasse dados, String usuario) {
        if (dados == null) throw new BadRequestException("Payload ausente");
        String tipo = dados.getTipo() == null ? "PERCENTUAL" : dados.getTipo().trim().toUpperCase();
        if (!tipo.equals("PERCENTUAL") && !tipo.equals("FIXO")) throw new BadRequestException("Tipo deve ser PERCENTUAL ou FIXO");
        BigDecimal valor = dados.getValor() == null ? BigDecimal.ZERO : dados.getValor();
        if (valor.signum() < 0) throw new BadRequestException("Valor não pode ser negativo");
        if (tipo.equals("PERCENTUAL") && valor.compareTo(BigDecimal.valueOf(100)) > 0) throw new BadRequestException("Percentual acima de 100%");
        if (dados.getVigenciaInicio() != null && dados.getVigenciaFim() != null && dados.getVigenciaFim().isBefore(dados.getVigenciaInicio())) {
            throw new BadRequestException("Fim da vigência antes do início");
        }
        regra.setTipo(tipo);
        regra.setValor(valor);
        regra.setProfissional(limpo(dados.getProfissional()));
        regra.setConvenio(limpo(dados.getConvenio()));
        Integer proc = dados.getIdprocedimentoConsultorio();
        regra.setIdprocedimentoConsultorio(proc == null || proc <= 0 ? null : proc);
        regra.setVigenciaInicio(dados.getVigenciaInicio());
        regra.setVigenciaFim(dados.getVigenciaFim());
        regra.setObservacao(limpo(dados.getObservacao()));
        regra.setAtualizadoEm(LocalDateTime.now());
        regra.setAtualizadoPor(usuario);
    }

    private ConsultorioRegraRepasse buscarDaUnidade(int id, String unidade) {
        ConsultorioRegraRepasse regra = ConsultorioRegraRepasse.findById(id);
        if (regra == null || !regra.getUnidade().equalsIgnoreCase(obrigatorio(unidade, "Unidade"))) {
            throw new NotFoundException("Regra de repasse não encontrada nesta unidade");
        }
        return regra;
    }

    private static boolean casa(String daRegra, String informado) {
        return !preenchido(daRegra) || (informado != null && daRegra.trim().equalsIgnoreCase(informado.trim()));
    }

    private static boolean preenchido(String valor) {
        return valor != null && !valor.isBlank();
    }

    private static String limpo(String valor) {
        return preenchido(valor) ? valor.trim() : null;
    }

    private static String obrigatorio(String valor, String nome) {
        if (!preenchido(valor)) throw new BadRequestException(nome + " obrigatória");
        return valor.trim();
    }
}
