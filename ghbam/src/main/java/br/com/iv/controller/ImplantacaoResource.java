package br.com.iv.controller;

import java.util.Map;

import org.jboss.logging.Logger;

import br.com.iv.entity.Servidor;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.ImplantacaoAcessoService;
import br.com.iv.service.ImplantacaoAcessoService.Acesso;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Única rota que a conta de implantação (matrícula numérica gerada com a unidade) consegue usar para escrever: cria o administrativo da
 * unidade dela e some junto com a própria conta. Contas comuns recebem 403.
 */
@Path("implantacao")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class ImplantacaoResource {

	private static final Logger LOG = Logger.getLogger(ImplantacaoResource.class);

	@Inject
	ImplantacaoAcessoService service;

	/** O front pergunta depois do login se a sessão é de uma conta de implantação (a matrícula é só número). */
	@GET
	@Path("situacao")
	public Response situacao(@Context ContainerRequestContext ctx) {
		AuthenticatedUser logado = ctx.getProperty("ghbam.user") instanceof AuthenticatedUser u ? u : null;
		Acesso acesso = logado == null ? null : service.buscar(logado.matricula()).orElse(null);
		if (acesso == null || acesso.vencido()) {
			return Response.ok(Map.of("implantacao", false)).build();
		}
		return Response.ok(Map.of("implantacao", true, "unidade", acesso.sigla(), "expiraEm", acesso.expiraEm().toString())).build();
	}

	@POST
	@Path("administrador")
	public Response criarAdministrador(Map<String, String> corpo, @Context ContainerRequestContext ctx) {
		AuthenticatedUser logado = ctx.getProperty("ghbam.user") instanceof AuthenticatedUser u ? u : null;
		Acesso acesso = logado == null ? null : service.buscar(logado.matricula()).orElse(null);
		if (acesso == null || acesso.vencido()) {
			return Response.status(Response.Status.FORBIDDEN)
					.entity(Map.of("mensagem", "Esta função é exclusiva do acesso de implantação de uma unidade nova.")).build();
		}
		if (corpo == null) {
			return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("mensagem", "Corpo da requisição não recebido.")).build();
		}
		try {
			Servidor admin = service.criarAdministrador(acesso, corpo);
			return Response.status(Response.Status.CREATED)
					.entity(Map.of("matricula", admin.getMatricula(), "unidade", acesso.sigla(), "acessoApagado", true)).build();
		} catch (IllegalArgumentException e) {
			return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("mensagem", e.getMessage())).build();
		} catch (IllegalStateException e) {
			return Response.status(Response.Status.CONFLICT).entity(Map.of("mensagem", e.getMessage())).build();
		} catch (RuntimeException e) {
			LOG.errorf("Falha ao criar administrador pelo acesso %s: %s", acesso.matricula(), e.toString());
			return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
					.entity(Map.of("mensagem", "Não foi possível criar o administrativo. O acesso de implantação continua válido.")).build();
		}
	}
}
