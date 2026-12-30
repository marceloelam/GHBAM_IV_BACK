package br.com.iv.service;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jboss.logging.Logger;

import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.TransactionPhase;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.ws.rs.BadRequestException;
import br.com.iv.entity.ConformidadePendenciaBaixa;
import br.com.iv.entity.Bam;
import br.com.iv.entity.Afaturar;
import br.com.iv.enums.InstrumentoRegistro;
import br.com.iv.enums.ProducaoStatus;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

@ApplicationScoped
public class ConformidadePendenciaBaixaService implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final String TITULO_PENDENCIA_FATURAMENTO = "Atendimento sem procedimento real de faturamento localizado";
    private static final Logger LOG = Logger.getLogger(ConformidadePendenciaBaixaService.class);

    @Inject
    EntityManager entityManager;

    public List<ConformidadePendenciaBaixa> listarPorBam(int idbam) {
        return ConformidadePendenciaBaixa
                .list("idbam = ?1 order by criadoEm desc", idbam);
    }

    public Map<String, ConformidadePendenciaBaixa> ultimasPorChave(int idbam) {
        return listarPorBam(idbam).stream()
                .collect(Collectors.toMap(
                        ConformidadePendenciaBaixa::getChavePendencia,
                        item -> item,
                        (atual, ignorado) -> atual,
                        LinkedHashMap::new));
    }

    // Mesma regra de ultimasPorChave (a baixa mais recente de cada chave vale), para varios BAMs.
    public Map<Integer, Map<String, ConformidadePendenciaBaixa>> ultimasPorChaveEmLote(List<Integer> idsBam) {
        if (idsBam == null || idsBam.isEmpty()) return Map.of();
        List<ConformidadePendenciaBaixa> baixas = ConformidadePendenciaBaixa
                .list("idbam in ?1 order by criadoEm desc", idsBam);
        Map<Integer, Map<String, ConformidadePendenciaBaixa>> porBam = new LinkedHashMap<>();
        for (ConformidadePendenciaBaixa baixa : baixas) {
            porBam.computeIfAbsent(baixa.getIdbam(), id -> new LinkedHashMap<>())
                    .putIfAbsent(baixa.getChavePendencia(), baixa);
        }
        return porBam;
    }

    private static final Pattern TOTAL_ASSINATURAS =
            Pattern.compile("^(Operacional|Assinatura):\\d+ documento\\(s\\) pendente\\(s\\) de assinatura$");

    /**
     * Baixa de documento sem assinatura: vale para o titulo ou para o total do BAM, a mais recente decide.
     * So cobre o que ja existia na hora da baixa; documento novo sem assinatura volta para a lista.
     * Aceita os dois tipos na chave porque a fila da PA ja gravou "Operacional" para documento.
     */
    public boolean assinaturaBaixada(Map<String, ConformidadePendenciaBaixa> baixas, Map<String, Object> documento) {
        String titulo = String.valueOf(documento.get("titulo"));
        ConformidadePendenciaBaixa ultima = baixas.values().stream()
                .filter(baixa -> baixa.getCriadoEm() != null && baixa.getChavePendencia() != null)
                .filter(baixa -> baixa.getChavePendencia().equals("Assinatura:" + titulo)
                        || baixa.getChavePendencia().equals("Operacional:" + titulo)
                        || TOTAL_ASSINATURAS.matcher(baixa.getChavePendencia()).matches())
                .max(Comparator.comparing(ConformidadePendenciaBaixa::getCriadoEm))
                .orElse(null);
        if (!baixada(ultima)) return false;

        Object data = documento.get("data");
        LocalDateTime criado = TemposPaService.dataHora(data, documento.get("hora"));
        // A hora do documento so vai ate o minuto; a da baixa tem segundos.
        if (criado != null) return !criado.isAfter(ultima.getCriadoEm());
        LocalDateTime dia = TemposPaService.dataHora(data, "00:00");
        return dia == null || !dia.isAfter(ultima.getCriadoEm());
    }

    public boolean estaBaixada(Map<String, ConformidadePendenciaBaixa> baixas, String chave) {
        return baixada(baixas.get(chave));
    }

    private static boolean baixada(ConformidadePendenciaBaixa baixa) {
        if (baixa == null) return false;
        String status = String.valueOf(baixa.getStatus()).toUpperCase();
        return "RESOLVIDA".equals(status)
                || "TRATADA".equals(status)
                || "JUSTIFICADA".equals(status)
                || "IGNORADA".equals(status);
    }

    /**
     * Registra a baixa depois do commit do faturamento, em transacao separada.
     * Se a baixa falhar, a producao ja confirmada permanece gravada.
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void faturamentoConfirmado(@Observes(during = TransactionPhase.AFTER_SUCCESS) Afaturar producao) {
        try {
            registrarBaixaAutomaticaFaturamento(producao, null);
        } catch (RuntimeException e) {
            LOG.warnf(e, "Faturamento %d confirmado, mas nao foi possivel registrar a baixa automatica de conformidade.",
                    producao == null ? 0 : producao.getIdafaturar());
        }
    }

    /**
     * Fecha a pendencia de faturamento somente depois que a producao foi persistida.
     * O procedimento escolhido no fluxo assistencial continua sendo a fonte do codigo
     * SUS; esta rotina nao inventa codigo nem cria producao.
     */
    @Transactional
    public void registrarBaixaAutomaticaFaturamento(Afaturar producao, AuthenticatedUser user) {
        if (producao == null || producao.getIdafaturar() <= 0 || producao.getBam() <= 0
                || producao.getProcedimento() == null || producao.getProcedimento().isBlank()) {
            return;
        }
        // Apenas producao ja classificada para um instrumento SUS pode encerrar o
        // alerta. Uma linha PENDENTE_CLASSIFICACAO ou NAO_FATURAVEL nao representa
        // faturamento vinculado, mesmo que tenha um codigo preenchido.
        if (InstrumentoRegistro.NAO_FATURAVEL.name().equals(producao.getInstrumentoRegistro())
                || InstrumentoRegistro.PENDENTE_CLASSIFICACAO.name().equals(producao.getInstrumentoRegistro())
                || ProducaoStatus.NAO_FATURAVEL.name().equals(producao.getStatus())
                || ProducaoStatus.PENDENTE_CLASSIFICACAO.name().equals(producao.getStatus())) {
            return;
        }

        int idbam = producao.getBam();
        Bam bam = entityManager.find(Bam.class, idbam, LockModeType.PESSIMISTIC_WRITE);
        if (bam == null) return;

        String chave = "Operacional:" + TITULO_PENDENCIA_FATURAMENTO;
        ConformidadePendenciaBaixa ultima = ConformidadePendenciaBaixa
                .find("idbam = ?1 and chavePendencia = ?2 order by criadoEm desc", idbam, chave)
                .firstResult();
        if (ultima != null && "TRATADA".equalsIgnoreCase(ultima.getStatus())) {
            return;
        }

        ConformidadePendenciaBaixa baixa = new ConformidadePendenciaBaixa();
        baixa.setIdbam(idbam);
        baixa.setUnidade(unidadeNormalizada(bam.getUnidade()));
        baixa.setChavePendencia(chave);
        baixa.setTitulo(TITULO_PENDENCIA_FATURAMENTO);
        baixa.setTipo("Operacional");
        baixa.setStatus("TRATADA");
        baixa.setObservacao("Baixa automatica apos gravacao confirmada do procedimento SUS "
                + producao.getProcedimento() + " (afaturar " + producao.getIdafaturar() + ").");
        baixa.setResponsavel(user == null
                ? textoOuPadrao(producao.getUsuarioalterador(), producao.getNomeservidor())
                : user.nome());
        baixa.setResponsavelMatricula(user == null
                ? textoOuPadrao(producao.getUsuarioalterador(), producao.getMatriculaservidor())
                : user.matricula());
        baixa.setCriadoEm(LocalDateTime.now());
        baixa.persist();
    }

    @Transactional
    public ConformidadePendenciaBaixa registrar(Map<String, Object> dto) {
        return registrar(dto, null);
    }

    @Transactional
    public ConformidadePendenciaBaixa registrar(Map<String, Object> dto, String unidadeLogada) {
        int idbam = numero(dto.get("idbam"));
        validarAcessoBam(idbam, unidadeLogada);

        ConformidadePendenciaBaixa baixa = new ConformidadePendenciaBaixa();
        baixa.setIdbam(idbam);
        baixa.setUnidade(unidadeDaBaixa(idbam, unidadeLogada));
        baixa.setChavePendencia(texto(dto.get("chavePendencia")));
        baixa.setTitulo(texto(dto.get("titulo")));
        baixa.setTipo(textoOuPadrao(dto.get("tipo"), "Operacional"));
        baixa.setStatus(normalizarStatus(dto.get("status")));
        baixa.setObservacao(texto(dto.get("observacao")));
        baixa.setResponsavel(texto(dto.get("responsavel")));
        baixa.setResponsavelMatricula(texto(dto.get("responsavelMatricula")));
        baixa.setCriadoEm(LocalDateTime.now());
        baixa.persist();
        return baixa;
    }

    public void validarAcessoBam(int idbam, String unidadeLogada) {
        if (idbam <= 0) {
            throw new BadRequestException("BAM invalido.");
        }
        if (Bam.findById(idbam) == null) {
            throw new BadRequestException("BAM nao encontrado.");
        }
    }

    public Map<String, Object> toMap(ConformidadePendenciaBaixa baixa) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("idbaixa", baixa.getIdbaixa());
        item.put("idbam", baixa.getIdbam());
        item.put("unidade", baixa.getUnidade());
        item.put("chavePendencia", baixa.getChavePendencia());
        item.put("titulo", baixa.getTitulo());
        item.put("tipo", baixa.getTipo());
        item.put("status", baixa.getStatus());
        item.put("observacao", baixa.getObservacao());
        item.put("responsavel", baixa.getResponsavel());
        item.put("responsavelMatricula", baixa.getResponsavelMatricula());
        item.put("criadoEm", baixa.getCriadoEm());
        return item;
    }

    public Map<String, Object> relatorio(LocalDate inicio, LocalDate fim, String unidade, int limite) {
        LocalDate dataInicio = inicio == null ? LocalDate.now() : inicio;
        LocalDate dataFim = fim == null ? dataInicio : fim;
        if (dataFim.isBefore(dataInicio)) {
            LocalDate temp = dataInicio;
            dataInicio = dataFim;
            dataFim = temp;
        }

        String filtroUnidade = unidade == null ? "" : unidade.split(":")[0].trim();
        LocalDateTime inicioPeriodo = dataInicio.atStartOfDay();
        LocalDateTime fimPeriodo = dataFim.plusDays(1).atStartOfDay().minusNanos(1);

        StringBuilder jpql = new StringBuilder("""
                select baixa, coalesce(baixa.unidade, bam.unidade), bam.data, bam.hora, bam.paciente.nome
                from ConformidadePendenciaBaixa baixa
                left join Bam bam on bam.idbam = baixa.idbam
                where baixa.criadoEm between :inicio and :fim
                """);
        if (!filtroUnidade.isBlank() && !"TODAS".equalsIgnoreCase(filtroUnidade)) {
            jpql.append(" and upper(coalesce(baixa.unidade, bam.unidade, '')) = upper(:unidade)");
        }
        jpql.append(" order by baixa.criadoEm desc");

        var query = entityManager.createQuery(jpql.toString(), Object[].class)
                .setParameter("inicio", inicioPeriodo)
                .setParameter("fim", fimPeriodo)
                .setMaxResults(normalizarLimite(limite));
        if (!filtroUnidade.isBlank() && !"TODAS".equalsIgnoreCase(filtroUnidade)) {
            query.setParameter("unidade", filtroUnidade);
        }

        List<Map<String, Object>> itens = query.getResultList().stream()
                .map(row -> {
                    Map<String, Object> item = toMap((ConformidadePendenciaBaixa) row[0]);
                    item.put("unidade", row[1]);
                    item.put("data", row[2]);
                    item.put("hora", row[3]);
                    item.put("paciente", row[4]);
                    return item;
                })
                .toList();

        Map<String, Long> porStatus = itens.stream()
                .collect(Collectors.groupingBy(item -> textoOuPadrao(item.get("status"), "SEM_STATUS"), LinkedHashMap::new, Collectors.counting()));
        Map<String, Long> porResponsavel = itens.stream()
                .collect(Collectors.groupingBy(item -> textoOuPadrao(item.get("responsavel"), "Sem responsavel"), LinkedHashMap::new, Collectors.counting()));
        Map<String, Long> porTipo = itens.stream()
                .collect(Collectors.groupingBy(item -> textoOuPadrao(item.get("tipo"), "Sem tipo"), LinkedHashMap::new, Collectors.counting()));

        Map<String, Object> filtros = new LinkedHashMap<>();
        filtros.put("inicio", dataInicio);
        filtros.put("fim", dataFim);
        filtros.put("unidade", filtroUnidade.isBlank() ? "TODAS" : filtroUnidade);
        filtros.put("limite", normalizarLimite(limite));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filtros", filtros);
        response.put("total", itens.size());
        response.put("porStatus", porStatus);
        response.put("porResponsavel", porResponsavel);
        response.put("porTipo", porTipo);
        response.put("itens", itens);
        return response;
    }

    private String normalizarStatus(Object value) {
        String status = texto(value).toUpperCase();
        if ("RESOLVIDA".equals(status)
                || "TRATADA".equals(status)
                || "JUSTIFICADA".equals(status)
                || "IGNORADA".equals(status)
                || "REABERTA".equals(status)) return status;
        return "RESOLVIDA";
    }

    private String textoOuPadrao(Object value, String padrao) {
        String result = texto(value);
        return result.isBlank() ? padrao : result;
    }

    private String texto(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Integer numero(Object value) {
        if (value instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception e) {
            return 0;
        }
    }

    private int normalizarLimite(int limite) {
        if (limite <= 0) return 50;
        return Math.min(limite, 200);
    }

    private String unidadeDaBaixa(int idbam, String unidadeLogada) {
        String unidadePermitida = unidadeNormalizada(unidadeLogada);
        if (!unidadePermitida.isBlank()) {
            return unidadePermitida;
        }

        Bam bam = Bam.findById(idbam);
        return bam == null ? "" : unidadeNormalizada(bam.getUnidade());
    }

    private String unidadeNormalizada(String unidade) {
        if (unidade == null) return "";
        return unidade.split(":")[0].trim();
    }
}
