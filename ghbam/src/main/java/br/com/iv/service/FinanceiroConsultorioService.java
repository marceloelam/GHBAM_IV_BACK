package br.com.iv.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import br.com.iv.dto.FinanceiroConsultorioDto;
import br.com.iv.entity.FinanceiroConsultorio;
import br.com.iv.repository.FinanceiroConsultorioRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

@ApplicationScoped
public class FinanceiroConsultorioService {

    @Inject
    FinanceiroConsultorioRepository repository;

    @Inject
    ConsultorioCaixaService caixaService;

    public List<FinanceiroConsultorio> listarPorPeriodoUnidade(String dataInicio, String dataFim, String unidade) {
        LocalDate inicio = parseData(dataInicio, LocalDate.now());
        LocalDate fim = parseData(dataFim, inicio);
        return repository.listarPorPeriodoUnidade(inicio, fim, unidade);
    }

    public List<FinanceiroConsultorio> listarPorPaciente(int idpaciente, String unidade) {
        return repository.listarPorPaciente(idpaciente, unidade);
    }

    public Optional<FinanceiroConsultorio> buscarPorAgendamento(int idescalaPaciente, String unidade) {
        return repository.buscarPorAgendamento(idescalaPaciente, unidade);
    }

    @Transactional
    public FinanceiroConsultorio salvar(FinanceiroConsultorioDto dto) {
        if (dto == null) {
            throw new IllegalArgumentException("Dados financeiros ausentes");
        }
        int idescalaPaciente = inteiro(dto.getIdescalaPaciente());
        if (idescalaPaciente > 0) {
            Optional<FinanceiroConsultorio> existente = repository.buscarPorAgendamento(idescalaPaciente, dto.getUnidade());
            if (existente.isPresent()) {
                FinanceiroConsultorio financeiro = existente.get();
                BigDecimal anterior = valor(financeiro.getValorRecebido());
                aplicar(financeiro, dto);
                financeiro.setAtualizadoEm(LocalDateTime.now());
                financeiro.setAtualizadoPor(valorOuPadrao(dto.getUsuario(), "-"));
                caixaService.registrarRecebimento(financeiro, anterior, dto.getUsuario());
                return financeiro;
            }
        }
        FinanceiroConsultorio financeiro = new FinanceiroConsultorio();
        aplicar(financeiro, dto);
        financeiro.setCriadoEm(LocalDateTime.now());
        financeiro.setCriadoPor(valorOuPadrao(dto.getUsuario(), "-"));
        repository.persist(financeiro);
        caixaService.registrarRecebimento(financeiro, BigDecimal.ZERO, dto.getUsuario());
        return financeiro;
    }

    @Transactional
    public FinanceiroConsultorio atualizar(int id, FinanceiroConsultorioDto dto) {
        FinanceiroConsultorio financeiro = buscar(id);
        BigDecimal anterior = valor(financeiro.getValorRecebido());
        aplicar(financeiro, dto);
        financeiro.setAtualizadoEm(LocalDateTime.now());
        financeiro.setAtualizadoPor(valorOuPadrao(dto.getUsuario(), "-"));
        caixaService.registrarRecebimento(financeiro, anterior, dto.getUsuario());
        return financeiro;
    }

    @Transactional
    public FinanceiroConsultorio atualizarStatus(int id, FinanceiroConsultorioDto dto) {
        FinanceiroConsultorio financeiro = buscar(id);
        BigDecimal anterior = valor(financeiro.getValorRecebido());
        aplicarStatus(financeiro, dto);
        caixaService.registrarRecebimento(financeiro, anterior, dto == null ? null : dto.getUsuario());
        return financeiro;
    }

    private void aplicarStatus(FinanceiroConsultorio financeiro, FinanceiroConsultorioDto dto) {
        financeiro.setStatus(normalizarStatus(dto == null ? null : dto.getStatus()));
        financeiro.setFormaPagamento(normalizarFormaPagamento(dto == null ? null : dto.getFormaPagamento()));
        financeiro.setValorRecebido(valor(dto == null ? null : dto.getValorRecebido()));
        financeiro.setReciboNumero(valorOuPadrao(dto == null ? null : dto.getReciboNumero(), financeiro.getReciboNumero()));
        limparRepasseSePacienteNaoPagou(financeiro);
        financeiro.setAtualizadoEm(LocalDateTime.now());
        financeiro.setAtualizadoPor(valorOuPadrao(dto == null ? null : dto.getUsuario(), "-"));
    }

