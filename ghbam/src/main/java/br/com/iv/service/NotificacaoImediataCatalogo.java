package br.com.iv.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Agravos de notificacao compulsoria INDIVIDUAL (imediata em ate 24 h ou semanal) citados no texto do atendimento.
 * So lembra a vigilancia de que falta a ficha SINAN: nao diagnostica, nao confirma e nao cria ficha sozinho.
 *
 * Lista inicial baseada na Lista Nacional de Notificacao Compulsoria (MS) - A VALIDAR com a vigilancia.
 * Termos ambiguos ficaram de fora de proposito ("raiva" sozinho = irritacao; "peste" sozinho).
 * Fora de proposito: sindrome gripal (sentinela), SRAG (SIVEP-Gripe) e diarreia aguda (MDDA, contagem agregada).
 * tipoFicha = tipo da ficha em Sinan.jsx; manter alinhado com sinanAgravoMapa.js do front.
 * O texto chega normalizado (minusculo, sem acento, so letras/numeros separados por espaco).
 */
public final class NotificacaoImediataCatalogo {

	/** exigePositivo: regex extra que o texto precisa ter (ex.: COVID so com resultado positivo). */
	public record Agravo(String nome, List<String> termos, boolean imediata, String tipoFicha, java.util.regex.Pattern exigePositivo) {
		public Agravo(String nome, List<String> termos, boolean imediata, String tipoFicha) {
			this(nome, termos, imediata, tipoFicha, null);
		}
	}

	private static final String INDIVIDUAL = "NOTIFICACAO_INDIVIDUAL";

