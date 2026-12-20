package br.com.iv.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import br.com.iv.entity.BalancoHidricoAnotacaoEnfermagem;
import br.com.iv.entity.BalancoHidricoAuditoria;
import br.com.iv.entity.BalancoHidricoEntrada;
import br.com.iv.entity.BalancoHidricoPendencia;
import br.com.iv.entity.BalancoHidricoPlantao;
import br.com.iv.entity.BalancoHidricoSaida;
import br.com.iv.entity.BalancoHidricoTransporteSaldo;
import br.com.iv.entity.Bam;
import br.com.iv.entity.PrescricaoContinuacao;
import br.com.iv.dto.PrescricaoContinuacaoDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.BalancoHidricoDia;
import br.com.iv.service.BalancoHidricoRegraService;
import br.com.iv.service.PrescricaoContinuacaoService;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("backend_balanco_hidrico_completo")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class BalancoHidricoCompletoController {

    @Inject
    ObjectMapper mapper;

    @Inject
    BalancoHidricoRegraService regras;

    @Inject
    PrescricaoContinuacaoService sinaisVitais;

    @Inject
    SecurityPermissionService securityPermissionService;

    @ConfigProperty(name = "ldap.admin.password")
    Optional<String> senhaAdminConfigurada;

    @GET
    @Path("/prontuario/{bam}/dt/{data}")
    public Response buscarProntuario(@PathParam("bam") String bam, @PathParam("data") String dataTexto) {
        LocalDate data = parseData(dataTexto);
        if (isBlank(bam) || data == null) return badRequest("BAM e data sao obrigatorios.");

        Map<String, Object> payload = new HashMap<>();
        payload.put("bam", bam);
        payload.put("data", data.toString());
        payload.put("transportesSaldo", BalancoHidricoTransporteSaldo.list("bam = ?1 and data = ?2 order by criadoEm desc", bam, data));
        payload.put("anotacoesEnfermagem", anotacaoDoDia(bam, data));
        payload.put("pendencias", pendenciasDto(bam, data));
        payload.put("plantoes", BalancoHidricoPlantao.list("bam = ?1 and data = ?2 order by criadoEm desc", bam, data));
        payload.put("eventos", BalancoHidricoAuditoria.list("bam = ?1 and data = ?2 order by criadoEm desc", bam, data));
        Movimento mov = movimento(bam);
        Map<String, Object> saldoAnterior = mov.saldoAnterior(data);
        Map<String, Object> saldos = mov.saldos(data);
        payload.put("entradas", mov.entradasDe(data));
        payload.put("saidas", mov.saidasDe(data));
        payload.put("diureseRecente", mov.diureseDesde(data.minusDays(1), data));
        payload.put("evolucaoDiaria", mov.evolucao(data));
        payload.put("pesos", pesosRegistrados(bam));
        payload.put("saldoAnteriorTransportado", saldoAnterior);
        payload.put("saldos", saldos);
        payload.put("saldoAnteriorMl", saldos.get("saldoAnteriorMl"));
        payload.put("saldoDiaMl", saldos.get("saldoDiaMl"));
        payload.put("saldoAcumuladoMl", saldos.get("saldoAcumuladoMl"));
        return Response.ok(payload).build();
    }

    @POST
    @Path("/anotacoes-enfermagem")
    @Transactional
    public Response criarAnotacao(BalancoHidricoAnotacaoEnfermagem dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        if (!isBlank(dto.uuid) && BalancoHidricoAnotacaoEnfermagem.findById(dto.uuid) != null) return atualizarAnotacao(dto, request);
        regras.exigirAberto(dto.bam, dto.data);
        dto.persist();
        auditarAnotacao(request, dto, null, null);
        return Response.status(Response.Status.CREATED).entity(dto).build();
    }

    @PUT
    @Path("/anotacoes-enfermagem")
    @Transactional
    public Response atualizarAnotacao(BalancoHidricoAnotacaoEnfermagem dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        BalancoHidricoAnotacaoEnfermagem entity = !isBlank(dto.uuid) ? BalancoHidricoAnotacaoEnfermagem.findById(dto.uuid) : null;
        regras.exigirAberto(dto.bam, dto.data);
        if (entity == null) entity = anotacaoDoDia(dto.bam, dto.data);
        if (entity == null) {
            dto.persist();
            auditarAnotacao(request, dto, null, null);
            return Response.status(Response.Status.CREATED).entity(dto).build();
        }
        auditarAnotacao(request, dto, entity.diurno, entity.noturno);
        entity.diurno = dto.diurno;
        entity.noturno = dto.noturno;
        entity.responsavelDiurno = dto.responsavelDiurno;
        entity.matriculaDiurno = dto.matriculaDiurno;
        entity.responsavelNoturno = dto.responsavelNoturno;
        entity.matriculaNoturno = dto.matriculaNoturno;
        entity.unidade = dto.unidade;
        return Response.ok(entity).build();
    }

    /** Peso informado pela tela do balanço: vira um registro de sinais vitais, com autoria da sessão. */
    @POST
    @Path("/peso")
    @Transactional
    public Response registrarPeso(PesoDto dto, @Context ContainerRequestContext request) {
        if (dto == null || dto.bam <= 0) return badRequest("BAM é obrigatório.");
        // Mesma faixa aceita pela calculadora de dose (DeterioracaoNews2Service.pesoDoBam).
        if (dto.pesoKg == null || !(dto.pesoKg > 0.3 && dto.pesoKg < 350)) return badRequest("Informe um peso entre 0,4 e 349 kg.");
        if (isBlank(dto.origem) || !ORIGENS_PESO.contains(dto.origem)) return badRequest("Informe como o peso foi obtido.");
        AuthenticatedUser user = securityPermissionService.resolve(request);
        if (user == null || isBlank(user.matricula())) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(erro("Sessão não identificada. Entre novamente.")).build();
        }
        if (Bam.findById(dto.bam) == null) return Response.status(Response.Status.NOT_FOUND).entity(erro("BAM não encontrado.")).build();

        LocalDateTime agora = LocalDateTime.now();
        String hora = agora.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
        PrescricaoContinuacaoDto sinal = new PrescricaoContinuacaoDto();
        sinal.setUuid(java.util.UUID.randomUUID().toString());
        sinal.setBam(dto.bam);
        sinal.setPeso2(dto.pesoKg);
        sinal.setData(agora.toLocalDate().toString());
        sinal.setHora(hora);
        sinal.setLocalsolicitante("INTERNAÇÃO");
        sinal.setObservacao("Peso: " + dto.origem);
        sinal.setObservacao2("");
        sinal.setEnfermeiro(identificacao(user));
        sinal.setTecnico("");
        PrescricaoContinuacao salvo = sinaisVitais.salvarEvolucao(sinal, user);
        regras.auditar(user, String.valueOf(dto.bam), BalancoHidricoDia.competencia(sinal.getData(), hora), "PESO_REGISTRADO",
            String.valueOf(dto.pesoKg).replace('.', ',') + " kg · " + hora + " · " + dto.origem);
        return Response.status(Response.Status.CREATED).entity(salvo).build();
    }

    private static final List<String> ORIGENS_PESO = List.of("Pesado na balança", "Informado pelo paciente ou família", "Estimado pela equipe");

    /** Mesmo formato da tela de sinais vitais (coluna de 95 caracteres). */
    private String identificacao(AuthenticatedUser user) {
        String cargo = user.cargo() == null ? "" : user.cargo().trim().toUpperCase();
        boolean enfermeiro = cargo.startsWith("ENFERMEIR");
        boolean tecnico = cargo.startsWith("TEC") || cargo.startsWith("TÉC");
        String registro = (enfermeiro || tecnico) && !isBlank(user.corem()) ? "COREN: " + user.corem() : "mat. " + user.matricula();
        String sufixo = " - " + registro + " )";
        String nome = (enfermeiro ? "Enf. " : tecnico ? "Téc. " : "") + user.nome();
        int max = 95 - 2 - sufixo.length();
        return "( " + (nome.length() > max ? nome.substring(0, max) : nome) + sufixo;
    }

    @POST
    @Path("/transportes-saldo")
    @Transactional
    public Response criarTransporteSaldo(BalancoHidricoTransporteSaldo dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        dto.persist();
        regras.auditar(securityPermissionService.resolve(request), dto.bam, dto.data, "TRANSPORTE_SALDO", "saldo acumulado " + dto.saldoAcumuladoMl + " ml");
        return Response.status(Response.Status.CREATED).entity(dto).build();
    }

    @PUT
    @Path("/transportes-saldo")
    @Transactional
    public Response atualizarTransporteSaldo(BalancoHidricoTransporteSaldo dto, @Context ContainerRequestContext request) {
        BalancoHidricoTransporteSaldo entity = !isBlank(dto.uuid) ? BalancoHidricoTransporteSaldo.findById(dto.uuid) : null;
        if (entity == null) return criarTransporteSaldo(dto, request);
        entity.periodo = dto.periodo;
        entity.turno = dto.turno;
        entity.hora = dto.hora;
        entity.inicioPeriodo = dto.inicioPeriodo;
        entity.fimPeriodo = dto.fimPeriodo;
        entity.totalEntradasMl = dto.totalEntradasMl;
        entity.totalSaidasMl = dto.totalSaidasMl;
        entity.saldoPeriodoMl = dto.saldoPeriodoMl;
        entity.saldoAnteriorMl = dto.saldoAnteriorMl;
        entity.saldoAcumuladoMl = dto.saldoAcumuladoMl;
        entity.responsavel = dto.responsavel;
        entity.matricula = dto.matricula;
        entity.observacao = dto.observacao;
        regras.auditar(securityPermissionService.resolve(request), entity.bam, entity.data, "TRANSPORTE_SALDO", "saldo acumulado " + entity.saldoAcumuladoMl + " ml");
        return Response.ok(entity).build();
    }

    @POST
    @Path("/pendencias")
    @Transactional
    public Response criarPendencia(PendenciaDto dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        BalancoHidricoPendencia entity = toPendenciaEntity(new BalancoHidricoPendencia(), dto);
        entity.persist();
        regras.auditar(securityPermissionService.resolve(request), entity.bam, entity.data, "PENDENCIA_CRIADA", descreverPendencia(entity));
        return Response.status(Response.Status.CREATED).entity(toPendenciaDto(entity)).build();
    }

    @PUT
    @Path("/pendencias")
    @Transactional
    public Response atualizarPendencia(PendenciaDto dto, @Context ContainerRequestContext request) {
        BalancoHidricoPendencia entity = !isBlank(dto.uuid) ? BalancoHidricoPendencia.findById(dto.uuid) : null;
        if (entity == null) return criarPendencia(dto, request);
        String antes = descreverPendencia(entity);
        toPendenciaEntity(entity, dto);
        regras.auditar(securityPermissionService.resolve(request), entity.bam, entity.data, "PENDENCIA_ATUALIZADA", antes + " → " + descreverPendencia(entity));
        return Response.ok(toPendenciaDto(entity)).build();
    }

    @POST
    @Path("/plantoes")
    @Transactional
    public Response criarPlantao(BalancoHidricoPlantao dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        if (dto.data.isAfter(LocalDate.now())) return badRequest("Nao e possivel fechar um plantao futuro.");
        regras.exigirAberto(dto.bam, dto.data);

        // Totais e autoria sempre do servidor: a tela pode estar aberta em outra data.
        Movimento mov = movimento(dto.bam);
        Map<String, Object> saldos = mov.saldos(dto.data);
        dto.totalEntradasMl = mov.totalEntradas(dto.data);
        dto.totalSaidasMl = mov.totalSaidas(dto.data);
        dto.saldoHidricoMl = asDouble(saldos.get("saldoDiaMl"));
        dto.diureseTotalMl = mov.totalDiurese(dto.data);
        dto.saldoTransportadoMl = asDouble(saldos.get("saldoAcumuladoMl"));
        dto.inicioPlantao = dto.data.atTime(8, 0);
        dto.fimPlantao = dto.data.plusDays(1).atTime(8, 0);
        dto.statusFechamento = "FECHADO";
        AuthenticatedUser user = securityPermissionService.resolve(request);
        if (user != null) {
            dto.profissional = user.nome();
            dto.matricula = user.matricula();
        }
        dto.persist();
        regras.auditar(user, dto.bam, dto.data, "FECHAMENTO_PLANTAO",
            "entradas " + dto.totalEntradasMl + " ml, saídas " + dto.totalSaidasMl + " ml, saldo " + dto.saldoHidricoMl
                + " ml, diurese " + dto.diureseTotalMl + " ml, acumulado " + dto.saldoTransportadoMl
                + " ml · resumo: " + BalancoHidricoRegraService.valor(dto.resumoPlantao));
        return Response.status(Response.Status.CREATED).entity(dto).build();
    }

    @POST
    @Path("/plantoes/desbloquear")
    @Transactional
    public Response desbloquearPlantao(DesbloqueioDto dto, @Context ContainerRequestContext request) {
        AuthenticatedUser user = securityPermissionService.resolve(request);
        if (user == null || !user.hasPermission("kadm")) {
            return Response.status(Response.Status.FORBIDDEN).entity(erro("Somente administrador pode desbloquear uma data fechada.")).build();
        }
        if (isBlank(dto.justificativa)) return badRequest("A justificativa do desbloqueio e obrigatoria.");
        if (isBlank(dto.bam) || dto.data == null || isBlank(dto.plantaoUuid) || isBlank(dto.senhaAdm)) {
            return badRequest("BAM, data, fechamento e senha administrativa sao obrigatorios.");
        }
        if (senhaAdminConfigurada.isPresent()
            && !senhaAdminConfigurada.get().isBlank()
            && !senhaAdminConfigurada.get().equals(dto.senhaAdm)) {
            return Response.status(Response.Status.FORBIDDEN).entity(erro("Senha administrativa invalida.")).build();
        }
        BalancoHidricoPlantao plantao = BalancoHidricoPlantao.findById(dto.plantaoUuid);
        if (plantao == null) return Response.status(Response.Status.NOT_FOUND).entity(erro("Fechamento nao encontrado.")).build();
        plantao.statusFechamento = "DESBLOQUEADO";
        plantao.desbloqueadoEm = LocalDateTime.now();
        plantao.desbloqueadoPor = user.nome();
        plantao.justificativaDesbloqueio = dto.justificativa;

        regras.auditar(user, plantao.bam, plantao.data, "DESBLOQUEIO_PLANTAO",
            "fechamento de " + plantao.profissional + " em " + plantao.criadoEm
                + " · justificativa: " + BalancoHidricoRegraService.valor(dto.justificativa));

        Map<String, Object> payload = new HashMap<>();
        payload.put("plantoes", BalancoHidricoPlantao.list("bam = ?1 and data = ?2 order by criadoEm desc", dto.bam, dto.data));
        payload.put("eventos", BalancoHidricoAuditoria.list("bam = ?1 and data = ?2 order by criadoEm desc", dto.bam, dto.data));
        return Response.ok(payload).build();
    }

    /**
     * Resumo leve para a lista de pacientes da tela: saldo do dia, último registro,
     * pendências abertas e plantões fechados. Poucas consultas para todos os BAMs
     * (sem uma chamada por paciente). Só leitura.
     */
    @POST
    @Path("/resumo-lista")
    public Response resumoLista(ResumoListaDto dto) {
        LocalDate data = dto == null ? null : parseData(dto.data);
        if (dto == null || dto.bams == null || data == null) return badRequest("BAMs e data sao obrigatorios.");
        List<String> bams = dto.bams.stream()
            .filter(b -> !isBlank(b))
            .map(String::trim)
            .distinct()
            .limit(400)
            .toList();
        Map<String, Map<String, Object>> resumo = new HashMap<>();
        if (bams.isEmpty()) return Response.ok(resumo).build();

        for (String bam : bams) {
            Map<String, Object> item = new HashMap<>();
            item.put("entradasDiaMl", 0d);
            item.put("saidasDiaMl", 0d);
            item.put("saldoDiaMl", 0d);
            item.put("ultimoRegistro", "");
            item.put("pendenciasAbertas", 0);
            item.put("plantoesFechados", new java.util.ArrayList<String>());
            resumo.put(bam, item);
        }

        String ontem = data.minusDays(1).toString();
        String amanha = data.plusDays(1).toString();
        List<BalancoHidricoEntrada> entradas = BalancoHidricoEntrada.list(
            "bam in ?1 AND cast(dataRegistro as date) >= cast(?2 as date) AND cast(dataRegistro as date) <= cast(?3 as date)",
            bams, ontem, amanha);
        List<BalancoHidricoSaida> saidas = BalancoHidricoSaida.list(
            "bam in ?1 AND cast(dataRegistro as date) >= cast(?2 as date) AND cast(dataRegistro as date) <= cast(?3 as date)",
            bams, ontem, amanha);

        for (BalancoHidricoEntrada e : entradas) {
            acumularLancamento(resumo.get(e.getBam()), "entradasDiaMl", e.getVolumeMl(), e.getDataRegistro(), e.getHora(), data);
        }
        for (BalancoHidricoSaida s : saidas) {
            acumularLancamento(resumo.get(s.getBam()), "saidasDiaMl", s.getVolumeMl(), s.getDataRegistro(), s.getHora(), data);
        }
        resumo.values().forEach(item ->
            item.put("saldoDiaMl", asDouble(item.get("entradasDiaMl")) - asDouble(item.get("saidasDiaMl"))));

        List<BalancoHidricoPendencia> pendencias = BalancoHidricoPendencia.list(
            "bam in ?1 and data = ?2 and (status is null or status not in ('RESOLVIDA', 'CANCELADA'))", bams, data);
        for (BalancoHidricoPendencia p : pendencias) {
            Map<String, Object> item = resumo.get(p.bam);
            if (item != null) item.put("pendenciasAbertas", ((Integer) item.get("pendenciasAbertas")) + 1);
        }

        List<BalancoHidricoPlantao> plantoes = BalancoHidricoPlantao.list(
            "bam in ?1 and data = ?2 and (statusFechamento is null or statusFechamento <> 'DESBLOQUEADO')", bams, data);
        for (BalancoHidricoPlantao p : plantoes) {
            Map<String, Object> item = resumo.get(p.bam);
            if (item == null || isBlank(p.turno)) continue;
            @SuppressWarnings("unchecked")
            List<String> turnos = (List<String>) item.get("plantoesFechados");
            if (!turnos.contains(p.turno)) turnos.add(p.turno);
        }
        return Response.ok(resumo).build();
    }

    /** Soma o volume se for da folha pedida (08h às 07h59) e guarda o lançamento mais recente (yyyy-MM-ddTHH:mm). */
    private void acumularLancamento(Map<String, Object> item, String campo, double volume, String dataRegistro, String hora, LocalDate competencia) {
        if (item == null || isBlank(dataRegistro)) return;
        String dia = dataRegistro.trim().replace('/', '-');
        if (dia.length() >= 10) dia = dia.substring(0, 10);
        if (competencia.equals(BalancoHidricoDia.competencia(dataRegistro, hora))) item.put(campo, asDouble(item.get(campo)) + volume);
        String horaOk = !isBlank(hora) && hora.trim().matches("\\d{2}:\\d{2}.*") ? hora.trim().substring(0, 5) : "00:00";
        String momento = dia + "T" + horaOk;
        if (momento.compareTo(String.valueOf(item.get("ultimoRegistro"))) > 0) item.put("ultimoRegistro", momento);
    }

    @POST
    @Path("/auditoria")
    @Transactional
    public Response registrarAuditoria(BalancoHidricoAuditoria dto, @Context ContainerRequestContext request) {
        Response erro = validarBase(dto.bam, dto.data);
        if (erro != null) return erro;
        // Autoria sempre da sessão, nunca do que a tela mandou.
        AuthenticatedUser user = securityPermissionService.resolve(request);
        if (user != null) {
            dto.profissional = user.nome();
            dto.matricula = user.matricula();
            dto.unidade = user.unidade();
        }
        dto.criadoEm = null;
        dto.persist();
        return Response.status(Response.Status.CREATED).entity(dto).build();
    }

    private void auditarAnotacao(ContainerRequestContext request, BalancoHidricoAnotacaoEnfermagem nova, String diurnoAntes, String noturnoAntes) {
        regras.auditar(securityPermissionService.resolve(request), nova.bam, nova.data, "ANOTACAO_ENFERMAGEM_GRAVADA",
            "diurno: " + BalancoHidricoRegraService.valor(diurnoAntes) + " → " + BalancoHidricoRegraService.valor(nova.diurno)
                + " · noturno: " + BalancoHidricoRegraService.valor(noturnoAntes) + " → " + BalancoHidricoRegraService.valor(nova.noturno));
    }

    private String descreverPendencia(BalancoHidricoPendencia p) {
        return BalancoHidricoRegraService.valor(p.descricao) + " [" + p.status + ", " + p.prioridade + ", para " + p.destinatario + "]"
            + (isBlank(p.ultimaResposta) ? "" : " resposta: " + BalancoHidricoRegraService.valor(p.ultimaResposta));
    }

    private BalancoHidricoAnotacaoEnfermagem anotacaoDoDia(String bam, LocalDate data) {
        return BalancoHidricoAnotacaoEnfermagem.find("bam = ?1 and data = ?2 order by atualizadoEm desc", bam, data).firstResult();
    }

    private List<Map<String, Object>> pendenciasDto(String bam, LocalDate data) {
        List<BalancoHidricoPendencia> pendencias = BalancoHidricoPendencia.list("bam = ?1 and data = ?2 order by criadoEm desc", bam, data);
        return pendencias.stream().map(this::toPendenciaDto).toList();
    }

    private Map<String, Object> saldoPayload(Double valor, LocalDate dataOrigem, String uuidOrigem) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("valorMl", valor == null ? 0d : valor);
        payload.put("dataOrigem", dataOrigem == null ? "" : dataOrigem.toString());
        payload.put("uuidOrigem", uuidOrigem == null ? "" : uuidOrigem);
        return payload;
    }

    private Movimento movimento(String bam) {
        return new Movimento(
            BalancoHidricoEntrada.list("bam = ?1 order by dataRegistro, hora", bam),
            BalancoHidricoSaida.list("bam = ?1 order by dataRegistro, hora", bam));
    }

    /** Pesos medidos nesta internação, do mais antigo ao mais recente (repetição do mesmo valor é omitida). */
    private List<Map<String, Object>> pesosRegistrados(String bam) {
        int numero;
        try {
            numero = Integer.parseInt(bam.trim());
        } catch (NumberFormatException e) {
            return Collections.emptyList();
        }
        List<PrescricaoContinuacao> registros = PrescricaoContinuacao.list("bam = ?1 and peso2 > 0", numero);
        List<Map<String, Object>> pesos = new java.util.ArrayList<>();
        registros.stream()
            .filter(r -> BalancoHidricoDia.parse(r.getData()) != null)
            .sorted(java.util.Comparator.comparing(r -> BalancoHidricoDia.parse(r.getData()) + " " + r.getHora()))
            .forEach(r -> {
                if (!pesos.isEmpty() && asDouble(pesos.get(pesos.size() - 1).get("pesoKg")) == r.getPeso2()) return;
                pesos.add(Map.of("data", BalancoHidricoDia.parse(r.getData()).toString(), "pesoKg", r.getPeso2()));
            });
        return pesos;
    }

    /** Lançamentos da internação inteira: todo saldo sai daqui, sem depender de fechamento anterior. */
    private final class Movimento {
        private final List<BalancoHidricoEntrada> entradas;
        private final List<BalancoHidricoSaida> saidas;

        Movimento(List<BalancoHidricoEntrada> entradas, List<BalancoHidricoSaida> saidas) {
            this.entradas = entradas;
            this.saidas = saidas;
        }

        private LocalDate dia(BalancoHidricoEntrada e) {
            return BalancoHidricoDia.competencia(e.getDataRegistro(), e.getHora());
        }

        private LocalDate dia(BalancoHidricoSaida s) {
            return BalancoHidricoDia.competencia(s.getDataRegistro(), s.getHora());
        }

        List<BalancoHidricoEntrada> entradasDe(LocalDate data) {
            return entradas.stream().filter(e -> data.equals(dia(e))).toList();
        }

        List<BalancoHidricoSaida> saidasDe(LocalDate data) {
            return saidas.stream().filter(s -> data.equals(dia(s))).toList();
        }

        double totalEntradas(LocalDate data) {
            return entradasDe(data).stream().mapToDouble(BalancoHidricoEntrada::getVolumeMl).sum();
        }

        double totalSaidas(LocalDate data) {
            return saidasDe(data).stream().mapToDouble(BalancoHidricoSaida::getVolumeMl).sum();
        }

        double totalDiurese(LocalDate data) {
            return saidasDe(data).stream().filter(s -> BalancoHidricoDia.ehUrina(s.getTipo()))
                .mapToDouble(BalancoHidricoSaida::getVolumeMl).sum();
        }

        List<Map<String, Object>> diureseDesde(LocalDate inicio, LocalDate fim) {
            return saidas.stream()
                .filter(s -> BalancoHidricoDia.ehUrina(s.getTipo()) && !isBlank(s.getHora()))
                .filter(s -> dia(s) != null && !dia(s).isBefore(inicio) && !dia(s).isAfter(fim))
                .map(s -> Map.<String, Object>of(
                    "momento", BalancoHidricoDia.parse(s.getDataRegistro()) + "T" + s.getHora(),
                    "volumeMl", s.getVolumeMl()))
                .toList();
        }

        /** data -> [entradas, saídas, diurese] */
        private TreeMap<LocalDate, double[]> porDia() {
            return BalancoHidricoDia.somarPorDia(
                entradas.stream().map(e -> new BalancoHidricoDia.Lancamento(e.getDataRegistro(), e.getHora(), e.getTipo(), e.getVolumeMl())).toList(),
                saidas.stream().map(s -> new BalancoHidricoDia.Lancamento(s.getDataRegistro(), s.getHora(), s.getTipo(), s.getVolumeMl())).toList());
        }

        List<Map<String, Object>> evolucao(LocalDate ate) {
            List<Map<String, Object>> linhas = new java.util.ArrayList<>();
            double acumulado = 0d;
            for (Map.Entry<LocalDate, double[]> d : porDia().headMap(ate, true).entrySet()) {
                double[] t = d.getValue();
                acumulado += t[0] - t[1];
                linhas.add(Map.of("data", d.getKey().toString(), "entradasMl", t[0], "saidasMl", t[1],
                    "diureseMl", t[2], "saldoMl", t[0] - t[1], "acumuladoMl", acumulado));
            }
            return linhas;
        }

        Map<String, Object> saldoAnterior(LocalDate data) {
            List<Map<String, Object>> anteriores = evolucao(data.minusDays(1));
            if (anteriores.isEmpty()) return saldoPayload(0d, null, null);
            Map<String, Object> ultimo = anteriores.get(anteriores.size() - 1);
            return saldoPayload(asDouble(ultimo.get("acumuladoMl")), LocalDate.parse(String.valueOf(ultimo.get("data"))), null);
        }

        Map<String, Object> saldos(LocalDate data) {
            double anterior = asDouble(saldoAnterior(data).get("valorMl"));
            double dia = totalEntradas(data) - totalSaidas(data);
            Map<String, Object> payload = new HashMap<>();
            payload.put("saldoAnteriorMl", anterior);
            payload.put("saldoDiaMl", dia);
            payload.put("saldoAcumuladoMl", anterior + dia);
            return payload;
        }
    }

    private double asDouble(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        try {
            return value == null ? 0d : Double.parseDouble(String.valueOf(value).replace(",", "."));
        } catch (Exception e) {
            return 0d;
        }
    }

    private BalancoHidricoPendencia toPendenciaEntity(BalancoHidricoPendencia entity, PendenciaDto dto) {
        entity.uuid = dto.uuid;
        entity.bam = dto.bam;
        entity.data = dto.data;
        entity.prioridade = dto.prioridade;
        entity.status = dto.status;
        entity.destinatario = dto.destinatario;
        entity.descricao = dto.descricao;
        entity.responsavel = dto.responsavel;
        entity.matricula = dto.matricula;
        entity.turno = dto.turno;
        entity.ultimaResposta = dto.ultimaResposta;
        entity.respondidoPor = dto.respondidoPor;
        entity.resolvidoPor = dto.resolvidoPor;
        entity.resolvidoEm = dto.resolvidoEm;
        entity.respostasJson = writeJson(dto.respostas);
        return entity;
    }

    private Map<String, Object> toPendenciaDto(BalancoHidricoPendencia entity) {
        Map<String, Object> dto = mapper.convertValue(entity, new TypeReference<Map<String, Object>>() {});
        dto.remove("respostasJson");
        dto.put("respostas", readJsonList(entity.respostasJson));
        return dto;
    }

    private String writeJson(Object value) {
        try {
            return value == null ? "[]" : mapper.writeValueAsString(value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<Map<String, Object>> readJsonList(String value) {
        try {
            if (isBlank(value)) return Collections.emptyList();
            return mapper.readValue(value, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private Response validarBase(String bam, LocalDate data) {
        if (isBlank(bam) || data == null) return badRequest("BAM e data sao obrigatorios.");
        return null;
    }

    private LocalDate parseData(String data) {
        try {
            return isBlank(data) ? null : LocalDate.parse(data.substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private Response badRequest(String mensagem) {
        return Response.status(Response.Status.BAD_REQUEST).entity(erro(mensagem)).build();
    }

    private Map<String, String> erro(String mensagem) {
        Map<String, String> erro = new HashMap<>();
        erro.put("message", mensagem);
        return erro;
    }

    public static class PendenciaDto {
        public String uuid;
        public String bam;
        public LocalDate data;
        public String prioridade;
        public String status;
        public String destinatario;
        public String descricao;
        public String responsavel;
        public String matricula;
        public String turno;
        public List<Map<String, Object>> respostas;
        public String ultimaResposta;
        public String respondidoPor;
        public String resolvidoPor;
        public LocalDateTime resolvidoEm;
    }

    public static class PesoDto {
        public int bam;
        public Double pesoKg;
        public String origem;
    }

    public static class ResumoListaDto {
        public List<String> bams;
        public String data;
    }

    public static class DesbloqueioDto {
        public String bam;
        public LocalDate data;
        public String plantaoUuid;
        public String senhaAdm;
        public String justificativa;
        public String profissional;
        public String matricula;
        public String destino;
    }
}
