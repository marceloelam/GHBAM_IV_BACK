package br.com.iv.ad;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.entity.Servidor;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.InatividadeAcessoService;
import br.com.iv.service.LogSistemaRegistro;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

/**
 * Isencao de AD provisoria (V274, decisao 01/12/2026): "semad" vale DIAS dias a partir da
 * concessao; depois o usuario do AD volta para "-" e o acesso fica bloqueado ate cadastrar o
 * usuario de rede. Super usuario nao expira (mesma excecao da inatividade). "admin" nao e afetado.
 * A data fica em servidor_acesso_controle.semad_desde.
 */
@ApplicationScoped
public class SemAdValidadeService {

	private static final Logger LOG = Logger.getLogger(SemAdValidadeService.class);
	public static final int DIAS = 7;

	/** Mesma normalizacao de UsuarioAdRegras (NBSP, BOM e espacos repetidos). */
	private static final String SEM_AD_SQL = "lower(btrim(regexp_replace(translate(coalesce(s.usuarioad, ''), "
			+ "chr(160) || chr(65279), '  '), '[[:space:]]+', ' ', 'g'))) IN ('semad', 'sem ad')";

	private static final String NAO_SUPER = "NOT EXISTS (SELECT 1 FROM servidor2 s2 WHERE s2.matricula = s.matricula "
			+ "AND coalesce(s2.superusuario, false))";

	@Inject
	EntityManager em;

	@Inject
	SecurityPermissionService securityPermissionService;

	private volatile boolean colunaPronta;

	private boolean colunaPronta() {
		if (!colunaPronta) {
			colunaPronta = Boolean.TRUE.equals(em.createNativeQuery(
					"SELECT EXISTS (SELECT 1 FROM information_schema.columns "
					+ "WHERE table_name = 'servidor_acesso_controle' AND column_name = 'semad_usado_em')").getSingleResult());
		}
		return colunaPronta;
	}

	/** Concessao (ou renovacao) feita no cadastro: a contagem recomeca agora. */
	@Transactional
	public void registrarConcessao(int idservidor, String matricula) {
		if (idservidor <= 0 || !colunaPronta()) {
			return;
		}
		em.createNativeQuery("INSERT INTO servidor_acesso_controle (idservidor, matricula, cadastrado_em, semad_desde, semad_usado_em) "
				+ "VALUES (:id, :m, now(), now(), now()) ON CONFLICT (idservidor) DO UPDATE SET semad_desde = now(), "
				+ "semad_usado_em = coalesce(servidor_acesso_controle.semad_usado_em, now())")
			.setParameter("id", idservidor)
			.setParameter("m", matricula == null ? "" : matricula)
			.executeUpdate();
	}

	/** Se o servidor ja teve a isencao provisoria (V286). Super usuario nao tem limite. */
	public boolean jaUsou(int idservidor) {
		if (!colunaPronta()) {
			return false;
		}
		return !em.createNativeQuery("SELECT 1 FROM servidor s "
				+ "JOIN servidor_acesso_controle c ON c.idservidor = s.idservidor "
				+ "WHERE s.idservidor = :id AND c.semad_usado_em IS NOT NULL AND " + NAO_SUPER)
			.setParameter("id", idservidor)
			.getResultList()
			.isEmpty();
	}

	/**
	 * Fim da isencao provisoria, ou null quando nao se aplica (nao e "semad", super usuario,
	 * ou a rotina ainda nao registrou a data - nesse caso conta a partir de agora).
	 */
	public LocalDateTime validaAte(Servidor s) {
		if (s == null || s.getIdservidor() <= 0 || !UsuarioAdRegras.semAd(s.getUsuarioad())) {
			return null;
		}
		try {
			if (!colunaPronta()) {
				return null;
			}
			@SuppressWarnings("unchecked")
			List<Object> r = em.createNativeQuery("SELECT c.semad_desde FROM servidor s "
					+ "LEFT JOIN servidor_acesso_controle c ON c.idservidor = s.idservidor "
					+ "WHERE s.idservidor = :id AND " + NAO_SUPER)
				.setParameter("id", s.getIdservidor())
				.getResultList();
			if (r.isEmpty()) {
				return null;
			}
			LocalDateTime desde = InatividadeAcessoService.paraDataHora(r.get(0));
			return (desde == null ? LocalDateTime.now() : desde).plusDays(DIAS);
		} catch (RuntimeException e) {
			LOG.warnf("Validade da isencao de AD nao verificada para servidor %d: %s", s.getIdservidor(), e.getMessage());
			return null;
		}
	}

