package br.com.iv.controller;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.jboss.logging.Logger;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.LogService;
import br.com.iv.util.UsuarioConectado;
import br.com.iv.util.UsuariosConectadosUtil;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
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

/**
 * Suporte remoto (GhbamDesk): cadastro do ID das máquinas, pedido de autorização ao usuário e registro de cada acesso.
 *
 * Regras:
 * - Administrador (kadm + psuporteremoto, V300) mexe SOMENTE nas máquinas da unidade em que está logado (unidade do token).
 * - Fluxo normal: o administrador escolhe um usuário online da unidade, o sistema pergunta a ele; só com "Permitir"
 *   o ID é liberado (uma vez, por 10 minutos). A pergunta vale 3 minutos.
 * - Emergência: o administrador entra sem a autorização, com justificativa obrigatória.
 * - Tudo (cadastro, pedido, permissão, negação, conexão, emergência) vai para o log da unidade.
 * - "suporte-remoto/minhas" é de qualquer usuário autenticado: ele só vê e responde pedidos dirigidos a si.
 */
@Path("suporte-remoto")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class SuporteRemotoResource {
	private static final Logger LOG = Logger.getLogger(SuporteRemotoResource.class);
	private static final DateTimeFormatter HORA_LOG = DateTimeFormatter.ofPattern("HH:mm");
	private static final Pattern ID_RUSTDESK = Pattern.compile("^[0-9A-Za-z]{6,16}$");
	private static final String VALIDADE_PERGUNTA = "now() - interval '3 minutes'";
	private static final String VALIDADE_AUTORIZACAO = "now() - interval '10 minutes'";
	private static final String COLUNAS = "id, unidade, setor, descricao, rustdesk_id, observacao";

	@Inject EntityManager em;
	@Inject SecurityPermissionService securityPermissionService;
	@Inject LogService logService;
	@Inject br.com.iv.service.SuporteRemotoCryptoService cofre;

	/** Senha de acesso sem perguntar definida no RustDesk do computador (provisionamento da TI). */
	public static class SenhaDto {
		public String rustdeskId;
		public String senha;
	}

	private static final Pattern SENHA_RUSTDESK = Pattern.compile("^[0-9A-Za-z]{12,64}$");
	@Context ContainerRequestContext requestContext;

	public static class MaquinaDto {
		public String setor;
		public String descricao;
		public String rustdeskId;
		public String observacao;
		/** Só no "meu ID": nome e IP do computador, informados pelo agente (endereço para preparar o acesso). */
		public String computador;
		public String ip;
	}

	private static final Pattern NOME_COMPUTADOR = Pattern.compile("^[A-Za-z0-9._-]{1,63}$");
	private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

	private static String ouNulo(String v, Pattern p) {
		String t = texto(v);
		return p.matcher(t).matches() ? t : null;
	}

	public static class SolicitacaoDto {
		public Long maquinaId;
		public String alvoMatricula;
		public String motivo;
	}

	public static class ConectarDto {
		public Long solicitacaoId;
		public boolean emergencia;
		public String motivo;
	}

	public static class RespostaDto {
		public boolean permitir;
	}

	private record Sessao(String unidade, String matricula, String nome) {}

	private static String texto(Object v) {
		return v == null ? "" : String.valueOf(v).trim();
	}

	private static String corta(String v, int max) {
		return v.length() > max ? v.substring(0, max) : v;
	}

	private static Response erro(Response.Status status, String mensagem) {
		return Response.status(status).entity(Map.of("erro", mensagem)).build();
	}

	/** Qualquer usuário logado, com unidade e matrícula do token. */
	private Sessao sessaoBase() {
		AuthenticatedUser u = securityPermissionService.resolve(requestContext);
		if (u == null || texto(u.matricula()).isBlank()) return null;
		String unidade = texto(securityPermissionService.unidadeDaSessao(requestContext));
		if (unidade.isBlank()) unidade = texto(u.unidade());
		unidade = unidade.split(":")[0].trim();
		if (unidade.isBlank()) return null;
		return new Sessao(unidade, u.matricula(), texto(u.nome()));
	}

	/** Administrativo (kadm) COM a permissão psuporteremoto; null se não tiver. */
	private Sessao sessaoAdmin() {
		AuthenticatedUser u = securityPermissionService.resolve(requestContext);
		if (u == null || !u.hasPermission("kadm") || !u.hasPermission("psuporteremoto")) return null;
		return sessaoBase();
	}

	private static Response semAcesso() {
		return erro(Response.Status.FORBIDDEN,
				"Somente o administrativo com a permissão \"Suporte remoto (GhbamDesk)\" pode usar este recurso.");
	}

	private static String limpaId(String v) {
		return texto(v).replaceAll("[\\s-]", "");
	}

	/** Valida e normaliza o corpo; devolve a mensagem de erro ou null se estiver válido. */
	private static String validar(MaquinaDto d) {
		if (d == null) return "Dados não informados.";
		d.descricao = texto(d.descricao);
		d.setor = texto(d.setor);
		d.observacao = texto(d.observacao);
		d.rustdeskId = limpaId(d.rustdeskId);
		if (d.descricao.length() < 3) return "Informe a descrição da máquina (ex.: Recepção 1).";
		if (d.descricao.length() > 120 || d.setor.length() > 80 || d.observacao.length() > 255) return "Algum campo está longo demais.";
		if (!ID_RUSTDESK.matcher(d.rustdeskId).matches()) return "O ID GhbamDesk deve ter de 6 a 16 letras ou números.";
		return null;
	}

	private static Map<String, Object> linha(Object[] r) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", ((Number) r[0]).longValue());
		m.put("setor", r[2] == null ? "" : r[2]);
		m.put("descricao", r[3]);
		m.put("rustdeskId", r[4]);
		m.put("observacao", r[5] == null ? "" : r[5]);
		return m;
	}

	/** Máquina ativa DA UNIDADE DA SESSÃO (null se não existe ou é de outra unidade). */
	private Object[] buscar(long id, Sessao s) {
		@SuppressWarnings("unchecked")
		List<Object[]> rs = em.createNativeQuery("SELECT " + COLUNAS
				+ " FROM suporte_remoto_maquina WHERE id = :id AND unidade = :u AND removido_em IS NULL")
				.setParameter("id", id).setParameter("u", s.unidade()).getResultList();
		return rs.isEmpty() ? null : rs.get(0);
	}

	private boolean idEmUso(String rustdeskId, Long exceto) {
		Number n = (Number) em.createNativeQuery("SELECT count(*) FROM suporte_remoto_maquina WHERE rustdesk_id = :r AND removido_em IS NULL AND id <> :id")
				.setParameter("r", rustdeskId).setParameter("id", exceto == null ? -1L : exceto).getSingleResult();
		return n.longValue() > 0;
	}

	// ---------------------------------------------------------------- cadastro das máquinas

	@GET
	public Response listar() {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		@SuppressWarnings("unchecked")
		List<Object[]> rs = em.createNativeQuery("SELECT " + COLUNAS
				+ " FROM suporte_remoto_maquina WHERE unidade = :u AND removido_em IS NULL ORDER BY setor, descricao")
				.setParameter("u", s.unidade()).getResultList();
		List<Map<String, Object>> itens = new ArrayList<>();
		for (Object[] r : rs) itens.add(linha(r));
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("unidade", s.unidade());
		out.put("itens", itens);
		return Response.ok(out).build();
	}

	@POST
	@Transactional
	public Response criar(MaquinaDto d) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		String msg = validar(d);
		if (msg != null) return erro(Response.Status.BAD_REQUEST, msg);
		if (idEmUso(d.rustdeskId, null)) return erro(Response.Status.CONFLICT, "Esse ID GhbamDesk já está cadastrado em outra máquina.");
		Number id = (Number) em.createNativeQuery(
				"INSERT INTO suporte_remoto_maquina (unidade, setor, descricao, rustdesk_id, observacao, criado_por)"
				+ " VALUES (:u, :s, :d, :r, :o, :p) RETURNING id")
				.setParameter("u", corta(s.unidade(), 20)).setParameter("s", d.setor.isBlank() ? null : d.setor)
				.setParameter("d", d.descricao).setParameter("r", d.rustdeskId)
				.setParameter("o", d.observacao.isBlank() ? null : d.observacao)
				.setParameter("p", corta(s.nome().isBlank() ? s.matricula() : s.nome() + " (" + s.matricula() + ")", 60))
				.getSingleResult();
		registrar(s, "CADASTRAR máquina " + d.descricao + " (GhbamDesk " + d.rustdeskId + ")");
		return Response.status(Response.Status.CREATED).entity(Map.of("id", id.longValue())).build();
	}

	@PUT
	@Path("/{id}")
	@Transactional
	public Response atualizar(@PathParam("id") long id, MaquinaDto d) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		String msg = validar(d);
		if (msg != null) return erro(Response.Status.BAD_REQUEST, msg);
		if (buscar(id, s) == null) return erro(Response.Status.NOT_FOUND, "Máquina não encontrada nesta unidade.");
		if (idEmUso(d.rustdeskId, id)) return erro(Response.Status.CONFLICT, "Esse ID GhbamDesk já está cadastrado em outra máquina.");
		em.createNativeQuery("UPDATE suporte_remoto_maquina SET setor = :s, descricao = :d, rustdesk_id = :r, observacao = :o WHERE id = :id AND unidade = :u")
				.setParameter("s", d.setor.isBlank() ? null : d.setor).setParameter("d", d.descricao)
				.setParameter("r", d.rustdeskId).setParameter("o", d.observacao.isBlank() ? null : d.observacao)
				.setParameter("id", id).setParameter("u", s.unidade()).executeUpdate();
		registrar(s, "ALTERAR máquina " + d.descricao + " (GhbamDesk " + d.rustdeskId + ")");
		return Response.noContent().build();
	}

	@DELETE
	@Path("/{id}")
	@Transactional
	public Response remover(@PathParam("id") long id) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		Object[] atual = buscar(id, s);
		if (atual == null) return erro(Response.Status.NOT_FOUND, "Máquina não encontrada nesta unidade.");
		em.createNativeQuery("UPDATE suporte_remoto_maquina SET removido_em = now() WHERE id = :id AND unidade = :u")
				.setParameter("id", id).setParameter("u", s.unidade()).executeUpdate();
		registrar(s, "REMOVER máquina " + texto(atual[3]) + " (GhbamDesk " + texto(atual[4]) + ")");
		return Response.noContent().build();
	}

	// ---------------------------------------------------------------- pedido de autorização (administrador)

	/** Usuários online na unidade da sessão (menos o próprio administrador): possíveis destinatários do pedido. */
	private Map<String, String> onlineDaUnidade(Sessao s) {
		Map<String, String> m = new LinkedHashMap<>();
		for (UsuarioConectado u : UsuariosConectadosUtil.listarUsuarios(s.unidade())) {
			String mat = texto(u.getMatricula());
			if (mat.isBlank() || mat.equalsIgnoreCase(s.matricula())) continue;
			m.putIfAbsent(mat.toUpperCase(), texto(u.getNome()).isBlank() ? "Matrícula " + mat : texto(u.getNome()));
		}
		return m;
	}

	/** Usuários online da unidade (menos o administrador), com foto e o ID GhbamDesk que cada um informou. */
	@GET
	@Path("/usuarios-online")
	public Response usuariosOnline() {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		Map<String, String> ids = new HashMap<>();
		try {
			@SuppressWarnings("unchecked")
			List<Object[]> rs = em.createNativeQuery("SELECT upper(matricula), rustdesk_id FROM suporte_remoto_id_usuario WHERE unidade = :u")
					.setParameter("u", s.unidade()).getResultList();
			for (Object[] r : rs) ids.put(texto(r[0]), texto(r[1]));
		} catch (RuntimeException e) {
			LOG.warnf("Tabela de ID por usuário indisponível: %s", e.getMessage());
		}
		Map<String, Map<String, Object>> porMatricula = new LinkedHashMap<>();
		for (UsuarioConectado u : UsuariosConectadosUtil.listarUsuarios(s.unidade())) {
			String mat = texto(u.getMatricula());
			if (mat.isBlank() || mat.equalsIgnoreCase(s.matricula())) continue;
			String chave = mat.toUpperCase();
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("matricula", chave);
			p.put("nome", texto(u.getNome()).isBlank() ? "Matrícula " + mat : texto(u.getNome()));
			p.put("cargo", texto(u.getCargo()));
			p.put("foto", texto(u.getFoto()));
			p.put("rustdeskId", ids.getOrDefault(chave, ""));
			porMatricula.putIfAbsent(chave, p);
		}
		return Response.ok(new ArrayList<>(porMatricula.values())).build();
	}

	@POST
	@Path("/solicitar")
	@Transactional
	public Response solicitar(SolicitacaoDto d) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		if (d == null || d.maquinaId == null || texto(d.alvoMatricula).isBlank()) {
			return erro(Response.Status.BAD_REQUEST, "Escolha a máquina e o usuário que será avisado.");
		}
		Object[] maq = buscar(d.maquinaId, s);
		if (maq == null) return erro(Response.Status.NOT_FOUND, "Máquina não encontrada nesta unidade.");
		String alvo = texto(d.alvoMatricula).toUpperCase();
		String alvoNome = onlineDaUnidade(s).get(alvo);
		if (alvoNome == null) return erro(Response.Status.CONFLICT, "Esse usuário não está mais online nesta unidade.");
		String motivo = corta(texto(d.motivo), 255);
		em.createNativeQuery("UPDATE suporte_remoto_solicitacao SET status = 'CANCELADA' WHERE solicitante_matricula = :m AND maquina_id = :q AND status = 'PENDENTE'")
				.setParameter("m", s.matricula()).setParameter("q", d.maquinaId).executeUpdate();
		Number id = (Number) em.createNativeQuery(
				"INSERT INTO suporte_remoto_solicitacao (maquina_id, unidade, solicitante_matricula, solicitante_nome, alvo_matricula, alvo_nome, motivo)"
				+ " VALUES (:q, :u, :sm, :sn, :am, :an, :mo) RETURNING id")
				.setParameter("q", d.maquinaId).setParameter("u", corta(s.unidade(), 20))
				.setParameter("sm", corta(s.matricula(), 30)).setParameter("sn", corta(s.nome(), 120))
				.setParameter("am", corta(alvo, 30)).setParameter("an", corta(alvoNome, 120))
				.setParameter("mo", motivo.isBlank() ? null : motivo).getSingleResult();
		registrar(s, "SOLICITAR autorização a " + alvoNome + " (matrícula " + alvo + ") para acessar a máquina " + texto(maq[3])
				+ (motivo.isBlank() ? "" : " | motivo: " + motivo));
		return Response.status(Response.Status.CREATED).entity(Map.of("id", id.longValue())).build();
	}

	/** Situação do pedido do próprio administrador: PENDENTE, AUTORIZADA, NEGADA, CANCELADA ou EXPIRADA. */
	@GET
	@Path("/solicitacao/{id}")
	public Response situacao(@PathParam("id") long id) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		@SuppressWarnings("unchecked")
		List<Object> rs = em.createNativeQuery("SELECT CASE WHEN status = 'PENDENTE' AND criado_em < " + VALIDADE_PERGUNTA
				+ " THEN 'EXPIRADA' ELSE status END FROM suporte_remoto_solicitacao"
				+ " WHERE id = :id AND unidade = :u AND upper(solicitante_matricula) = upper(:m)")
				.setParameter("id", id).setParameter("u", s.unidade()).setParameter("m", s.matricula()).getResultList();
		if (rs.isEmpty()) return erro(Response.Status.NOT_FOUND, "Pedido não encontrado.");
		return Response.ok(Map.of("status", texto(rs.get(0)))).build();
	}

	/**
	 * Libera o ID para o cliente GhbamDesk abrir. Exige pedido AUTORIZADO pelo usuário (usável uma vez, por 10 minutos)
	 * ou emergência com justificativa. A liberação é gravada no log ANTES de devolver o ID.
	 */
	@POST
	@Path("/{id}/conectar")
	@Transactional
	public Response conectar(@PathParam("id") long id, ConectarDto d) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		Object[] maq = buscar(id, s);
		if (maq == null) return erro(Response.Status.NOT_FOUND, "Máquina não encontrada nesta unidade.");
		String maquina = texto(maq[3]) + " (GhbamDesk " + texto(maq[4]) + ")";
		if (d != null && d.emergencia) {
			String motivo = texto(d.motivo);
			if (motivo.length() < 10) return erro(Response.Status.BAD_REQUEST, "Acesso de emergência exige a justificativa (mínimo de 10 letras).");
			registrar(s, "EMERGÊNCIA acesso SEM autorização do usuário à máquina " + maquina + " | justificativa: " + corta(motivo, 255));
		} else {
			if (d == null || d.solicitacaoId == null) {
				return erro(Response.Status.FORBIDDEN, "Peça a autorização do usuário antes de conectar.");
			}
			@SuppressWarnings("unchecked")
			List<Object> alvo = em.createNativeQuery("SELECT alvo_nome FROM suporte_remoto_solicitacao WHERE id = :sid AND maquina_id = :q AND unidade = :u"
					+ " AND upper(solicitante_matricula) = upper(:m) AND status = 'AUTORIZADA' AND usado_em IS NULL AND respondido_em > " + VALIDADE_AUTORIZACAO)
					.setParameter("sid", d.solicitacaoId).setParameter("q", id).setParameter("u", s.unidade()).setParameter("m", s.matricula()).getResultList();
			if (alvo.isEmpty()) return erro(Response.Status.FORBIDDEN, "A autorização não existe, expirou ou já foi usada. Peça novamente ao usuário.");
			em.createNativeQuery("UPDATE suporte_remoto_solicitacao SET usado_em = now() WHERE id = :sid").setParameter("sid", d.solicitacaoId).executeUpdate();
			registrar(s, "CONECTAR à máquina " + maquina + " com autorização de " + texto(alvo.get(0)));
		}
		Map<String, Object> resp = new java.util.HashMap<>();
		resp.put("rustdeskId", texto(maq[4]));
		resp.put("descricao", texto(maq[3]));
		String senha = senhaDaMaquina(texto(maq[4]));
		if (senha != null) resp.put("senha", senha);
		return Response.ok(resp).build();
	}

	/** Senha guardada para o ID (descriptografada) ou null; falha no cofre não impede conectar. */
	private String senhaDaMaquina(String rustdeskId) {
		try {
			@SuppressWarnings("unchecked")
			List<Object> rs = em.createNativeQuery("SELECT senha_cripto FROM suporte_remoto_senha WHERE rustdesk_id = :r")
					.setParameter("r", rustdeskId).getResultList();
			return rs.isEmpty() ? null : cofre.decrypt(texto(rs.get(0)));
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * Provisionamento pela TI: grava (criptografada) a senha que foi definida no RustDesk do computador.
	 * Só o administrativo com psuporteremoto; a senha nunca vai para o log nem volta nesta resposta.
	 */
	@PUT
	@Path("/senha")
	@Transactional
	public Response salvarSenha(SenhaDto d) {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		String id = limpaId(d == null ? null : d.rustdeskId);
		String senha = d == null ? "" : texto(d.senha);
		if (!ID_RUSTDESK.matcher(id).matches()) return erro(Response.Status.BAD_REQUEST, "O ID GhbamDesk deve ter de 6 a 16 letras ou números.");
		if (!SENHA_RUSTDESK.matcher(senha).matches()) return erro(Response.Status.BAD_REQUEST, "A senha deve ter de 12 a 64 letras ou números.");
		if (!cofre.isConfigured()) return erro(Response.Status.SERVICE_UNAVAILABLE, "Cofre de senhas não configurado no servidor.");
		em.createNativeQuery("INSERT INTO suporte_remoto_senha (rustdesk_id, senha_cripto, definido_por) VALUES (:r, :c, :m)"
				+ " ON CONFLICT (rustdesk_id) DO UPDATE SET senha_cripto = EXCLUDED.senha_cripto, definido_por = EXCLUDED.definido_por, atualizado_em = now()")
				.setParameter("r", id).setParameter("c", cofre.encrypt(senha)).setParameter("m", corta(s.matricula().toUpperCase(), 30)).executeUpdate();
		registrar(s, "DEFINIR a senha de acesso sem perguntar do GhbamDesk " + id);
		return Response.noContent().build();
	}

	private static final String[] KIT_PROVISIONAMENTO = {
			"Provisionar-GhbamDesk.ps1", "GhbamDesk-Maquina.ps1", "LEIA-ME.txt", "computadores.txt" };

	/**
	 * Parte exclusiva do pacote do administrador: kit de provisionamento da frota (scripts da TI).
	 * O front junta este zip ao do cliente (público) e entrega ao administrador um download único.
	 * Só o administrativo com psuporteremoto baixa; o kit não leva senha nem chave.
	 */
	@GET
	@Path("/kit-provisionamento")
	@Produces("application/zip")
	public Response kitProvisionamento() {
		Sessao s = sessaoAdmin();
		if (s == null) return semAcesso();
		java.io.ByteArrayOutputStream zip = new java.io.ByteArrayOutputStream();
		ClassLoader cl = Thread.currentThread().getContextClassLoader();
		try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(zip)) {
			for (String nome : KIT_PROVISIONAMENTO) {
				try (java.io.InputStream in = cl.getResourceAsStream("suporte-remoto/provisionamento/" + nome)) {
					if (in == null) throw new java.io.FileNotFoundException(nome);
					z.putNextEntry(new java.util.zip.ZipEntry("ghbamdesk-provisionamento/" + nome));
					in.transferTo(z);
					z.closeEntry();
				}
			}
		} catch (java.io.IOException e) {
			LOG.errorf("Kit de provisionamento do GhbamDesk incompleto: %s", e.getMessage());
			return erro(Response.Status.INTERNAL_SERVER_ERROR, "Kit de provisionamento indisponível no servidor.");
		}
		registrar(s, "BAIXAR o pacote do administrador do GhbamDesk (kit de provisionamento)");
		return Response.ok(zip.toByteArray(), "application/zip")
				.header("Content-Disposition", "attachment; filename=\"ghbamdesk-provisionamento.zip\"")
				.header("Cache-Control", "no-store")
				.build();
	}

	// ---------------------------------------------------------------- resposta do usuário (qualquer autenticado)

	/** Pedidos de acesso à máquina dirigidos AO PRÓPRIO usuário logado (válidos por 3 minutos). */
	@GET
	@Path("/minhas")
	public Response minhas() {
		Sessao s = sessaoBase();
		if (s == null) return Response.ok(List.of()).build();
		@SuppressWarnings("unchecked")
		List<Object[]> rs = em.createNativeQuery("SELECT s.id, s.solicitante_nome, s.solicitante_matricula, m.descricao, s.motivo"
				+ " FROM suporte_remoto_solicitacao s JOIN suporte_remoto_maquina m ON m.id = s.maquina_id"
				+ " WHERE s.unidade = :u AND upper(s.alvo_matricula) = upper(:m) AND s.status = 'PENDENTE' AND s.criado_em > " + VALIDADE_PERGUNTA
				+ " ORDER BY s.id")
				.setParameter("u", s.unidade()).setParameter("m", s.matricula()).getResultList();
		List<Map<String, Object>> lista = new ArrayList<>();
		for (Object[] r : rs) {
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("id", ((Number) r[0]).longValue());
			p.put("solicitante", texto(r[1]).isBlank() ? "Matrícula " + texto(r[2]) : texto(r[1]));
			p.put("maquina", texto(r[3]));
			p.put("motivo", texto(r[4]));
			lista.add(p);
		}
		return Response.ok(lista).build();
	}

	@POST
	@Path("/minhas/{id}/responder")
	@Transactional
	public Response responder(@PathParam("id") long id, RespostaDto d) {
		Sessao s = sessaoBase();
		if (s == null) return erro(Response.Status.UNAUTHORIZED, "Sessão não identificada.");
		boolean permitir = d != null && d.permitir;
		@SuppressWarnings("unchecked")
		List<Object[]> rs = em.createNativeQuery("SELECT s.solicitante_nome, s.solicitante_matricula, m.descricao"
				+ " FROM suporte_remoto_solicitacao s JOIN suporte_remoto_maquina m ON m.id = s.maquina_id"
				+ " WHERE s.id = :id AND s.unidade = :u AND upper(s.alvo_matricula) = upper(:m) AND s.status = 'PENDENTE' AND s.criado_em > " + VALIDADE_PERGUNTA)
				.setParameter("id", id).setParameter("u", s.unidade()).setParameter("m", s.matricula()).getResultList();
		if (rs.isEmpty()) return erro(Response.Status.NOT_FOUND, "Pedido não encontrado ou já expirou.");
		int n = em.createNativeQuery("UPDATE suporte_remoto_solicitacao SET status = :st, respondido_em = now() WHERE id = :id AND status = 'PENDENTE'")
				.setParameter("st", permitir ? "AUTORIZADA" : "NEGADA").setParameter("id", id).executeUpdate();
		if (n == 0) return erro(Response.Status.CONFLICT, "Pedido já respondido.");
		Object[] r = rs.get(0);
		String quem = texto(r[0]).isBlank() ? "matrícula " + texto(r[1]) : texto(r[0]) + " (matrícula " + texto(r[1]) + ")";
		registrar(s, (permitir ? "AUTORIZOU" : "NEGOU") + " o acesso remoto de " + quem + " à máquina " + texto(r[2]));
		return Response.noContent().build();
	}

	// ---------------------------------------------------------------- "Meu ID GhbamDesk" (qualquer autenticado)

	@GET
	@Path("/meu-id")
	public Response meuId() {
		Sessao s = sessaoBase();
		if (s == null) return erro(Response.Status.UNAUTHORIZED, "Sessão não identificada.");
		@SuppressWarnings("unchecked")
		List<Object[]> rs = em.createNativeQuery("SELECT rustdesk_id, computador, ip FROM suporte_remoto_id_usuario WHERE matricula = :m AND unidade = :u")
				.setParameter("m", s.matricula().toUpperCase()).setParameter("u", s.unidade()).getResultList();
		Object[] r = rs.isEmpty() ? new Object[3] : rs.get(0);
		boolean temSenha = !texto(r[0]).isEmpty() && !em.createNativeQuery("SELECT 1 FROM suporte_remoto_senha WHERE rustdesk_id = :r")
				.setParameter("r", texto(r[0])).getResultList().isEmpty();
		return Response.ok(Map.of("rustdeskId", texto(r[0]), "computador", texto(r[1]), "ip", texto(r[2]), "temSenha", temSenha)).build();
	}

	private static final String AUTO = "AUTO ";

	/**
	 * Instalação do usuário (sem administrador): o agente local sorteia a senha do GhbamDesk deste computador e a
	 * tela a registra aqui, cifrada. Só para o ID que a própria pessoa informou nesta unidade; nunca substitui a
	 * senha posta pelo kit da TI. A senha não vai para o log nem volta na resposta.
	 */
	@PUT
	@Path("/minha-senha")
	@Transactional
	public Response salvarMinhaSenha(SenhaDto d) {
		Sessao s = sessaoBase();
		if (s == null) return erro(Response.Status.UNAUTHORIZED, "Sessão não identificada.");
		String id = limpaId(d == null ? null : d.rustdeskId);
		String senha = d == null ? "" : texto(d.senha);
		if (!ID_RUSTDESK.matcher(id).matches()) return erro(Response.Status.BAD_REQUEST, "O ID GhbamDesk deve ter de 6 a 16 letras ou números.");
		if (!SENHA_RUSTDESK.matcher(senha).matches()) return erro(Response.Status.BAD_REQUEST, "A senha deve ter de 12 a 64 letras ou números.");
		String mat = corta(s.matricula().toUpperCase(), 30);
		boolean meu = !em.createNativeQuery("SELECT 1 FROM suporte_remoto_id_usuario WHERE matricula = :m AND unidade = :u AND rustdesk_id = :r")
				.setParameter("m", mat).setParameter("u", s.unidade()).setParameter("r", id).getResultList().isEmpty();
		if (!meu) return erro(Response.Status.FORBIDDEN, "Este ID GhbamDesk não é o do seu computador nesta unidade.");
		List<?> dono = em.createNativeQuery("SELECT definido_por FROM suporte_remoto_senha WHERE rustdesk_id = :r")
				.setParameter("r", id).getResultList();
		if (!dono.isEmpty() && !texto(dono.get(0)).startsWith(AUTO)) {
			return erro(Response.Status.CONFLICT, "Este computador já tem a senha posta pela TI.");
		}
		if (!cofre.isConfigured()) return erro(Response.Status.SERVICE_UNAVAILABLE, "Cofre de senhas não configurado no servidor.");
		em.createNativeQuery("INSERT INTO suporte_remoto_senha (rustdesk_id, senha_cripto, definido_por) VALUES (:r, :c, :m)"
				+ " ON CONFLICT (rustdesk_id) DO UPDATE SET senha_cripto = EXCLUDED.senha_cripto, definido_por = EXCLUDED.definido_por, atualizado_em = now()")
				.setParameter("r", id).setParameter("c", cofre.encrypt(senha)).setParameter("m", corta(AUTO + mat, 30)).executeUpdate();
		registrar(s, "REGISTRAR a senha automática do próprio GhbamDesk " + id);
		return Response.noContent().build();
	}

	/** O próprio usuário informa (ou limpa, com valor vazio) o ID GhbamDesk do computador que usa nesta unidade. */
	@PUT
	@Path("/meu-id")
	@Transactional
	public Response salvarMeuId(MaquinaDto d) {
		Sessao s = sessaoBase();
		if (s == null) return erro(Response.Status.UNAUTHORIZED, "Sessão não identificada.");
		String id = limpaId(d == null ? null : d.rustdeskId);
		String mat = corta(s.matricula().toUpperCase(), 30);
		if (id.isEmpty()) {
			em.createNativeQuery("DELETE FROM suporte_remoto_id_usuario WHERE matricula = :m AND unidade = :u")
					.setParameter("m", mat).setParameter("u", s.unidade()).executeUpdate();
			registrar(s, "REMOVER o próprio ID GhbamDesk");
			return Response.noContent().build();
		}
		if (!ID_RUSTDESK.matcher(id).matches()) return erro(Response.Status.BAD_REQUEST, "O ID GhbamDesk deve ter de 6 a 16 letras ou números.");
		em.createNativeQuery("INSERT INTO suporte_remoto_id_usuario (matricula, unidade, rustdesk_id, computador, ip) VALUES (:m, :u, :r, :c, :ip)"
				+ " ON CONFLICT (matricula, unidade) DO UPDATE SET rustdesk_id = EXCLUDED.rustdesk_id, computador = EXCLUDED.computador,"
				+ " ip = EXCLUDED.ip, atualizado_em = now()")
				.setParameter("m", mat).setParameter("u", corta(s.unidade(), 20)).setParameter("r", id)
				.setParameter("c", ouNulo(d.computador, NOME_COMPUTADOR)).setParameter("ip", ouNulo(d.ip, IPV4)).executeUpdate();
		registrar(s, "INFORMAR o próprio ID GhbamDesk " + id);
		return Response.noContent().build();
	}

	/** Log da unidade da sessão: quem fez (a pessoa logada), o que foi feito e a unidade. */
	private void registrar(Sessao s, String acao) {
		try {
			LogDto dto = new LogDto();
			dto.setData(LocalDate.now());
			dto.setHora(LocalTime.now().format(HORA_LOG));
			dto.setEvento("SUPORTE REMOTO | " + acao + " | por " + (s.nome().isBlank() ? "-" : s.nome()) + " (matrícula " + s.matricula() + ")"
					+ " | unidade " + s.unidade()
					+ " | usuario=" + (s.nome().isBlank() ? "Usuario autenticado" : s.nome()) + " | matricula=" + s.matricula());
			dto.setUnidade(corta(s.unidade(), 20));
			logService.salvarLogAsync(dto);
		} catch (Exception e) {
			LOG.warnf("Falha ao registrar log do suporte remoto: %s", e.getMessage());
		}
	}
}
