package br.com.iv.service;

import br.com.iv.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Registro sigiloso da Psicologia (Resolucao CFP 001/2009): no prontuario compartilhado fica so o
 * necessario para a equipe; as anotacoes reservadas ficam na chave {@link #CHAVE} de dadosEspecificos
 * e so saem do servidor para quem e da Psicologia.
 */
public final class SigiloPsicologia {

	public static final String CHAVE = "registroSigiloso";
	/** Marca devolvida no lugar do texto, para a tela avisar que existe registro reservado. */
	static final String MARCA = "registroSigilosoExiste";
	public static final String PERMISSAO = "kpsicologia";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private SigiloPsicologia() {
	}

	/**
	 * So a Psicologia le. O superusuario fica de fora de proposito: hasPermission libera tudo para ele,
	 * mas o acesso dele e de suporte tecnico, nao de cuidado ao paciente.
	 */
	public static boolean podeLer(AuthenticatedUser usuario) {
		return usuario != null && !usuario.hasPermission("ksuperusuario") && !usuario.hasPermission("superusuario")
				&& usuario.hasPermission(PERMISSAO);
	}

	public static boolean temSigilo(String dados) {
		return dados != null && dados.contains(CHAVE);
	}

	/** Tira o texto reservado. JSON ilegivel com a chave dentro nao e devolvido (melhor faltar que vazar). */
	public static String ocultar(String dados) {
		if (!temSigilo(dados)) return dados;
		ObjectNode json = ler(dados);
		if (json == null) return "{}";
		JsonNode texto = json.remove(CHAVE);
		json.remove(MARCA);
		if (texto != null && !texto.asText("").isBlank()) json.put(MARCA, true);
		return json.toString();
	}

	/**
	 * Quem nao e da Psicologia recebeu o registro sem o texto reservado: ao salvar, o texto que ja
	 * estava gravado continua, e o que essa pessoa enviar na chave reservada e descartado.
	 */
	public static String preservar(String gravado, String recebido, boolean podeLer) {
		if (podeLer && !temSigilo(recebido)) return recebido;
		if (!podeLer && !temSigilo(gravado) && !temSigilo(recebido)) return recebido;
		ObjectNode novo = recebido == null || recebido.isBlank() ? MAPPER.createObjectNode() : ler(recebido);
		if (novo == null) return podeLer ? recebido : gravado;
		novo.remove(MARCA);
		if (!podeLer) {
			novo.remove(CHAVE);
			ObjectNode antigo = ler(gravado);
			if (antigo != null && antigo.hasNonNull(CHAVE)) novo.set(CHAVE, antigo.get(CHAVE));
		}
		return novo.toString();
	}

	private static ObjectNode ler(String dados) {
		if (dados == null || dados.isBlank()) return null;
		try {
			return MAPPER.readTree(dados) instanceof ObjectNode objeto ? objeto : null;
		} catch (com.fasterxml.jackson.core.JsonProcessingException e) {
			return null;
		}
	}
}