	/** Isencao vencida: o acesso ja e negado mesmo antes de a rotina trocar o valor para "-". */
	public boolean expirada(Servidor s) {
		LocalDateTime ate = validaAte(s);
		return ate != null && ate.isBefore(LocalDateTime.now());
	}

	/** Resposta para o aviso exibido apos o login. */
	public Map<String, Object> situacao(Servidor s) {
		Map<String, Object> m = new LinkedHashMap<>();
		LocalDateTime ate = validaAte(s);
		m.put("provisorio", ate != null);
		if (ate != null) {
			m.put("ate", ate.toString());
			m.put("minutosRestantes", Math.max(0, java.time.Duration.between(LocalDateTime.now(), ate).toMinutes()));
		}
		return m;
	}

	@Scheduled(every = "10m", delayed = "2m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
	@Transactional
	void rotina() {
		try {
			if (!colunaPronta()) {
				return;
			}
			// Isencao concedida fora do cadastro (ou antes da V274) passa a contar agora.
			em.createNativeQuery("INSERT INTO servidor_acesso_controle (idservidor, matricula, cadastrado_em, semad_desde, semad_usado_em) "
					+ "SELECT s.idservidor, s.matricula, now(), now(), now() FROM servidor s WHERE " + SEM_AD_SQL
					+ " ON CONFLICT (idservidor) DO UPDATE SET semad_desde = coalesce(servidor_acesso_controle.semad_desde, now()), "
					+ "semad_usado_em = coalesce(servidor_acesso_controle.semad_usado_em, now())")
				.executeUpdate();
			// Deixou de ser "semad": a proxima concessao comeca do zero.
			em.createNativeQuery("UPDATE servidor_acesso_controle c SET semad_desde = NULL WHERE c.semad_desde IS NOT NULL "
					+ "AND NOT EXISTS (SELECT 1 FROM servidor s WHERE s.idservidor = c.idservidor AND " + SEM_AD_SQL + ")")
				.executeUpdate();
			@SuppressWarnings("unchecked")
			List<Object[]> vencidos = em.createNativeQuery("SELECT s.idservidor, s.matricula, s.nome, s.unidade FROM servidor s "
					+ "JOIN servidor_acesso_controle c ON c.idservidor = s.idservidor "
					+ "WHERE " + SEM_AD_SQL + " AND " + NAO_SUPER
					+ " AND c.semad_desde < now() - interval '" + DIAS + " days'")
				.getResultList();
			for (Object[] v : vencidos) {
				int id = ((Number) v[0]).intValue();
				em.createNativeQuery("UPDATE servidor SET usuarioad = '-' WHERE idservidor = :id").setParameter("id", id).executeUpdate();
				em.createNativeQuery("UPDATE servidor_acesso_controle SET semad_desde = NULL WHERE idservidor = :id")
					.setParameter("id", id).executeUpdate();
				securityPermissionService.invalidateUserCache(String.valueOf(v[1]));
				LOG.infof("[USUARIO_AD] isencao provisoria vencida (%d dias), usuario do AD voltou para '-': matricula=%s", DIAS, v[1]);
				LogSistemaRegistro.registrar(em, v[3] == null ? "" : v[3].toString(), null, null,
						"Acesso provisório sem AD encerrado após " + DIAS + " dias: "
						+ (v[2] == null ? "" : v[2].toString().trim()) + " (matrícula " + v[1] + ")");
			}
		} catch (RuntimeException e) {
			LOG.warnf("Rotina de validade da isencao de AD nao concluida: %s", e.getMessage());
		}
	}
}
