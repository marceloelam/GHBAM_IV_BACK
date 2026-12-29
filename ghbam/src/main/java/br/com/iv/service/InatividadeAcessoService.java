package br.com.iv.service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.entity.Servidor;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.security.SecurityPermissionService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

/**
 * Inatividade da conta (V265, decisão 22/11/2026): 30 dias sem acesso = alerta aos líderes;
 * 60 dias = conta suspensa até coordenador/administrativo/super reativar; 90 dias = conta desativada
 * (servidor.ativo = false, a suspensão sai). Super usuário e afastados (até a data informada) não são
 * suspensos nem desativados. Nada é apagado.
 */
@ApplicationScoped
public class InatividadeAcessoService {

	private static final Logger LOG = Logger.getLogger(InatividadeAcessoService.class);
	public static final int DIAS_ALERTA = 30;
	public static final int DIAS_SUSPENSAO = 60;
	public static final int DIAS_DESATIVACAO = 90;

	@Inject
	EntityManager em;

	@Inject
	SecurityPermissionService securityPermissionService;

	private volatile boolean tabelaPronta;

	/**
	 * Servidores ativos, exceto super usuário, com o último acesso: login/atividade real; sem login, a liberação
	 * da conta (cadastrado_em); a reativação reinicia a contagem. cadastrado_em NÃO entra quando há login, porque
	 * na implantação (V265) todos receberam a mesma data e ela escondia logins antigos (ex.: login em 25/07
	 * aparecendo como "37 dias" em 29/12).
	 */
	private static final String BASE = "SELECT s.idservidor, s.matricula, s.nome, s.unidade, c.afastado_ate, c.suspenso_em, "
			+ "GREATEST(c.reativado_em, coalesce((SELECT max(coalesce(sa.ultima_atividade, sa.data_login)) "
			+ "  FROM sessoes_ativas sa WHERE sa.matricula = s.matricula), c.cadastrado_em)) AS ultimo, "
			+ "NOT EXISTS (SELECT 1 FROM sessoes_ativas sa WHERE sa.matricula = s.matricula) AS nunca_acessou "
			+ "FROM public.servidor s JOIN servidor_acesso_controle c ON c.idservidor = s.idservidor "
			+ "WHERE coalesce(s.ativo, true) "
			+ "AND NOT EXISTS (SELECT 1 FROM servidor2 s2 WHERE s2.matricula = s.matricula AND coalesce(s2.superusuario, false))";

	private boolean tabelaPronta() {
		if (!tabelaPronta) {
			tabelaPronta = Boolean.TRUE.equals(em.createNativeQuery(
					"SELECT to_regclass('servidor_acesso_controle') IS NOT NULL").getSingleResult());
		}
		return tabelaPronta;
	}