    @Transactional
    public List<FinanceiroConsultorio> marcarRepasseRecebido(FinanceiroConsultorioDto dto) {
        if (dto == null || dto.getIds() == null || dto.getIds().isEmpty()) {
            throw new IllegalArgumentException("Nenhum repasse selecionado");
        }
        LocalDate dataPagamento = dto.getDataRepasseRecebido() == null ? LocalDate.now() : dto.getDataRepasseRecebido();
        String usuario = valorOuPadrao(dto.getUsuario(), "-");
        List<FinanceiroConsultorio> repasses = dto.getIds().stream()
                .map(this::buscar)
                .filter(financeiro -> "PAGO".equalsIgnoreCase(valorOuPadrao(financeiro.getStatus(), "ABERTO")))
                .peek(financeiro -> {
                    financeiro.setStatusRepasseMedico("PAGO");
                    financeiro.setValorRepasseRecebido(valor(financeiro.getValorRepasseMedico()));
                    financeiro.setDataRepasseRecebido(dataPagamento);
                    financeiro.setAtualizadoEm(LocalDateTime.now());
                    financeiro.setAtualizadoPor(usuario);
                })
                .toList();
        if (repasses.isEmpty()) {
            throw new IllegalArgumentException("Nao ha repasse liberado. O paciente precisa estar com pagamento confirmado.");
        }
        return repasses;
    }

    @Transactional
    public FinanceiroConsultorio cancelar(int id, FinanceiroConsultorioDto dto) {
        FinanceiroConsultorio financeiro = buscar(id);
        financeiro.setStatus("CANCELADO");
        financeiro.setObservacao(valorOuPadrao(dto == null ? null : dto.getObservacao(), financeiro.getObservacao()));
        limparRepasseSePacienteNaoPagou(financeiro);
        financeiro.setAtualizadoEm(LocalDateTime.now());
        financeiro.setAtualizadoPor(valorOuPadrao(dto == null ? null : dto.getUsuario(), "-"));
        return financeiro;
    }