	public static final List<Agravo> AGRAVOS = List.of(
			// Imediata (ate 24 h)
			new Agravo("Doença meningocócica e outras meningites", List.of("meningite", "meningites", "meningococcemia", "meningococica"), true, "MENINGITE"),
			new Agravo("Sarampo", List.of("sarampo"), true, "EXANTEMATICA"),
			new Agravo("Rubéola", List.of("rubeola"), true, "EXANTEMATICA"),
			new Agravo("Febre amarela", List.of("febre amarela"), true, "FEBRE_AMARELA"),
			new Agravo("Raiva humana", List.of("raiva humana", "hidrofobia"), true, "RAIVA_HUMANA"),
			new Agravo("Botulismo", List.of("botulismo"), true, "BOTULISMO"),
			new Agravo("Cólera", List.of("colera"), true, "COLERA"),
			new Agravo("Difteria", List.of("difteria"), true, "DIFTERIA"),
			new Agravo("Poliomielite / paralisia flácida aguda", List.of("poliomielite", "paralisia flacida aguda"), true, "PFA_POLIOMIELITE"),
			new Agravo("Mpox", List.of("mpox", "monkeypox", "variola dos macacos"), true, "MPOX_INVESTIGACAO"),
			new Agravo("Febre maculosa / riquetsioses", List.of("febre maculosa", "riquetsiose", "rickettsiose"), true, "FEBRE_MACULOSA"),
			new Agravo("Hantavirose", List.of("hantavirose", "hantavirus"), true, "HANTAVIROSE"),
			new Agravo("Doença de Chagas aguda", List.of("chagas aguda", "doenca de chagas aguda"), true, "CHAGAS_AGUDA"),
			new Agravo("Malária (fora da região amazônica)", List.of("malaria"), true, "MALARIA"),
			new Agravo("Peste", List.of("peste bubonica", "peste pneumonica"), true, "PESTE"),
			new Agravo("Antraz", List.of("antraz"), true, INDIVIDUAL),
			new Agravo("Febre hemorrágica viral / Ebola", List.of("ebola", "febre hemorragica"), true, INDIVIDUAL),
			new Agravo("Influenza por novo subtipo", List.of("influenza aviaria", "gripe aviaria", "h5n1"), true, INDIVIDUAL),
			// SRAG associada a coronavirus MERS-CoV (Lista Nacional, imediata). "sars cov" fica de fora: casaria com "sars cov 2" (COVID).
			new Agravo("SRAG por coronavírus MERS-CoV", List.of("mers", "mers cov", "coronavirus do oriente medio",
					"sindrome respiratoria do oriente medio"), true, INDIVIDUAL),
			// Imediata ao municipio (Lista Nacional): acidente por animal potencialmente transmissor da raiva,
			// coqueluche, febre tifoide, leptospirose e violencia autoprovocada (tentativa de suicidio).
			new Agravo("Violência autoprovocada (tentativa de suicídio)", List.of("tentativa de suicidio", "tentativa de autoexterminio",
					"tentativa de auto exterminio", "autoexterminio", "auto exterminio", "lesao autoprovocada", "autolesao", "automutilacao"), true, "VIOLENCIA_INTERPESSOAL"),
			// Semanal
			new Agravo("Dengue", List.of("dengue"), false, "DENGUE_CHIKUNGUNYA"),
			new Agravo("Chikungunya", List.of("chikungunya"), false, "DENGUE_CHIKUNGUNYA"),
			new Agravo("Zika", List.of("zika"), false, INDIVIDUAL),
			// "solicito teste de covid", "contato com covid" e "vacina covid" sao rotina: so entra com resultado positivo.
			new Agravo("COVID-19", List.of("covid", "sars cov 2"), false, "SINDROME_GRIPAL_COVID",
					java.util.regex.Pattern.compile(" (?:covid|sars cov 2)(?: [a-z0-9]+){0,4} (?:positiv[a-z]*|(?<!nao )reagente|(?<!nao )detectad[oa])(?= )"
							+ "| positiv[a-z]* (?:[a-z0-9]+ ){0,3}(?:covid|sars cov 2)(?= )| (?:hd|diagnostico de|caso confirmado de) covid(?= )")),
			// "mordedura" sozinha pega "mordedura de lingua" (convulsao): exige o animal.
			new Agravo("Atendimento antirrábico", List.of("antirrabica", "antirrabico", "mordedura de cao", "mordedura de cachorro", "mordedura de gato",
					"mordedura de morcego", "mordedura de macaco", "mordedura de animal", "mordida de cao", "mordida de cachorro", "mordida de gato",
					"mordida de morcego", "mordida de macaco", "mordida de animal", "agressao por cao", "agressao por animal"), true, "ATENDIMENTO_ANTIRRABICO"),
			new Agravo("Leptospirose", List.of("leptospirose"), true, "LEPTOSPIROSE"),
			new Agravo("Tuberculose", List.of("tuberculose"), false, "TUBERCULOSE"),
			new Agravo("Coqueluche", List.of("coqueluche"), true, "COQUELUCHE"),
			// "hepatite b/c" sozinha pega vacina do RN e teste rapido nao reagente do pre-natal: exige exame reagente ou quadro.
			new Agravo("Hepatites virais", List.of("hepatite viral", "hepatite viral aguda", "hepatite aguda", "hbsag reagente", "hbsag positivo",
					"anti hcv reagente", "anti hcv positivo", "hepatite b cronica", "hepatite c cronica",
					// Hepatite A tambem e de notificacao; "hepatite a" sozinha confunde com "hepatite a esclarecer".
					"anti hav igm reagente", "anti hav igm positivo", "hav igm reagente", "hepatite viral a"), false, "HEPATITES_VIRAIS"),
			new Agravo("Febre tifoide", List.of("febre tifoide"), true, "FEBRE_TIFOIDE"),
			new Agravo("Leishmaniose visceral", List.of("leishmaniose visceral", "calazar"), false, "LV"),
			new Agravo("Leishmaniose tegumentar", List.of("leishmaniose tegumentar"), false, "LTA"),
			new Agravo("Hanseníase", List.of("hanseniase"), false, "HANSENIASE"),
			// Portaria GM/MS 12.508/2026 (vigencia 01/01/2027).
			new Agravo("Brucelose humana", List.of("brucelose"), false, INDIVIDUAL),
			new Agravo("Esquistossomose", List.of("esquistossomose"), false, "ESQUISTOSSOMOSE"),
			// Sifilis com contexto de gestacao/parto vai na ficha propria (vem antes da adquirida: vira a ficha sugerida).
			new Agravo("Sífilis em gestante", List.of("sifilis gestacional", "sifilis na gestacao", "sifilis em gestante", "sifilis adquirida",
					"sifilis primaria", "sifilis secundaria", "sifilis terciaria", "sifilis latente", "vdrl reagente", "vdrl positivo"), false, "SIFILIS_GESTANTE",
					java.util.regex.Pattern.compile(" (?:gestante|gestacao|gestacional|gravida|parturiente|puerpera|pre natal|prenatal|trabalho de parto)(?= )")),
			new Agravo("Sífilis congênita", List.of("sifilis congenita"), false, "SIFILIS_CONGENITA"),
			new Agravo("Acidente com material biológico", List.of("acidente com material biologico", "acidente perfurocortante", "acidente perfuro cortante",
					"exposicao a material biologico", "acidente com agulha", "acidente biologico"), false, "ACIDENTE_MATERIAL_BIOLOGICO"),
			// "sifilis" sozinha pega o rastreio do pre-natal ("VDRL para sifilis"): exige a forma clinica ou o exame reagente.
			new Agravo("Sífilis adquirida", List.of("sifilis adquirida", "sifilis primaria", "sifilis secundaria", "sifilis terciaria", "sifilis latente",
					"cancro duro", "vdrl reagente", "vdrl positivo"), false, INDIVIDUAL),
			new Agravo("Tétano neonatal", List.of("tetano neonatal"), false, "TETANO_NEONATAL"),
			new Agravo("Tétano", List.of("tetano"), false, "TETANO_ACIDENTAL"),
			new Agravo("Intoxicação exógena", List.of("intoxicacao exogena"), false, "INTOXICACAO_EXOGENA"),
			new Agravo("Acidente por animal peçonhento", List.of("escorpiao", "picada de cobra", "ofidico", "picada de aranha"), false, "ANIMAIS_PECONHENTOS"));

	private NotificacaoImediataCatalogo() {
	}

