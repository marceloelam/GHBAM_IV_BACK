package br.com.iv.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.jboss.logging.Logger;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Selo do InfoDengue (Fiocruz/FGV) no mapa epidemiologico: nivel de alerta, Rt e casos da ultima semana
 * do MUNICIPIO, por doenca. So' agregado publico - nada do GHBAM sai do servidor alem do codigo IBGE.
 *
 * Feito para quebrar sem efeito: a requisicao nunca espera a internet (a coleta roda em segundo plano e a
 * tela recebe o ultimo dado bom), falha mantem o dado anterior, semana com mais de 28 dias some e o selo
 * nao participa de nenhuma regra, alerta ou contagem. Desligado por padrao.
 * Municipio = codigo IBGE da requisicao (MunicipioRoteamento), entao cada prefeitura ve o seu.
 */
@ApplicationScoped
public class InfoDengueService {

	private static final Logger LOG = Logger.getLogger(InfoDengueService.class);
	private static final List<String> DOENCAS = List.of("dengue", "chikungunya", "zika");
	private static final long ATUALIZAR_MS = 12L * 60 * 60 * 1000;   // dado e' semanal
	private static final long RETENTAR_MS = 30L * 60 * 1000;         // apos falha, nao insistir

	@ConfigProperty(name = "ghbam.vigilancia.infodengue.enabled", defaultValue = "false")
	boolean ligado;

	@ConfigProperty(name = "ghbam.vigilancia.infodengue.url", defaultValue = "https://info.dengue.mat.br/api/alertcity")
	String url;

	@ConfigProperty(name = "ghbam.vigilancia.infodengue.timeout.seconds", defaultValue = "15")
	int timeoutSegundos;

	@Inject
	ManagedExecutor executor;

	@Inject
	ObjectMapper mapper;

	/** Ultimo resultado bom por municipio (geocode de 7 digitos). Em memoria: reinicio = nova coleta. */
	private final Map<String, Coleta> coletas = new ConcurrentHashMap<>();

	private static final class Coleta {
		volatile Map<String, Object> doencas = Map.of();
		volatile long coletadoEm;
		volatile long ultimaTentativa;
		volatile String erro;
		volatile boolean emAndamento;
	}

	/** Resposta do endpoint. Nunca lanca excecao e nunca espera a rede. */
	public Map<String, Object> resumo(String ibgeMunicipio) {
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("fonte", "InfoDengue (Fiocruz/FGV)");
		r.put("ligado", ligado);
		String geocode = InfoDengueResumo.geocode7(ibgeMunicipio);
		if (!ligado || geocode == null) {
			r.put("doencas", Map.of());
			return r;
		}
		Coleta c = coletas.computeIfAbsent(geocode, g -> new Coleta());
		long agora = System.currentTimeMillis();
		if (agora - c.coletadoEm > ATUALIZAR_MS && agora - c.ultimaTentativa > RETENTAR_MS) {
			disparar(geocode, c);
		}
		// Reaplica a validade da semana a cada leitura: dado guardado tambem envelhece.
		Map<String, Object> validas = new LinkedHashMap<>();
		LocalDate hoje = LocalDate.now();
		c.doencas.forEach((doenca, semana) -> {
			@SuppressWarnings("unchecked")
			Map<String, Object> s = (Map<String, Object>) semana;
			LocalDate inicio = InfoDengueResumo.data(s.get("inicioSemana"));
			if (inicio != null && !inicio.plusDays(InfoDengueResumo.DIAS_MAXIMOS_SEMANA).isBefore(hoje)) {
				validas.put(doenca, s);
			}
		});
		r.put("geocode", geocode);
		r.put("doencas", validas);
		r.put("coletadoEm", c.coletadoEm == 0 ? null : java.time.Instant.ofEpochMilli(c.coletadoEm).toString());
		r.put("atualizando", c.emAndamento);
		r.put("falhaRecente", c.erro);
		return r;
	}

	private void disparar(String geocode, Coleta c) {
		synchronized (c) {
			if (c.emAndamento) {
				return;
			}
			c.emAndamento = true;
			c.ultimaTentativa = System.currentTimeMillis();
		}
		try {
			executor.runAsync(() -> coletar(geocode, c));
		} catch (RuntimeException e) {
			c.emAndamento = false;
			c.erro = "Coleta nao iniciada";
			LOG.warn("[INFODENGUE] coleta nao iniciada: " + e.getMessage());
		}
	}

	private void coletar(String geocode, Coleta c) {
		try {
			HttpClient client = HttpClient.newBuilder()
					.connectTimeout(Duration.ofSeconds(timeoutSegundos))
					.followRedirects(HttpClient.Redirect.NORMAL)
					.build();
			int ano = LocalDate.now().getYear();
			Map<String, Object> novas = new LinkedHashMap<>();
			int falhas = 0;
			for (String doenca : DOENCAS) {
				try {
					String qs = "geocode=" + geocode + "&disease=" + doenca + "&format=json&ew_start=1&ew_end=53"
							+ "&ey_start=" + (ano - 1) + "&ey_end=" + ano;
					HttpRequest req = HttpRequest.newBuilder(URI.create(url + "?" + qs))
							.timeout(Duration.ofSeconds(timeoutSegundos))
							.header("Accept", "application/json")
							.GET().build();
					HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
					if (resp.statusCode() != 200) {
						throw new IllegalStateException("HTTP " + resp.statusCode());
					}
					List<Map<String, Object>> semanas = mapper.readValue(resp.body(), new TypeReference<>() { });
					Map<String, Object> ultima = InfoDengueResumo.ultimaSemana(semanas, LocalDate.now());
					if (ultima != null) {
						novas.put(doenca, ultima);
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw e;
				} catch (Exception e) {
					falhas++;
					LOG.warn("[INFODENGUE] " + geocode + " " + doenca + ": " + e.getMessage());
					// Doenca que falhou mantem o ultimo dado bom.
					Object anterior = c.doencas.get(doenca);
					if (anterior != null) {
						novas.put(doenca, anterior);
					}
				}
			}
			c.doencas = Map.copyOf(novas);
			if (falhas < DOENCAS.size()) {
				c.coletadoEm = System.currentTimeMillis();
				c.erro = falhas == 0 ? null : "Parte das doencas nao atualizou";
			} else {
				c.erro = "Fonte indisponivel";
			}
		} catch (Exception e) {
			c.erro = "Fonte indisponivel";
			LOG.warn("[INFODENGUE] " + geocode + ": " + e.getMessage());
		} finally {
			c.emAndamento = false;
		}
	}
}