    /**
     * Registra o que o convênio devolveu para a cobrança: valor pago, valor glosado (com motivo)
     * e o andamento do recurso. Não mexe no que o paciente pagou nem no repasse.
     */
    @Transactional
    public FinanceiroConsultorio registrarRetornoConvenio(int id, FinanceiroConsultorioDto dto) {
        if (dto == null) {
            throw new IllegalArgumentException("Dados do retorno do convenio ausentes");
        }
        FinanceiroConsultorio financeiro = buscar(id);
        String unidade = valorOuPadrao(dto.getUnidade(), "");
        if (!unidade.equalsIgnoreCase(valorOuPadrao(financeiro.getUnidade(), ""))) {
            throw new IllegalArgumentException("Cobranca nao pertence a unidade informada");
        }
        String tipo = valorOuPadrao(financeiro.getTipoCobranca(), "PARTICULAR").toUpperCase();
        if (!tipo.equals("CONVENIO") && !tipo.equals("COPARTICIPACAO")) {
            throw new IllegalArgumentException("Somente cobrancas de convenio tem retorno do convenio");
        }
        if ("CANCELADO".equalsIgnoreCase(financeiro.getStatus())) {
            throw new IllegalArgumentException("Cobranca cancelada");
        }

        BigDecimal devidoConvenio = devidoConvenio(financeiro);
        BigDecimal recebido = valor(dto.getValorRecebidoConvenio());
        BigDecimal glosado = valor(dto.getValorGlosado());
        if (recebido.signum() < 0 || glosado.signum() < 0) {
            throw new IllegalArgumentException("Valores nao podem ser negativos");
        }
        if (recebido.add(glosado).compareTo(devidoConvenio.add(new BigDecimal("0.01"))) > 0) {
            throw new IllegalArgumentException("Recebido + glosado passa do valor devido pelo convenio ("
                    + devidoConvenio.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + ")");
        }
        String motivo = valorOuPadrao(dto.getMotivoGlosa(), "");
        if (glosado.signum() > 0 && motivo.isEmpty()) {
            throw new IllegalArgumentException("Informe o motivo da glosa");
        }

        LocalDate dataRetorno = dto.getDataRecebimentoConvenio() == null ? LocalDate.now() : dto.getDataRecebimentoConvenio();
        financeiro.setValorRecebidoConvenio(recebido);
        financeiro.setValorGlosado(glosado);
        financeiro.setDataRecebimentoConvenio(recebido.signum() > 0 || glosado.signum() > 0 ? dataRetorno : null);
        financeiro.setStatusConvenio(statusConvenio(devidoConvenio, recebido, glosado));

        if (glosado.signum() > 0) {
            financeiro.setMotivoGlosa(motivo.length() > 200 ? motivo.substring(0, 200) : motivo);
            if (financeiro.getPrazoRecursoGlosa() == null) {
                Integer dias = prazoRecursoDias(financeiro.getUnidade(), financeiro.getConvenio());
                financeiro.setPrazoRecursoGlosa(dias == null ? null : dataRetorno.plusDays(dias));
            }
            String recurso = normalizarStatusRecurso(dto.getStatusRecurso());
            BigDecimal recuperado = valor(dto.getValorRecuperado());
            if (recuperado.signum() < 0 || recuperado.compareTo(glosado) > 0) {
                throw new IllegalArgumentException("Valor recuperado deve ficar entre zero e o valor glosado");
            }
            financeiro.setStatusRecurso(recurso);
            financeiro.setDataRecurso(recurso.equals("SEM_RECURSO") ? null
                    : dto.getDataRecurso() == null ? LocalDate.now() : dto.getDataRecurso());
            financeiro.setValorRecuperado(recurso.startsWith("DEFERIDO") ? recuperado : BigDecimal.ZERO);
        } else {
            financeiro.setMotivoGlosa(null);
            financeiro.setPrazoRecursoGlosa(null);
            financeiro.setStatusRecurso(null);
            financeiro.setDataRecurso(null);
            financeiro.setValorRecuperado(null);
        }
        financeiro.setAtualizadoEm(LocalDateTime.now());
        financeiro.setAtualizadoPor(valorOuPadrao(dto.getUsuario(), "-"));
        return financeiro;
    }

    /**
     * Retorno automatico: o demonstrativo TISS importado pelo painel de lotes (TissLoteService)
     * aplica na cobranca de convenio que originou a guia (idtissconta). Mesmo efeito do retorno
     * manual, mas sem estourar o importador: valores sao ajustados ao devido e cobranca que nao
     * se aplica e ignorada. Preserva o andamento do recurso ja informado. Devolve true se aplicou.
     */
    @Transactional
    public boolean aplicarRetornoTiss(String unidade, int idtissconta, BigDecimal liberado, BigDecimal glosado,
            String motivo, String usuario) {
        FinanceiroConsultorio f = FinanceiroConsultorio.<FinanceiroConsultorio>find(
                "idtissconta = ?1 and upper(unidade) = ?2", idtissconta, valorOuPadrao(unidade, "").toUpperCase())
                .firstResult();
        if (f == null || "CANCELADO".equalsIgnoreCase(f.getStatus())) {
            return false;
        }
        String tipo = valorOuPadrao(f.getTipoCobranca(), "PARTICULAR").toUpperCase();
        if (!tipo.equals("CONVENIO") && !tipo.equals("COPARTICIPACAO")) {
            return false;
        }
        BigDecimal devido = devidoConvenio(f);
        BigDecimal gl = valor(glosado).max(BigDecimal.ZERO).min(devido);
        BigDecimal rec = valor(liberado).max(BigDecimal.ZERO).min(devido.subtract(gl));
        FinanceiroConsultorioDto dto = new FinanceiroConsultorioDto();
        dto.setUnidade(f.getUnidade());
        dto.setUsuario(valorOuPadrao(usuario, "-"));
        dto.setValorRecebidoConvenio(rec);
        dto.setValorGlosado(gl);
        dto.setMotivoGlosa(valorOuPadrao(motivo, "Glosa informada no demonstrativo TISS"));
        dto.setStatusRecurso(f.getStatusRecurso());
        dto.setDataRecurso(f.getDataRecurso());
        dto.setValorRecuperado(f.getValorRecuperado());
        registrarRetornoConvenio(f.getIdfinanceiroconsultorio(), dto);
        return true;
    }

