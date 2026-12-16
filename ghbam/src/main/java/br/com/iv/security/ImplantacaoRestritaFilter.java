package br.com.iv.security;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.jboss.logging.Logger;

import br.com.iv.service.ImplantacaoAcessoService;
import br.com.iv.service.ImplantacaoAcessoService.Acesso;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

/**
 * Conta de implantação (matrícula numérica listada em implantacao_acesso, V287): vencida não faz nada; válida só escreve em "implantacao/*",
 * na troca de sessão ("auth/*"), na reconfirmação de senha e no log de auditoria. Leituras seguem o RBAC,
 * que já nega tudo porque a conta não tem permissão alguma. Roda depois do RBAC (precisa do ghbam.user).
 */
@Provider
@Priority(Priorities.AUTHORIZATION + 10)
public class ImplantacaoRestritaFilter implements ContainerRequestFilter {

	private static final Logger LOG = Logger.getLogger(ImplantacaoRestritaFilter.class);
	private static final Set<String> ESCRITA = Set.of("POST", "PUT", "PATCH", "DELETE");

	@Inject
	ImplantacaoAcessoService service;

	@Override
	public void filter(ContainerRequestContext ctx) {
		if (!(ctx.getProperty("ghbam.user") instanceof AuthenticatedUser user) || user.matricula() == null) {
			return;
		}
		Optional<Acesso> acesso = service.buscar(user.matricula());
		if (acesso.isEmpty()) {
			return; // conta comum
		}
		String caminho = ctx.getUriInfo().getPath().replaceAll("^/+", "").replaceFirst("^api/", "");
		if (acesso.get().vencido()) {
			negar(ctx, Response.Status.UNAUTHORIZED, "O acesso de implantação venceu. Peça ao superusuário um novo cadastro de acesso.");
			return;
		}
		if (!ESCRITA.contains(ctx.getMethod())) {
			return;
		}
		boolean permitido = caminho.equals("implantacao") || caminho.startsWith("implantacao/")
				|| caminho.startsWith("auth/") || caminho.equals("servidor/validar-credencial") || caminho.equals("log")
				|| caminho.equals("usuarios-conectados/heartbeat") || caminho.equals("usuarios-conectados/logoff");
		if (!permitido) {
			LOG.warnf("[IMPLANTACAO] %s tentou %s %s", user.matricula(), ctx.getMethod(), caminho);
			negar(ctx, Response.Status.FORBIDDEN, "O acesso de implantação só pode criar o administrativo da unidade.");
		}
	}

	private static void negar(ContainerRequestContext ctx, Response.Status status, String mensagem) {
		ctx.abortWith(Response.status(status).type(MediaType.APPLICATION_JSON)
				.entity(Map.of("codigo", "IMPLANTACAO_RESTRITA", "mensagem", mensagem)).build());
	}
}