	/** Rotina: registra servidores novos (conta a partir de agora) e suspende quem passou de 60 dias. */
	@Scheduled(every = "6h", delayed = "5m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
	@Transactional
	void rotina() {
		try {
			if (!tabelaPronta()) {
				return;
			}
			em.createNativeQuery("INSERT INTO servidor_acesso_controle (idservidor, matricula, cadastrado_em) "
					+ "SELECT idservidor, matricula, now() FROM servidor ON CONFLICT (idservidor) DO NOTHING").executeUpdate();
			@SuppressWarnings("unchecked")
			List<Object[]> alvos = em.createNativeQuery("SELECT b.idservidor, b.matricula, b.nome, b.unidade, b.ultimo, b.nunca_acessou FROM (" + BASE + ") b "
					+ "WHERE b.suspenso_em IS NULL AND b.ultimo < now() - interval '" + DIAS_SUSPENSAO + " days' "
					+ "AND (b.afastado_ate IS NULL OR b.afastado_ate < current_date)").getResultList();
			for (Object[] a : alvos) {
				em.createNativeQuery("UPDATE servidor_acesso_controle SET suspenso_em = now() WHERE idservidor = :id AND suspenso_em IS NULL")
					.setParameter("id", ((Number) a[0]).intValue())
					.executeUpdate();
				securityPermissionService.invalidateUserCache(String.valueOf(a[1]));
				LOG.infof("[INATIVIDADE] conta suspensa por %d dias sem acesso: matricula=%s", DIAS_SUSPENSAO, a[1]);
				LogSistemaRegistro.registrar(em, a[3] == null ? "" : a[3].toString(), null, null,
						"Conta suspensa automaticamente por " + DIAS_SUSPENSAO + " dias sem acesso: "
						+ (a[2] == null ? "" : a[2].toString().trim()) + " (matrícula " + a[1] + ")" + desdeQuando(a[4], a[5]));
			}
			desativarSuspensasAntigas();
		} catch (RuntimeException e) {
			LOG.warnf("Rotina de inatividade nao concluida: %s", e.getMessage());
		}
	}

	/** 90 dias sem acesso e ainda suspensa: desativa a conta (ativo = false) e tira a suspensão. */
	private void desativarSuspensasAntigas() {
		@SuppressWarnings("unchecked")
		List<Object[]> alvos = em.createNativeQuery("SELECT b.idservidor, b.matricula, b.nome, b.unidade, b.ultimo, b.nunca_acessou FROM (" + BASE + ") b "
				+ "WHERE b.suspenso_em IS NOT NULL AND b.ultimo < now() - interval '" + DIAS_DESATIVACAO + " days' "
				+ "AND (b.afastado_ate IS NULL OR b.afastado_ate < current_date)").getResultList();
		for (Object[] a : alvos) {
			int id = ((Number) a[0]).intValue();
			em.createNativeQuery("UPDATE servidor SET ativo = false WHERE idservidor = :id").setParameter("id", id).executeUpdate();
			em.createNativeQuery("UPDATE servidor_acesso_controle SET suspenso_em = NULL WHERE idservidor = :id").setParameter("id", id).executeUpdate();
			securityPermissionService.invalidateUserCache(String.valueOf(a[1]));
			LOG.infof("[INATIVIDADE] conta desativada por %d dias sem acesso: matricula=%s", DIAS_DESATIVACAO, a[1]);
			LogSistemaRegistro.registrar(em, a[3] == null ? "" : a[3].toString(), null, null,
					"Conta desativada automaticamente por " + DIAS_DESATIVACAO + " dias sem acesso: "
					+ (a[2] == null ? "" : a[2].toString().trim()) + " (matrícula " + a[1] + ")" + desdeQuando(a[4], a[5]));
		}
	}

	/**
	 * Conta religada pela chave "Ativo" (inativa -> ativa): a contagem de dias sem acesso recomeça agora;
	 * senão a rotina a suspenderia de novo na volta seguinte por causa do último acesso antigo.
	 */
	@Transactional
	public void contaReligada(int idservidor, String por) {
		if (!tabelaPronta()) {
			return;
		}
		em.createNativeQuery("UPDATE servidor_acesso_controle SET suspenso_em = NULL, reativado_em = now(), "
				+ "reativado_por = coalesce(cast(:por as varchar), reativado_por) WHERE idservidor = :id")
			.setParameter("por", por)
			.setParameter("id", idservidor)
			.executeUpdate();
	}

	/** Complemento do log da suspensão: " — último acesso em dd/MM/aaaa às HH:mm" ou desde a liberação da conta. */
	static String desdeQuando(Object ultimo, Object nuncaAcessou) {
		LocalDateTime t = paraDataHora(ultimo);
		if (t == null) {
			return "";
		}
		String quando = t.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm"));
		return Boolean.TRUE.equals(nuncaAcessou)
				? " — nunca acessou; conta liberada em " + quando
				: " — último acesso em " + quando;
	}

	/** Conta suspensa por inatividade? Usado no login (SecurityPermissionService.acessoPermitido). */
	public boolean suspensa(Servidor s) {
		if (s == null || s.getIdservidor() == 0) {
			return false;
		}
		try {
			if (!tabelaPronta()) {
				return false;
			}
			return Boolean.TRUE.equals(em.createNativeQuery(
					"SELECT EXISTS (SELECT 1 FROM servidor_acesso_controle WHERE idservidor = :id AND suspenso_em IS NOT NULL)")
				.setParameter("id", s.getIdservidor())
				.getSingleResult());
		} catch (RuntimeException e) {
			LOG.warnf("Verificacao de inatividade falhou para servidor %d: %s", s.getIdservidor(), e.getMessage());
			return false;
		}
	}

	/** Mesmo escopo dos alertas de cadastro: super e adm a unidade da sessão, coordenador os setores que coordena. */
	private Query escopo(String sql, AuthenticatedUser u) {
		if (u.hasPermission("ksuperusuario") || u.hasPermission("kadm")) {
			return em.createNativeQuery(sql + " AND b.unidade = :u").setParameter("u", u.unidade());
		}
		return em.createNativeQuery(sql + " AND b.matricula IN (SELECT eq.matricula FROM setor_coordenacao eq "
				+ "  JOIN setor_coordenacao co ON co.unidade = eq.unidade AND co.setor = eq.setor "
				+ "  WHERE co.matricula = :m AND co.papel = 'COORDENADOR' AND co.unidade = :u "
				+ "    AND co.removido_em IS NULL AND eq.removido_em IS NULL)")
			.setParameter("m", u.matricula())
			.setParameter("u", u.unidade());
	}

	/** Contas da equipe com 30+ dias sem acesso (inclui suspensas), mais antigas primeiro. */
	@SuppressWarnings("unchecked")
	public List<Map<String, Object>> inativos(AuthenticatedUser u) {
		List<Map<String, Object>> lista = new ArrayList<>();
		if (u == null || !tabelaPronta()) {
			return lista;
		}
		String sql = "SELECT b.idservidor, b.matricula, b.nome, b.unidade, b.ultimo, b.afastado_ate, b.suspenso_em, b.nunca_acessou FROM ("
				+ BASE + ") b WHERE b.ultimo < now() - interval '" + DIAS_ALERTA + " days'";
		List<Object[]> r = escopo(sql, u).getResultList();
		for (Object[] l : r) {
			LocalDateTime ultimo = paraDataHora(l[4]);
			LocalDate afastadoAte = paraData(l[5]);
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("idservidor", l[0]);
			m.put("matricula", l[1] == null ? "" : l[1].toString());
			m.put("nome", l[2] == null ? "" : l[2].toString().trim());
			m.put("unidade", l[3] == null ? "" : l[3].toString());
			m.put("diasSemAcesso", ultimo == null ? null : ChronoUnit.DAYS.between(ultimo.toLocalDate(), LocalDate.now()));
			m.put("afastadoAte", afastadoAte == null || afastadoAte.isBefore(LocalDate.now()) ? null : afastadoAte.toString());
			m.put("suspensa", l[6] != null);
			// Sem login registrado: os dias contam desde a liberação da conta (cadastro ou reativação).
			m.put("nuncaAcessou", Boolean.TRUE.equals(l[7]));
			lista.add(m);
		}
		lista.sort((a, b) -> Long.compare(
				b.get("diasSemAcesso") == null ? 0 : ((Number) b.get("diasSemAcesso")).longValue(),
				a.get("diasSemAcesso") == null ? 0 : ((Number) a.get("diasSemAcesso")).longValue()));
		return lista;
	}

	/** Afastamentos registrados (vigentes e encerrados) no mesmo escopo dos alertas, para consulta e impressão. */
	@SuppressWarnings("unchecked")
	public List<Map<String, Object>> afastamentos(AuthenticatedUser u) {
		List<Map<String, Object>> lista = new ArrayList<>();
		if (u == null || !tabelaPronta()) {
			return lista;
		}
		String sql = "SELECT b.idservidor, b.matricula, b.nome, b.unidade, b.afastado_ate, b.afastado_motivo, "
				+ "(SELECT p.nome FROM public.servidor p WHERE p.matricula = b.afastado_por LIMIT 1), b.afastado_por, b.suspenso_em FROM ("
				+ BASE.replace("c.afastado_ate,", "c.afastado_ate, c.afastado_motivo, c.afastado_por,")
				+ ") b WHERE b.afastado_ate IS NOT NULL";
		List<Object[]> r = escopo(sql, u).getResultList();
		for (Object[] l : r) {
			LocalDate ate = paraData(l[4]);
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("idservidor", l[0]);
			m.put("matricula", l[1] == null ? "" : l[1].toString());
			m.put("nome", l[2] == null ? "" : l[2].toString().trim());
			m.put("unidade", l[3] == null ? "" : l[3].toString());
			m.put("afastadoAte", ate == null ? null : ate.toString());
			m.put("vigente", ate != null && !ate.isBefore(LocalDate.now()));
			m.put("motivo", l[5] == null ? "" : l[5].toString().trim());
			m.put("registradoPor", l[6] != null ? l[6].toString().trim() : (l[7] == null ? "" : l[7].toString()));
			m.put("suspensa", l[8] != null);
			lista.add(m);
		}
		lista.sort((a, b) -> String.valueOf(b.get("afastadoAte")).compareTo(String.valueOf(a.get("afastadoAte"))));
		return lista;
	}

	/** O Hibernate (Quarkus) devolve java.time; JDBC puro devolve java.sql. Aceita os dois. */
	public static LocalDateTime paraDataHora(Object v) {
		if (v instanceof LocalDateTime t) return t;
		if (v instanceof Timestamp t) return t.toLocalDateTime();
		if (v instanceof java.time.OffsetDateTime t) return t.toLocalDateTime();
		if (v instanceof java.time.Instant t) return LocalDateTime.ofInstant(t, java.time.ZoneId.systemDefault());
		if (v instanceof java.util.Date t) return new Timestamp(t.getTime()).toLocalDateTime();
		return null;
	}

	static LocalDate paraData(Object v) {
		if (v instanceof LocalDate d) return d;
		if (v instanceof java.sql.Date d) return d.toLocalDate();
		LocalDateTime dt = paraDataHora(v);
		return dt == null ? null : dt.toLocalDate();
	}

	private void exigirLider(AuthenticatedUser u, int idservidor) {
		if (u == null || !tabelaPronta()) {
			throw new IllegalStateException("Controle de inatividade indisponível.");
		}
		String sql = "SELECT count(*) FROM (" + BASE.replace("WHERE coalesce(s.ativo, true) ", "WHERE true ")
				+ ") b WHERE b.idservidor = :id";
		Number n = (Number) escopo(sql, u).setParameter("id", idservidor).getSingleResult();
		if (n.intValue() == 0) {
			throw new IllegalStateException("Somente o coordenador do setor, o administrativo da unidade ou o super usuário pode fazer isso.");
		}
	}

	private String matriculaDe(int idservidor) {
		Object m = em.createNativeQuery("SELECT matricula FROM servidor WHERE idservidor = :id")
			.setParameter("id", idservidor).getSingleResult();
		return m == null ? "" : m.toString();
	}

	@Transactional
	public void reativar(AuthenticatedUser u, int idservidor) {
		exigirLider(u, idservidor);
		em.createNativeQuery("UPDATE servidor_acesso_controle SET suspenso_em = NULL, reativado_em = now(), reativado_por = :por "
				+ "WHERE idservidor = :id")
			.setParameter("por", u.matricula())
			.setParameter("id", idservidor)
			.executeUpdate();
		String matricula = matriculaDe(idservidor);
		securityPermissionService.invalidateUserCache(matricula);
		LOG.infof("[INATIVIDADE] conta reativada: matricula=%s por=%s", matricula, u.matricula());
		LogSistemaRegistro.registrar(em, u.unidade(), u.nome(), u.matricula(),
				"Conta reativada (inatividade): matrícula " + matricula);
	}

	@Transactional
	public void afastar(AuthenticatedUser u, int idservidor, LocalDate ate, String motivo) {
		exigirLider(u, idservidor);
		if (ate == null || ate.isBefore(LocalDate.now()) || ate.isAfter(LocalDate.now().plusYears(1))) {
			throw new IllegalArgumentException("Informe a data de retorno (de hoje até 1 ano).");
		}
		em.createNativeQuery("UPDATE servidor_acesso_controle SET afastado_ate = :ate, afastado_motivo = :motivo, afastado_por = :por "
				+ "WHERE idservidor = :id")
			.setParameter("ate", ate)
			.setParameter("motivo", motivo == null ? "" : motivo.trim())
			.setParameter("por", u.matricula())
			.setParameter("id", idservidor)
			.executeUpdate();
		LOG.infof("[INATIVIDADE] afastado ate %s: idservidor=%d por=%s", ate, idservidor, u.matricula());
		LogSistemaRegistro.registrar(em, u.unidade(), u.nome(), u.matricula(),
				"Afastamento registrado até " + ate.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
				+ " (conta não será suspensa por inatividade): matrícula " + matriculaDe(idservidor)
				+ (motivo == null || motivo.isBlank() ? "" : " — motivo: " + motivo.trim()));
	}
}