    private BigDecimal devidoConvenio(FinanceiroConsultorio financeiro) {
        BigDecimal bruto = valor(financeiro.getValorConsulta()).max(BigDecimal.ZERO);
        BigDecimal desconto = valor(financeiro.getValorDesconto()).max(BigDecimal.ZERO).min(bruto);
        BigDecimal liquido = bruto.subtract(desconto);
        BigDecimal paciente = valor(financeiro.getValorCoparticipacao()).max(BigDecimal.ZERO).min(liquido);
        return liquido.subtract(paciente);
    }

    private String statusConvenio(BigDecimal devido, BigDecimal recebido, BigDecimal glosado) {
        if (recebido.signum() == 0 && glosado.signum() == 0) {
            return null;
        }
        if (glosado.signum() > 0) {
            return recebido.signum() > 0 ? "GLOSADO_PARCIAL" : "GLOSADO";
        }
        return recebido.compareTo(devido.subtract(new BigDecimal("0.01"))) >= 0 ? "PAGO" : "PARCIAL";
    }

    private Integer prazoRecursoDias(String unidade, String convenio) {
        if (convenio == null || convenio.isBlank() || convenio.equals("-")) {
            return null;
        }
        return br.com.iv.entity.TissOperadora
                .<br.com.iv.entity.TissOperadora>find("upper(unidade) = ?1 and upper(nome) = ?2",
                        valorOuPadrao(unidade, "").toUpperCase(), convenio.trim().toUpperCase())
                .firstResultOptional()
                .map(br.com.iv.entity.TissOperadora::getPrazoRecursoGlosaDias)
                .orElse(null);
    }

    private String normalizarStatusRecurso(String valor) {
        String status = valorOuPadrao(valor, "SEM_RECURSO").toUpperCase();
        if (status.equals("EM_RECURSO") || status.equals("DEFERIDO") || status.equals("DEFERIDO_PARCIAL")
                || status.equals("INDEFERIDO")) {
            return status;
        }
        return "SEM_RECURSO";
    }

    private FinanceiroConsultorio buscar(int id) {
        Optional<FinanceiroConsultorio> financeiro = FinanceiroConsultorio.findByIdOptional(id);
        if (financeiro.isEmpty()) {
            throw new IllegalArgumentException("Registro financeiro nao encontrado para o id: " + id);
        }
        return financeiro.get();
    }

