package br.com.iv.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.util.List;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.LocalCenso;
import br.com.iv.entity.Log;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;

@Path("log")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class LogController {
	private static final DateTimeFormatter HORA_LOG = DateTimeFormatter.ofPattern("HH:mm");
	private static final ZoneId ZONA_LOG = ZoneId.of("America/Sao_Paulo");

	@Inject
	LogService logService;

	@Inject
	br.com.iv.security.SecurityPermissionService securityPermissionService;

	/**
	 * Cada unidade so ve o log dela: a unidade vem da sessao (claim do JWT, a unidade em que a pessoa esta
	 * logada agora), nunca do endereco da requisicao. Quem trabalha em mais de uma unidade ve, em cada
	 * sessao, so o que aconteceu naquela unidade. Sem token, cai na unidade do cadastro.
	 */
	private String unidadeDoLeitor(ContainerRequestContext requestContext) {
		String unidade = securityPermissionService.unidadeDaSessao(requestContext);
		if (unidade == null || unidade.isBlank()) {
			Object valor = requestContext.getProperty("ghbam.user");
			AuthenticatedUser user = valor instanceof AuthenticatedUser a ? a : securityPermissionService.resolve(requestContext);
			unidade = user == null || user.unidade() == null ? "" : user.unidade();
		}
		int separador = unidade.indexOf(':');
		return (separador >= 0 ? unidade.substring(0, separador) : unidade).trim();
	}

	private static Response semUnidade() {
		return Response.status(Response.Status.FORBIDDEN)
				.entity(java.util.Map.of("erro", "Unidade da sessão não identificada para consultar os logs."))
				.build();
	}

	@GET
	public Response listarLog(@Context ContainerRequestContext requestContext) {
		String unidade = unidadeDoLeitor(requestContext);
		if (unidade.isBlank()) return semUnidade();
		// Antes devolvia o log de todas as unidades; agora so os 400 mais recentes da unidade da sessao.
		return Response.ok(logService.filtarPorLog("nda.", unidade)).build();
	}
	
	@GET
	@Path("/data/{data}/unidade/{unidade}")
	public Response xlistarlogData(@PathParam("data") String data, @PathParam("unidade") String unidadeInformada,
			@Context ContainerRequestContext requestContext) {
		String unidade = unidadeDoLeitor(requestContext);
		if (unidade.isBlank()) return semUnidade();
		try {
			LocalDate dataFiltro = LocalDate.parse(data);
			List<Log> cbo = logService.filtarPorLogData(dataFiltro, unidade);
			return Response.ok(cbo).build();
		} catch (DateTimeParseException e) {
			return Response.status(Response.Status.BAD_REQUEST)
					.entity(java.util.Map.of("erro", "Informe a data no formato AAAA-MM-DD."))
					.build();
		}
	}
	
	@Inject
	br.com.iv.repository.ServidorRepository servidorRepository;

	/**
	 * Foto de quem aparece no log (tela Logs do Sistema). Só a imagem, pela matrícula; mesmas permissões de quem lê o log.
	 * 404 quando o servidor não tem foto: a tela mostra as iniciais.
	 */
	@GET
	@Path("/foto/{matricula}")
	@Produces("image/jpeg")
	public Response fotoDoUsuario(@PathParam("matricula") String matricula) {
		String m = matricula == null ? "" : matricula.trim();
		if (m.isEmpty() || m.length() > 20) return Response.status(Response.Status.NOT_FOUND).build();
		br.com.iv.entity.Servidor servidor = servidorRepository.localizarMatricula(m);
		String foto = servidor == null ? null : servidor.getFoto();
		// Sem foto não é erro: 204 (o front mostra as iniciais) em vez de 404 vermelho no console.
		if (foto == null || foto.isBlank()) return Response.noContent().build();
		String base64 = foto.trim();
		int virgula = base64.indexOf(',');
		if (virgula >= 0 && virgula < base64.length() - 1) base64 = base64.substring(virgula + 1);
		try {
			byte[] bytes = java.util.Base64.getDecoder().decode(base64.replaceAll("\\s+", ""));
			return Response.ok(bytes).header("Cache-Control", "private, max-age=3600").build();
		} catch (IllegalArgumentException e) {
			return Response.status(Response.Status.NOT_FOUND).build();
		}
	}

	/**
	 * Prefixo profissional de quem aparece no log ("Dr(a).", "Enf.", "Téc."...), pelo cargo do cadastro;
	 * cargo genérico (ex.: SERVIDOR) cai no CBO. Sem prefixo conhecido devolve vazio.
	 */
	@GET
	@Path("/prefixo/{matricula}")
	public Response prefixoDoUsuario(@PathParam("matricula") String matricula) {
		String m = matricula == null ? "" : matricula.trim();
		if (m.isEmpty() || m.length() > 20) return Response.ok(java.util.Map.of("prefixo", "")).build();
		br.com.iv.entity.Servidor servidor = servidorRepository.localizarMatricula(m);
		String prefixo = servidor == null ? null : br.com.iv.service.ChamadaService.prefixoProfissional(servidor.getCargo());
		if (prefixo == null && servidor != null) {
			String cbo = servidor.getCbo() == null ? "" : servidor.getCbo().replaceAll("\\D", "");
			if (cbo.startsWith("2235")) prefixo = "Enf.";
			else if (cbo.startsWith("3222")) prefixo = "Téc.";
			else if (cbo.startsWith("225") || cbo.startsWith("2232")) prefixo = "Dr(a).";
		}
		return Response.ok(java.util.Map.of("prefixo", prefixo == null ? "" : prefixo))
				.header("Cache-Control", "private, max-age=3600").build();
	}

	@GET
	@Path("/pesquisa/{pesquisa}/unidade/{unidade}")
	public Response xlistarLog(@PathParam("pesquisa") String pesquisa, @PathParam("unidade") String unidadeInformada,
			@Context ContainerRequestContext requestContext) {
		String unidade = unidadeDoLeitor(requestContext);
		if (unidade.isBlank()) return semUnidade();
		List<Log> cbo =  logService.filtarPorLog(pesquisa, unidade);
		return Response.ok(cbo).build();
	}

	@POST
	public Response salvarLog(LogDto dto, @Context ContainerRequestContext requestContext) {
		if (dto == null) {
			return Response.status(Response.Status.BAD_REQUEST)
					.entity("{\"erro\":\"Corpo da requisição é obrigatório\"}").build();
		}
		if (isHeartbeat(dto.getEvento())) return Response.noContent().build();
		enriquecerAutoria(dto, requestContext);
		Log log = logService.salvarLog(dto);
		return Response.ok(log).status(201).build();
	}

	@POST
	@jakarta.ws.rs.Path("async")
	public Response salvarLogAsync(LogDto dto, @Context ContainerRequestContext requestContext) {
		if (dto == null) {
			return Response.status(Response.Status.BAD_REQUEST)
					.entity("{\"erro\":\"Corpo da requisição é obrigatório\"}").build();
		}
		if (isHeartbeat(dto.getEvento())) return Response.noContent().build();
		enriquecerAutoria(dto, requestContext);
		Log log = logService.salvarLogAsync(dto);
		return Response.accepted(log).build();
	}

	private boolean isHeartbeat(String evento) {
		String texto = String.valueOf(evento == null ? "" : evento).toLowerCase();
		return texto.contains("heartbeat") || texto.contains("heart-beat")
				|| texto.contains("usuarios-conectados/heartbeat");
	}

	private void enriquecerAutoria(LogDto dto, ContainerRequestContext requestContext) {
		LocalDateTime agora = LocalDateTime.now(ZONA_LOG);
		dto.setData(agora.toLocalDate());
		dto.setHora(agora.format(HORA_LOG));
		Object valor = requestContext == null ? null : requestContext.getProperty("ghbam.user");
		if (!(valor instanceof AuthenticatedUser user) || user.matricula() == null || user.matricula().isBlank()) return;
		String evento = dto.getEvento() == null ? "" : dto.getEvento().trim();
		String nome = user.nome() == null || user.nome().isBlank() ? "Usuario autenticado" : user.nome().trim();
		String cargo = user.cargo() == null ? "" : user.cargo().trim();
		String tela = br.com.iv.security.AuditRequestFilter.telaDoCabecalho(
				requestContext.getHeaderString(br.com.iv.security.AuditRequestFilter.CABECALHO_TELA));
		dto.setEvento("usuario=" + nome + " | matricula=" + user.matricula()
				+ (cargo.isBlank() ? "" : " | cargo=" + cargo)
				+ (tela.isBlank() ? "" : " | tela=" + tela)
				+ " | acao=" + (evento.isBlank() ? "acao nao informada" : evento));
		// Unidade em que a sessao esta aberta (claim do JWT, muda na troca de unidade).
		// user.unidade() e a unidade do cadastro: quem trabalha em mais de uma unidade
		// aparecia no log da unidade de cadastro em vez da unidade onde agiu.
		String unidadeSessao = securityPermissionService.unidadeDaSessao(requestContext);
		dto.setUnidade(unidadeSessao.isBlank() ? user.unidade() : unidadeSessao);
	}
	}
