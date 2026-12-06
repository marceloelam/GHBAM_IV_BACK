package br.com.iv.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * Sala de teleconsulta no Jitsi próprio (ver docs/implantacao-jitsi.md do frontend).
 *
 * Liga/desliga por configuração: sem ghbam.telemedicina.dominio + app-id + secret,
 * {@link #configurada()} é false e o frontend continua no 8x8.vc (JaaS) como antes.
 * O token (JWT HS256, formato do jitsi-meet-tokens) vale só para a sala ghbam-<tempcod>
 * e só é emitido para o paciente quando há TELECONSULTA marcada para hoje.
 */
@ApplicationScoped
public class TelemedicinaService {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final long VALIDADE_SEGUNDOS = 4 * 60 * 60;

	@ConfigProperty(name = "ghbam.telemedicina.dominio")
	Optional<String> dominio;

	@ConfigProperty(name = "ghbam.telemedicina.jwt.app-id")
	Optional<String> appId;

	@ConfigProperty(name = "ghbam.telemedicina.jwt.secret")
	Optional<String> segredo;

	@Inject
	EntityManager em;

	public boolean configurada() {
		return naoVazio(dominio) && naoVazio(appId) && naoVazio(segredo);
	}

	public static String sala(String tempcod) {
		return ("ghbam-" + tempcod.trim()).toLowerCase();
	}

	/** Há TELECONSULTA hoje para o paciente deste tempcod? */
	@SuppressWarnings("unchecked")
	public boolean temTeleconsultaHoje(String tempcod) {
		if (tempcod == null || tempcod.isBlank()) {
			return false;
		}
		List<Object> r = em.createNativeQuery("SELECT 1 FROM escalapaciente e "
				+ "JOIN pacientes p ON p.idpaciente = e.paciente_idpaciente "
				+ "WHERE p.tempcod = :tempcod AND e.inicioagenda = current_date "
				+ "AND upper(coalesce(e.modalidade, '')) = 'TELECONSULTA' LIMIT 1")
				.setParameter("tempcod", tempcod.trim())
				.getResultList();
		return !r.isEmpty();
	}

	/** Nome + primeiro sobrenome ("AMALIA DOS SANTOS ELER" → "Amalia Santos"): o link da sala é público. */
	@SuppressWarnings("unchecked")
	public String primeiroNomePaciente(String tempcod) {
		if (tempcod == null || tempcod.isBlank()) {
			return "Paciente";
		}
		List<Object> r = em.createNativeQuery("SELECT nome FROM pacientes WHERE tempcod = :tempcod LIMIT 1")
				.setParameter("tempcod", tempcod.trim())
				.getResultList();
		String nome = r.isEmpty() || r.get(0) == null ? "" : r.get(0).toString().trim();
		if (nome.isEmpty()) {
			return "Paciente";
		}
		String[] partes = nome.split("\\s+");
		StringBuilder sb = new StringBuilder(capitalizar(partes[0]));
		for (int i = 1; i < partes.length; i++) {
			if (!PARTICULAS.contains(partes[i].toLowerCase())) {
				sb.append(' ').append(capitalizar(partes[i]));
				break;
			}
		}
		return sb.toString();
	}

	private static final java.util.Set<String> PARTICULAS = java.util.Set.of("da", "das", "de", "do", "dos", "e", "di", "du");

	private static String capitalizar(String p) {
		return p.isEmpty() ? p : p.substring(0, 1).toUpperCase() + p.substring(1).toLowerCase();
	}

	/** Resposta para o frontend: {dominio, sala, jwt}; vazio quando o Jitsi próprio não está configurado. */
	public Map<String, Object> acessoSala(String tempcod, String nome, boolean moderador) {
		Map<String, Object> r = new LinkedHashMap<>();
		if (!configurada()) {
			return r;
		}
		String sala = sala(tempcod);
		r.put("dominio", dominio.get().trim());
		r.put("sala", sala);
		r.put("jwt", gerarJwt(sala, nome, moderador));
		return r;
	}

	private String gerarJwt(String sala, String nome, boolean moderador) {
		long agora = Instant.now().getEpochSecond();
		Map<String, Object> user = new LinkedHashMap<>();
		user.put("name", nome == null || nome.isBlank() ? (moderador ? "Profissional" : "Paciente") : nome.trim());
		user.put("moderator", moderador);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("aud", "jitsi");
		payload.put("iss", appId.get().trim());
		payload.put("sub", dominio.get().trim());
		payload.put("room", sala);
		payload.put("nbf", agora - 60);
		payload.put("exp", agora + VALIDADE_SEGUNDOS);
		payload.put("context", Map.of("user", user));
		try {
			String h = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
			String p = b64(JSON.writeValueAsBytes(payload));
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(segredo.get().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			String assinatura = b64(mac.doFinal((h + "." + p).getBytes(StandardCharsets.UTF_8)));
			return h + "." + p + "." + assinatura;
		} catch (Exception e) {
			throw new IllegalStateException("Falha ao gerar o token da teleconsulta", e);
		}
	}

	private static String b64(byte[] b) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	private static boolean naoVazio(Optional<String> v) {
		return v != null && v.isPresent() && !v.get().isBlank();
	}
}