    private void aplicar(FinanceiroConsultorio financeiro, FinanceiroConsultorioDto dto) {
        financeiro.setUnidade(valorOuPadrao(dto.getUnidade(), "-").toUpperCase());
        financeiro.setIdpaciente(inteiro(dto.getIdpaciente()));
        financeiro.setIdescalaPaciente(inteiro(dto.getIdescalaPaciente()));
        financeiro.setIdatendimentoMedicoAgenda(inteiro(dto.getIdatendimentoMedicoAgenda()));
        financeiro.setIdprocedimentoConsultorio(inteiro(dto.getIdprocedimentoConsultorio()));
        financeiro.setPaciente(valorOuPadrao(dto.getPaciente(), "-").toUpperCase());
        financeiro.setProfissional(valorOuPadrao(dto.getProfissional(), "-").toUpperCase());
        financeiro.setEspecialidade(valorOuPadrao(dto.getEspecialidade(), "-").toUpperCase());
        financeiro.setProcedimento(valorOuPadrao(dto.getProcedimento(), "-").toUpperCase());
        financeiro.setDataAtendimento(dto.getDataAtendimento() == null ? LocalDate.now() : dto.getDataAtendimento());
        financeiro.setTipoCobranca(normalizarTipoCobranca(dto.getTipoCobranca()));
        financeiro.setConvenio(valorOuPadrao(dto.getConvenio(), "-").toUpperCase());
        financeiro.setPlano(valorOuPadrao(dto.getPlano(), "-").toUpperCase());
        financeiro.setNumeroCarteira(valorOuPadrao(dto.getNumeroCarteira(), "-"));
        financeiro.setGuiaAutorizacao(valorOuPadrao(dto.getGuiaAutorizacao(), "-"));
        financeiro.setValorConsulta(valor(dto.getValorConsulta()));
        financeiro.setValorCoparticipacao(valor(dto.getValorCoparticipacao()));
        financeiro.setValorDesconto(valor(dto.getValorDesconto()));
        financeiro.setValorRecebido(valor(dto.getValorRecebido()));
        financeiro.setValorRepasseMedico(valor(dto.getValorRepasseMedico()));
        if (dto.getValorRepasseRecebido() != null || financeiro.getValorRepasseRecebido() == null) {
            financeiro.setValorRepasseRecebido(valor(dto.getValorRepasseRecebido()));
        }
        if (dto.getStatusRepasseMedico() != null || financeiro.getStatusRepasseMedico() == null) {
            financeiro.setStatusRepasseMedico(normalizarStatusRepasse(dto.getStatusRepasseMedico()));
        }
        if (dto.getDataRepasseRecebido() != null) {
            financeiro.setDataRepasseRecebido(dto.getDataRepasseRecebido());
        }
        financeiro.setFormaPagamento(normalizarFormaPagamento(dto.getFormaPagamento()));
        financeiro.setStatus(normalizarStatus(dto.getStatus()));
        financeiro.setReciboNumero(valorOuPadrao(dto.getReciboNumero(), "-"));
        financeiro.setObservacao(valorOuPadrao(dto.getObservacao(), "-"));
        limparRepasseSePacienteNaoPagou(financeiro);
        financeiro.setAtualizadoEm(LocalDateTime.now());
        financeiro.setAtualizadoPor(valorOuPadrao(dto.getUsuario(), "-"));
    }

    private LocalDate parseData(String valor, LocalDate padrao) {
        if (valor == null || valor.trim().isEmpty()) {
            return padrao;
        }
        return LocalDate.parse(valor);
    }

    private int inteiro(Integer valor) {
        return valor == null ? 0 : valor;
    }

    private BigDecimal valor(BigDecimal valor) {
        return valor == null ? BigDecimal.ZERO : valor;
    }

    private String valorOuPadrao(String valor, String padrao) {
        return valor == null || valor.trim().isEmpty() ? padrao : valor.trim();
    }

    private String normalizarTipoCobranca(String valor) {
        String tipo = valorOuPadrao(valor, "PARTICULAR").toUpperCase();
        if (tipo.equals("CONVENIO") || tipo.equals("COPARTICIPACAO") || tipo.equals("CORTESIA")) {
            return tipo;
        }
        return "PARTICULAR";
    }

    private String normalizarFormaPagamento(String valor) {
        String forma = valorOuPadrao(valor, "NAO_INFORMADO").toUpperCase();
        if (forma.equals("DINHEIRO") || forma.equals("PIX") || forma.equals("CARTAO_CREDITO")
                || forma.equals("CARTAO_DEBITO") || forma.equals("BOLETO") || forma.equals("CONVENIO")) {
            return forma;
        }
        return "NAO_INFORMADO";
    }

    private String normalizarStatus(String valor) {
        String status = valorOuPadrao(valor, "ABERTO").toUpperCase();
        if (status.equals("PAGO") || status.equals("PARCIAL") || status.equals("CANCELADO") || status.equals("GLOSADO")) {
            return status;
        }
        return "ABERTO";
    }

    private String normalizarStatusRepasse(String valor) {
        String status = valorOuPadrao(valor, "ABERTO").toUpperCase();
        if (status.equals("PAGO")) {
            return status;
        }
        return "ABERTO";
    }

    private void limparRepasseSePacienteNaoPagou(FinanceiroConsultorio financeiro) {
        if (!"PAGO".equalsIgnoreCase(valorOuPadrao(financeiro.getStatus(), "ABERTO"))) {
            financeiro.setStatusRepasseMedico("ABERTO");
            financeiro.setValorRepasseRecebido(BigDecimal.ZERO);
            financeiro.setDataRepasseRecebido(null);
        }
    }
}
