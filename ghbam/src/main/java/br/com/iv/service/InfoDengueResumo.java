package br.com.iv.service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Regras puras do selo do InfoDengue (sem rede, sem banco): fica fora do servico para ser testavel isolado.
 * O selo e' so informativo - nunca entra em regra, alerta ou contagem do mapa.
 */
public final class InfoDengueResumo {

	/** Semana mais antiga que isso (pelo inicio da SE) nao e' mostrada: dado velho nao pode parecer atual. */
	public static final int DIAS_MAXIMOS_SEMANA = 28;

	private InfoDengueResumo() {
	}

	/**
	 * Codigo IBGE de 7 digitos a partir do de 6 (o InfoDengue so aceita 7). Digito verificador do IBGE:
	 * pesos 1,2,1,2,1,2, soma dos algarismos de cada produto, DV = (10 - soma % 10) % 10.
	 * Devolve null para entrada invalida.
	 */
	public static String geocode7(String ibge) {
		String c = ibge == null ? "" : ibge.trim();
		if (c.matches("\\d{7}")) {
			return c;
		}
		if (!c.matches("\\d{6}")) {
			return null;
		}
		int soma = 0;
		for (int i = 0; i < 6; i++) {
			int p = (c.charAt(i) - '0') * (i % 2 == 0 ? 1 : 2);
			soma += p / 10 + p % 10;
		}
		return c + ((10 - soma % 10) % 10);
	}

	/**
	 * Resume a ultima semana epidemiologica devolvida pelo alertcity. Null quando nao ha semana valida
	 * ou quando a ultima e' mais velha que {@link #DIAS_MAXIMOS_SEMANA}.
	 */
	public static Map<String, Object> ultimaSemana(List<Map<String, Object>> semanas, LocalDate hoje) {
		if (semanas == null || semanas.isEmpty()) {
			return null;
		}
		Map<String, Object> ultima = null;
		long maiorSe = -1;
		for (Map<String, Object> s : semanas) {
			long se = numero(s.get("SE"), -1);
			if (se > maiorSe && s.get("data_iniSE") != null) {
				maiorSe = se;
				ultima = s;
			}
		}
		if (ultima == null) {
			return null;
		}
		LocalDate inicio = data(ultima.get("data_iniSE"));
		if (inicio == null || inicio.isAfter(hoje) || inicio.plusDays(DIAS_MAXIMOS_SEMANA).isBefore(hoje)) {
			return null;
		}
		long nivel = numero(ultima.get("nivel"), 0);
		if (nivel < 1 || nivel > 4) {
			return null;
		}
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("semana", maiorSe);
		r.put("inicioSemana", inicio.toString());
		r.put("nivel", nivel);
		r.put("casos", numero(ultima.get("casos"), 0));
		r.put("casosEstimados", Math.round(decimal(ultima.get("casos_est"))));
		r.put("rt", Math.round(decimal(ultima.get("Rt")) * 100) / 100d);
		r.put("probabilidadeRtAcima1", Math.round(decimal(ultima.get("p_rt1")) * 100) / 100d);
		r.put("incidencia100mil", Math.round(decimal(ultima.get("p_inc100k")) * 10) / 10d);
		r.put("casosNoAno", numero(ultima.get("notif_accum_year"), 0));
		return r;
	}

	static long numero(Object v, long padrao) {
		if (v instanceof Number n) {
			return n.longValue();
		}
		try {
			return v == null ? padrao : (long) Double.parseDouble(v.toString().trim());
		} catch (NumberFormatException e) {
			return padrao;
		}
	}

	static double decimal(Object v) {
		if (v instanceof Number n) {
			double d = n.doubleValue();
			return Double.isFinite(d) ? d : 0;
		}
		try {
			double d = v == null ? 0 : Double.parseDouble(v.toString().trim());
			return Double.isFinite(d) ? d : 0;
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/** data_iniSE vem como "2026-11-15" ou como epoch em ms, conforme a versao da API. */
	static LocalDate data(Object v) {
		if (v == null) {
			return null;
		}
		if (v instanceof Number n) {
			return java.time.Instant.ofEpochMilli(n.longValue()).atZone(java.time.ZoneOffset.UTC).toLocalDate();
		}
		String s = v.toString().trim();
		try {
			return LocalDate.parse(s.length() >= 10 ? s.substring(0, 10) : s);
		} catch (RuntimeException e) {
			return null;
		}
	}
}
