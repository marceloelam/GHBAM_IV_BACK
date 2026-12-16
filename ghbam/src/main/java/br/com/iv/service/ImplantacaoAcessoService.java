package br.com.iv.service;

import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.jboss.logging.Logger;

import br.com.iv.dto.ServidorDto;
import br.com.iv.entity.Servidor;
import br.com.iv.security.SecurityPermissionService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Acesso de implantação (V287): ao cadastrar uma unidade nova o sistema cria uma conta temporária
 * de matrícula numérica, com senha aleatória mostrada uma única vez ao superusuário. A conta só consegue criar o
 * administrativo da unidade (ImplantacaoRestritaFilter) e é apagada na mesma transação em que o cria.
 * Sem uso, vence em {@link #DIAS} dias e a rotina a apaga.
 */
@ApplicationScoped
public class ImplantacaoAcessoService {

	private static final Logger LOG = Logger.getLogger(ImplantacaoAcessoService.class);
	public static final int DIAS = 7;
	/**
	 * O login bloqueia quem não tem foto (selfie). Contas criadas aqui não têm câmera no fluxo, então entram
	 * com uma imagem mínima (1x1) no lugar; o administrativo troca pela selfie real no Cadastro de servidores.
	 */
	private static final String FOTO_PROVISORIA =
			"data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
	private static final SecureRandom RANDOM = new SecureRandom();

	@Inject
	EntityManager em;

	@Inject
	ServidorService servidorService;

	@Inject
	SecurityPermissionService securityPermissionService;

	public record Acesso(String matricula, String sigla, LocalDateTime expiraEm, boolean vencido) {
	}

	/** Matrículas de implantação (tabela pequena): evita uma consulta por requisição de qualquer usuário. */
	private volatile java.util.Set<String> matriculasAtivas = java.util.Set.of();
	private volatile long matriculasAtivasEm;

	@SuppressWarnings("unchecked")
	private java.util.Set<String> matriculasDeImplantacao() {
		if (System.currentTimeMillis() - matriculasAtivasEm > 15_000) {
			List<Object> r = em.createNativeQuery("SELECT matricula FROM implantacao_acesso").getResultList();
			java.util.Set<String> novo = new java.util.HashSet<>();
			for (Object o : r) {
				novo.add(String.valueOf(o).trim());
			}
			matriculasAtivas = novo;
			matriculasAtivasEm = System.currentTimeMillis();
		}
		return matriculasAtivas;
	}

	/** Dependendo da versão do Hibernate, a coluna TIMESTAMP de consulta nativa volta com tipos diferentes. */
	private static LocalDateTime comoDataHora(Object v) {
		if (v instanceof java.sql.Timestamp t) {
			return t.toLocalDateTime();
		}
		if (v instanceof LocalDateTime d) {
			return d;
		}
		if (v instanceof java.time.Instant i) {
			return LocalDateTime.ofInstant(i, java.time.ZoneId.systemDefault());
		}
		if (v instanceof java.time.OffsetDateTime o) {
			return o.toLocalDateTime();
		}
		if (v instanceof java.util.Date d) {
			return new java.sql.Timestamp(d.getTime()).toLocalDateTime();
		}
		throw new IllegalStateException("Tipo de data inesperado: " + (v == null ? "null" : v.getClass().getName()));
	}

	private void esquecerCache() {
		matriculasAtivasEm = 0;
	}

	/** Acesso de implantação da matrícula; vazio = conta comum. Devolve a sigla da unidade e se já venceu. */
	public Optional<Acesso> buscar(String matricula) {
		if (matricula == null || !matriculasDeImplantacao().contains(matricula.trim())) {
			return Optional.empty();
		}
		@SuppressWarnings("unchecked")
		List<Object[]> r = em.createNativeQuery("SELECT sigla, expira_em FROM implantacao_acesso WHERE matricula = :m")
				.setParameter("m", matricula.trim()).getResultList();
		if (r.isEmpty()) {
			return Optional.empty();
		}
		LocalDateTime expira = comoDataHora(r.get(0)[1]);
		return Optional.of(new Acesso(matricula.trim(), String.valueOf(r.get(0)[0]), expira, expira.isBefore(LocalDateTime.now())));
	}

	/** Cria a conta temporária da unidade. A senha só existe aqui: no banco fica o hash. */
	@Transactional
	public Map<String, Object> criarAcesso(String sigla, String criadoPor) {
		// O login só aceita dígitos (matrícula e teclado numérico de 6 dígitos na senha).
		String matricula;
		do {
			matricula = "9" + String.format("%07d", RANDOM.nextInt(10_000_000));
		} while (existeMatricula(matricula));
		String senha = senhaAleatoria();

		ServidorDto dto = dtoBase(matricula, "Acesso de implantação " + sigla, sigla, senha);
		Servidor s = servidorService.salvarServidor(dto);

		LocalDateTime expira = LocalDateTime.now().plusDays(DIAS);
		em.createNativeQuery("INSERT INTO implantacao_acesso (matricula, sigla, criado_por, expira_em) VALUES (:m, :s, :c, :e)")
				.setParameter("m", matricula).setParameter("s", sigla).setParameter("c", criadoPor)
				.setParameter("e", java.sql.Timestamp.valueOf(expira)).executeUpdate();
		LogSistemaRegistro.registrar(em, sigla, null, criadoPor,
				"Acesso de implantação criado para a unidade " + sigla + " (matrícula " + matricula + ", vence em " + DIAS + " dias)");

		esquecerCache();
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("matricula", matricula);
		r.put("senha", senha);
		r.put("unidade", sigla);
		r.put("expiraEm", expira.toString());
		r.put("dias", DIAS);
		return r;
	}

	/**
	 * Cria o administrativo da unidade do acesso e apaga o acesso, tudo na mesma transação. A unidade vem da
	 * conta de implantação, nunca do corpo da requisição.
	 */
	@Transactional
	public Servidor criarAdministrador(Acesso acesso, Map<String, String> corpo) {
		String nome = texto(corpo, "nome");
		String matricula = texto(corpo, "matricula");
		String cpf = texto(corpo, "cpf");
		String email = texto(corpo, "email");
		String senha = corpo.get("senha") == null ? "" : corpo.get("senha");
		if (nome.length() < 5 || !matricula.matches("\\d{3,15}")) {
			throw new IllegalArgumentException("Informe o nome completo e uma matrícula só com números (3 a 15 dígitos).");
		}
		if (!senha.matches("\\d{6}")) {
			throw new IllegalArgumentException("A senha precisa ter exatamente 6 números, pois o login usa o teclado numérico.");
		}
		if (senha.equals("123456")) {
			throw new IllegalArgumentException("Escolha outra senha: 123456 é a senha inicial padrão.");
		}

		ServidorDto dto = dtoBase(matricula, nome, acesso.sigla(), senha);
		dto.setCpf(cpf);
		dto.setEmail(email);
		dto.setAdministracao(true);
		dto.setCargo("Administrativo");
		Servidor admin = servidorService.salvarServidor(dto); // matrícula repetida: IllegalStateException (409)
		// As telas de cadastro do menu vêm das permissões de servidor2 (p*), não só do perfil Administração.
		// A matrícula é nova, então o servidor2 acabou de ser criado vazio por salvarServidor.
		br.com.iv.entity.Servidor2 s2 = br.com.iv.entity.Servidor2
				.<br.com.iv.entity.Servidor2>find("matricula = ?1 order by idservidor2", admin.getMatricula()).firstResult();
		if (s2 != null) {
			s2.setCadsalas(true);
			s2.setCadsetores(true);
			s2.setCadsetor(true);
			s2.setCadleitos(true);
			s2.setCadusuarios(true);
			s2.setListausuarios(true);
			securityPermissionService.invalidateUserCache(admin.getMatricula());
		}

		apagarAcesso(acesso.matricula());
		LogSistemaRegistro.registrar(em, acesso.sigla(), nome, matricula,
				"Administrativo " + matricula + " criado na unidade " + acesso.sigla()
						+ " pelo acesso de implantação " + acesso.matricula() + ", que foi apagado");
		return admin;
	}

	/** Remove a conta temporária e tudo que a prende (servidor, servidor2, controle de AD e registro de implantação). */
	@Transactional
	public void apagarAcesso(String matricula) {
		em.createNativeQuery("DELETE FROM servidor_acesso_controle WHERE idservidor IN (SELECT idservidor FROM servidor WHERE matricula = :m)")
				.setParameter("m", matricula).executeUpdate();
		em.createNativeQuery("DELETE FROM servidor2 WHERE trim(matricula) = :m").setParameter("m", matricula).executeUpdate();
		em.createNativeQuery("DELETE FROM servidor WHERE matricula = :m").setParameter("m", matricula).executeUpdate();
		em.createNativeQuery("DELETE FROM implantacao_acesso WHERE matricula = :m").setParameter("m", matricula).executeUpdate();
		securityPermissionService.invalidateUserCache(matricula);
		esquecerCache();
	}

	@Scheduled(every = "1h", delayed = "3m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
	@Transactional
	void apagarVencidos() {
		try {
			@SuppressWarnings("unchecked")
			List<Object[]> vencidos = em.createNativeQuery("SELECT matricula, sigla FROM implantacao_acesso WHERE expira_em < now()")
					.getResultList();
			for (Object[] v : vencidos) {
				apagarAcesso(String.valueOf(v[0]));
				LogSistemaRegistro.registrar(em, String.valueOf(v[1]), null, null,
						"Acesso de implantação " + v[0] + " venceu sem uso e foi apagado");
				LOG.infof("[IMPLANTACAO] acesso vencido apagado: %s", v[0]);
			}
		} catch (RuntimeException e) {
			LOG.warnf("Rotina de acessos de implantacao nao concluida: %s", e.getMessage());
		}
	}

	private boolean existeMatricula(String matricula) {
		return !em.createNativeQuery("SELECT 1 FROM servidor WHERE matricula = :m").setParameter("m", matricula)
				.getResultList().isEmpty();
	}

	private static String texto(Map<String, String> corpo, String chave) {
		String v = corpo.get(chave);
		return v == null ? "" : v.trim();
	}

	/** 6 dígitos (o login usa teclado numérico), nunca a senha inicial padrão 123456. */
	private static String senhaAleatoria() {
		String senha;
		do {
			senha = String.format("%06d", RANDOM.nextInt(1_000_000));
		} while (senha.equals("123456"));
		return senha;
	}

	/** DTO com todo Boolean falso (as colunas são NOT NULL), textos vazios e nenhuma permissão. */
	private static ServidorDto dtoBase(String matricula, String nome, String unidade, String senha) {
		ServidorDto dto = new ServidorDto();
		for (Method m : ServidorDto.class.getMethods()) {
			if (m.getName().startsWith("set") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Boolean.class) {
				try {
					m.invoke(dto, Boolean.FALSE);
				} catch (ReflectiveOperationException e) {
					throw new IllegalStateException(e);
				}
			}
		}
		dto.setMatricula(matricula);
		dto.setNome(nome);
		dto.setUnidade(unidade);
		dto.setPwd(senha);
		dto.setAtivo(true);
		dto.setCorem("");
		dto.setCrm("");
		dto.setCpf("");
		dto.setEmail("");
		dto.setTel("");
		dto.setCns("");
		dto.setCargo("Implantação");
		dto.setFoto(FOTO_PROVISORIA);
		// "livre": isenção permanente de AD, sem o aviso nem o prazo de 7 dias do "semad". Quem cria a unidade
		// regulariza o usuário de rede do administrativo quando quiser.
		dto.setUsuarioad("livre");
		return dto;
	}
}