	/** Todos os termos, para o LIKE da varredura e a regex de negacao. */
	public static List<String> todosTermos() {
		Set<String> termos = new LinkedHashSet<>();
		AGRAVOS.forEach(a -> termos.addAll(a.termos()));
		return new ArrayList<>(termos);
	}

	/**
	 * Agravos citados no texto JA sem as mencoes negadas ("nega sarampo", "meningite descartada").
	 * Casa so palavra inteira: "colerico" nao vira colera.
	 */
	public static List<Agravo> agravosCitados(String textoLimpo) {
		String t = semResultadoNegativo(" " + (textoLimpo == null ? "" : textoLimpo.trim()) + " ");
		List<Agravo> achados = new ArrayList<>();
		for (Agravo a : AGRAVOS) {
			if (a.exigePositivo() != null && !a.exigePositivo().matcher(t).find()) continue;
			if (a.termos().stream().anyMatch(termo -> t.contains(" " + termo + " "))) {
				achados.add(a);
			}
		}
		return achados;
	}

	// Exame negativo logo depois do termo ("covid 19 negativo", "dengue ns1 nao reagente", "pcr para covid nao detectado"):
	// a regra geral de negacao (mapa) so olha a palavra seguinte. So vale para esta lista.
	// Tambem tira o que nao e caso atual: historico ("ja teve dengue", "hpp tuberculose", "tuberculose em 2017 tratada"),
	// contato ("contato com covid", "nega contactantes de tuberculose"), vacina ("vacina hepatite b") e risco.
	// Medido em 30 dias da HMSFX (30/11/2026): estes contextos eram a maior parte do ruido.
	private static final List<java.util.regex.Pattern> FORA_DE_CASO_ATUAL;
	static {
		List<String> termos = new ArrayList<>(todosTermos());
		termos.sort((a, b) -> b.length() - a.length());
		String t = "(?:" + String.join("|", termos) + ")";
		// "vacina antirrabica" E o atendimento antirrabico: a exclusao de vacina nao vale para esses termos.
		String semAntirrabico = "(?:" + String.join("|", termos.stream().filter(x -> !x.startsWith("antirrabic")).toList()) + ")";
		FORA_DE_CASO_ATUAL = List.of(
				java.util.regex.Pattern.compile(" (?:vacina|vacinacao|vacinado|vacinada)(?: [a-z0-9]+){0,3} " + semAntirrabico + "(?= )"),
				// resultado negativo ate 6 palavras depois ("covid 23 11 2026 resultado nao reagente", "todos nao reagentes")
				java.util.regex.Pattern.compile(" " + t + "(?: [a-z0-9]+){0,6} (?:negativ[a-z]*|nao detectad[a-z]*|nao reag[a-z]*|indetectavel)(?= )"),
				// historico, contato, vacina, risco antes do termo
				java.util.regex.Pattern.compile(" (?:ja teve|historia de|historico de|hist de|hpp|antecedente de|antecedentes de|pos|previa de|risco de"
						+ "|contato com|ctt com|contactantes de|contactante de)(?: [a-z0-9]+){0,3} " + t + "(?= )"),
				// negacao em lista: "nega uso de medicacoes libacao alcoolica ou intoxicacao exogena"
				java.util.regex.Pattern.compile(" nega(?: [a-z0-9]+){0,6} (?:ou|e) " + t + "(?= )"),
				// historico depois do termo ("tuberculose anterior em 2017", "tuberculose pulmonar ha mais de 30 anos tratada")
				java.util.regex.Pattern.compile(" " + t + "(?: [a-z0-9]+){0,3} (?:anterior|previa|previo|no passado|tratad[oa]|curad[oa])(?= )"));
	}

	static String semResultadoNegativo(String texto) {
		String limpo = texto;
		for (java.util.regex.Pattern p : FORA_DE_CASO_ATUAL) {
			limpo = p.matcher(limpo).replaceAll(" ");
		}
		return limpo;
	}

	/** Trecho do texto em volta do primeiro termo do agravo, para a equipe ver por que o caso entrou. */
	public static String trecho(String textoLimpo, Agravo agravo) {
		// Mesmo texto usado na contagem: mostra a mencao que contou, nao a de historico/contato que foi tirada.
		String t = semResultadoNegativo(" " + (textoLimpo == null ? "" : textoLimpo.trim()) + " ");
		for (String termo : agravo.termos()) {
			int i = t.indexOf(" " + termo + " ");
			if (i < 0) continue;
			int ini = Math.max(0, t.lastIndexOf(' ', Math.max(0, i - 50)));
			int fim = t.indexOf(' ', Math.min(t.length() - 1, i + termo.length() + 55));
			String recorte = t.substring(ini, fim < 0 ? t.length() : fim).trim();
			return (ini > 0 ? "… " : "") + recorte + (fim > 0 && fim < t.length() - 1 ? " …" : "");
		}
		return "";
	}

	/** Nomes dos agravos citados (compatibilidade). */
	public static List<String> citados(String textoLimpo) {
		return agravosCitados(textoLimpo).stream().map(Agravo::nome).toList();
	}
}
