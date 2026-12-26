package br.com.iv.controller;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import br.com.iv.entity.NotificacaoSinan;
import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.AvaliacaoSinalEpidemiologico;
import br.com.iv.service.ClassificacaoCasoEpidemiologico;
import br.com.iv.service.SegundaLeituraCasoEpidemiologico;
import br.com.iv.service.DefinicaoCasoEpidemiologico;
import br.com.iv.service.EvidenciaCasoEpidemiologico;
import br.com.iv.service.GeocodificacaoPacienteService;
import br.com.iv.service.NotificacaoImediataCatalogo;
import br.com.iv.service.NotificacaoSinanService;
import br.com.iv.service.OcorrenciaSistemaService;
import br.com.iv.service.SindromeEpidemiologica;

/** Sinais para investigacao epidemiologica; nao confirma surto ou diagnostico. */
@Path("vigilancia-epidemiologica")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class VigilanciaEpidemiologicaController {
    private static final Logger LOG = Logger.getLogger(VigilanciaEpidemiologicaController.class);
    private static final String ACENTOS = "áàâãäéèêëíìîïóòôõöúùûüçñÁÀÂÃÄÉÈÊËÍÌÎÏÓÒÔÕÖÚÙÛÜÇÑ";
    private static final String SEM_ACENTOS = "aaaaaeeeeiiiiooooouuuucnAAAAAEEEEIIIIOOOOOUUUUCN";
    @Inject EntityManager em;
    @Inject OcorrenciaSistemaService ocorrenciaSistemaService;
    @Inject NotificacaoSinanService notificacaoSinanService;
    @Inject SecurityPermissionService securityPermissionService;
    @Inject br.com.iv.util.AcessoIa acessoIa;
    @Context ContainerRequestContext requestContext;
    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "ghbam.vigilancia.laudo-pdf.sugestoes", defaultValue = "false")
    boolean sugestoesLaudoPdf;

    @GET
    @Transactional
    public Response analisar(@QueryParam("unidade") String unidadeInformada) {
        try {
        garantirEstrutura();
        String unidade = unidadeEfetiva(unidadeInformada);
        // A varredura de texto custava ~13 s por abertura; o resultado vale por 10 min e a fila SINAN segue sempre atual.
        String chaveCache = LocalDate.now() + "|" + texto(unidade);
        String chave = porMunicipio(chaveCache);
        Map<String, Object> resposta = analiseGuardada(chave);
        if (resposta == null) {
            // Menu e tela pedem juntos: um calcula e os demais aproveitam o resultado dele.
            synchronized (ANALISE_TRAVAS.computeIfAbsent(porMunicipio(texto(unidade)), k -> new Object())) {
                resposta = analiseGuardada(chave);
                if (resposta == null) resposta = calcularAnalise(unidade, chave);
            }
        }
        carregarPendenciasSinan(resposta, unidade);
        return Response.ok(resposta).build();
        } catch (Exception e) {
            LOG.error("Falha ao analisar vigilancia epidemiologica", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Vigilancia indisponivel. Confirme a aplicacao das migrations V52 e V53 e consulte o log do backend."))
                    .build();
        }
    }

    /** Copia da analise ainda valida, ou null. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> analiseGuardada(String chave) {
        Object[] cache = ANALISE_CACHE.get(chave);
        if (cache == null || System.currentTimeMillis() - (Long) cache[0] >= ALERTA_CACHE_MS) return null;
        return new LinkedHashMap<>((Map<String, Object>) cache[1]);
    }

    private Map<String, Object> calcularAnalise(String unidade, String chave) {
        List<Map<String, Object>> regras = regras(unidade).stream().filter(r -> Boolean.TRUE.equals(r.get("ativo"))).toList();
        Map<Map<String, Object>, ContagemRegra> contagens = contarPorJanela(unidade, regras);
        List<Map<String, Object>> sinais = new ArrayList<>();
        for (Map<String, Object> regra : regras) {
            ContagemRegra contagem = contagens.get(regra);
            LimitesRegra limites = limitesDe(regra);
            long atual = contagem.atual();
            double media = contagem.base() / 4d;
            Map<String, Object> item = new LinkedHashMap<>(regra);
            Map<String, Object> chaveOcorrencia = ocorrenciaEpidemiologica(unidade, regra, item, atual, media);
            Optional<Map<String, Object>> aberta = ocorrenciaSistemaService.automaticaAberta(chaveOcorrencia);
            boolean revisado = aberta.isEmpty() && ocorrenciaSistemaService.epidemiologicaEncerradaDesde(chaveOcorrencia,
                    LocalDate.now().minusDays(numero(regra.get("janelaDias"), 7) - 1L).atStartOfDay());
            AvaliacaoSinalEpidemiologico.Resultado avaliacao = AvaliacaoSinalEpidemiologico.avaliar(new AvaliacaoSinalEpidemiologico.Entrada(
                    atual, media, contagem.mediaEpoca(), contagem.ajusteRecente(), contagem.ajusteEpoca(), limites.minimo(), limites.fator(),
                    DefinicaoCasoEpidemiologico.casoUnicoImporta(texto(regra.get("nome")), texto(regra.get("termos"))), aberta.isPresent(), revisado));
            boolean alerta = avaliacao.alerta();
            item.put("casosAtuais", atual); item.put("mediaHistorica", media); item.put("fatorObservado", media == 0 ? null : atual / media);
            item.put("casosMencaoNegada", contagem.negadas());
            item.put("casosSemCriterio", contagem.semCriterio());
            item.put("casosConfirmados", contagem.confirmados());
            item.put("casosProvaveis", contagem.provaveis());
            item.put("casosDescartados", contagem.descartados());
            item.put("esperadoRecente", avaliacao.esperadoRecente());
            item.put("esperadoEpoca", avaliacao.esperadoEpoca());
            item.put("compativelComEpoca", avaliacao.compativelComEpoca());
            item.put("estado", avaliacao.estado().name());
            item.put("motivo", motivoDoSinal(avaliacao, aberta.isPresent()));
            item.put("nivel", alerta ? (atual >= limites.pesoAlto() && !avaliacao.compativelComEpoca() ? "ALTO" : "ATENCAO") : "NORMAL");
            item.put("sinalParaInvestigacao", alerta);
            if (avaliacao.registrarOcorrencia()) {
                Map<String, Object> dto = ocorrenciaEpidemiologica(unidade, regra, item, atual, media);
                // Quem ja assumiu a ocorrencia nao pode voltar a "aberta" nem perder a responsabilidade a cada analise.
                aberta.ifPresent(atualAberta -> { dto.put("status", atualAberta.get("status")); dto.put("responsavel", atualAberta.get("responsavel")); });
                item.put("ocorrenciaId", ocorrenciaSistemaService.salvar(dto).get("id"));
            } else {
                aberta.ifPresent(atualAberta -> item.put("ocorrenciaId", atualAberta.get("id")));
            }
            sinais.add(item);
        }
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("geradoEm", LocalDate.now().toString());
        resposta.put("unidade", texto(unidade));
        resposta.put("sinais", sinais);
        resposta.put("aviso", "Os resultados sao sinais estatisticos e exigem validacao humana pela vigilancia epidemiologica.");
        ANALISE_CACHE.put(chave, new Object[] { System.currentTimeMillis(), new LinkedHashMap<>(resposta) });
        return resposta;
    }

    /** Parte leve da tela (regras ativas e fila SINAN), para nao esperar a varredura dos sinais. */
    @GET @Path("resumo")
    @Transactional
    public Response resumo(@QueryParam("unidade") String unidadeInformada) {
        try {
            garantirEstrutura();
            String unidade = unidadeEfetiva(unidadeInformada);
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("regras", regras(unidade).stream().filter(r -> Boolean.TRUE.equals(r.get("ativo"))).toList());
            carregarPendenciasSinan(resposta, unidade);
            return Response.ok(resposta).build();
        } catch (Exception e) {
            LOG.error("Falha ao carregar resumo da vigilancia epidemiologica", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel carregar as regras e a fila SINAN. Consulte o log do backend."))
                    .build();
        }
    }

    /**
     * Retorna somente dados espaciais agregados para o mapa epidemiologico.
     * Nao reutiliza o fluxo legado de marcas.xml e nunca devolve identificadores
     * ou dados cadastrais de pacientes.
     */
    // Municipio com periodo longo le 5x o periodo e passava dos 120s padrao (500). Abaixo dos 300s do nginx.
    // So a entrada HTTP leva o prazo: o Quarkus recusa @TransactionConfiguration em transacao ja aberta,
    // e o alerta do cabecalho chama mapa() de dentro da dele.
    @GET @Path("mapa")
    @Transactional
    @io.quarkus.narayana.jta.runtime.TransactionConfiguration(timeout = 280)
    public Response mapaDaTela(@QueryParam("inicio") String inicio,
                               @QueryParam("fim") String fim,
                               @QueryParam("unidade") String unidade,
                               @QueryParam("origem") String origem,
                               @QueryParam("doenca") String doenca) {
        return mapa(inicio, fim, unidade, origem, doenca);
    }

    @Transactional
    public Response mapa(String inicio, String fim, String unidade, String origem, String doenca) {
        // Consulta pesada (texto livre de varios campos): mesma consulta em 5 min
        // reaproveita o resultado. Alterar regra limpa o cache (limparCaches).
        // A chave nao leva a doenca: a varredura classifica todas, e trocar o filtro nao consulta o banco de novo.
        String chaveCache = String.join("|", unidadeEfetiva(unidade), texto(inicio), texto(fim),
                texto(origem).toUpperCase(Locale.ROOT));
        Response completo = mapaCompleto(chaveCache, inicio, fim, unidade, origem);
        if (texto(doenca).isBlank() || completo.getStatus() != 200) return completo;
        String nomeDoenca = regrasMapa(unidadeEfetiva(unidade)).stream()
                .filter(regra -> Boolean.TRUE.equals(regra.get("ativo")) && texto(regra.get("termos")).equals(texto(doenca)))
                .map(regra -> texto(regra.get("nome")))
                .findFirst().orElse(null);
        // Termo fora das regras ativas nao esta na varredura: segue pela consulta propria.
        if (nomeDoenca == null) return mapaInterno(inicio, fim, unidade, origem, doenca, true);
        @SuppressWarnings("unchecked")
        Map<String, Object> dados = (Map<String, Object>) completo.getEntity();
        // Doenca com poucos casos fica fora da legenda do mapa completo; pedida pelo nome, usa a consulta propria
        // (minimo da regra), como na visao do municipio. Mesma varredura pesada: so uma por vez no municipio.
        boolean naLegenda = ((List<?>) dados.getOrDefault("doencas", List.of())).stream()
                .anyMatch(d -> d instanceof Map<?, ?> m && nomeDoenca.equals(texto(m.get("nome"))));
        if (!naLegenda) return mapaDaDoencaForaDaLegenda(inicio, fim, unidade, origem, doenca);
        return Response.ok(filtrarPorDoenca(dados, nomeDoenca)).build();
    }

    private Response mapaDaDoencaForaDaLegenda(String inicio, String fim, String unidade, String origem, String doenca) {
        boolean municipal = unidadeEfetiva(unidade).isBlank();
        // Mesmo prazo do mapa completo (limparCaches tambem zera esta chave): repetir a mesma doenca nao volta ao banco.
        String chave = String.join("|", "DOENCA", unidadeEfetiva(unidade), texto(inicio), texto(fim),
                texto(origem).toUpperCase(Locale.ROOT), texto(doenca));
        Object[] cache = MAPA_CACHE.get(porMunicipio(chave));
        if (cache != null && System.currentTimeMillis() - (Long) cache[0] < MAPA_CACHE_MS) {
            return Response.ok(cache[1]).build();
        }
        try {
            if (municipal && !VARREDURA_MUNICIPAL.tryAcquire(90, java.util.concurrent.TimeUnit.SECONDS)) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Map.of("erro", "Outra analise do municipio esta em andamento. Tente novamente em instantes.")).build();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity(Map.of("erro", "Consulta interrompida.")).build();
        }
        try {
            cache = MAPA_CACHE.get(porMunicipio(chave)); // outra requisicao pode ter terminado enquanto esperava a vez
            if (cache != null && System.currentTimeMillis() - (Long) cache[0] < MAPA_CACHE_MS) {
                return Response.ok(cache[1]).build();
            }
            Response resposta = mapaInterno(inicio, fim, unidade, origem, doenca, true);
            if (resposta.getStatus() == 200) {
                if (MAPA_CACHE.size() > 500) MAPA_CACHE.clear();
                MAPA_CACHE.put(porMunicipio(chave), new Object[] { System.currentTimeMillis(), resposta.getEntity() });
            }
            return resposta;
        } finally {
            if (municipal) VARREDURA_MUNICIPAL.release();
        }
    }

    private Response mapaCompleto(String chaveCache, String inicio, String fim, String unidade, String origem) {
        Object[] cache = MAPA_CACHE.get(porMunicipio(chaveCache));
        if (cache != null && System.currentTimeMillis() - (Long) cache[0] < MAPA_CACHE_MS) {
            return Response.ok(cache[1]).build();
        }
        // Consulta igual ja em andamento (tela + alerta do cabecalho): espera e reaproveita, sem dobrar a carga no banco.
        synchronized (MAPA_TRAVAS.computeIfAbsent(chaveCache, chave -> new Object())) {
            try {
                cache = MAPA_CACHE.get(porMunicipio(chaveCache));
                if (cache != null && System.currentTimeMillis() - (Long) cache[0] < MAPA_CACHE_MS) {
                    return Response.ok(cache[1]).build();
                }
                // Varredura do municipio inteiro e pesada: so uma por vez, para nao competir com o atendimento.
                boolean municipal = unidadeEfetiva(unidade).isBlank();
                if (municipal && !VARREDURA_MUNICIPAL.tryAcquire(90, java.util.concurrent.TimeUnit.SECONDS)) {
                    return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                            .entity(Map.of("erro", "Outra analise do municipio esta em andamento. Tente novamente em instantes.")).build();
                }
                Response resposta;
                try {
                    resposta = mapaInterno(inicio, fim, unidade, origem, "", true);
                } finally {
                    if (municipal) VARREDURA_MUNICIPAL.release();
                }
                if (resposta.getStatus() == 200) {
                    if (MAPA_CACHE.size() > 500) MAPA_CACHE.clear();
                    MAPA_CACHE.put(porMunicipio(chaveCache), new Object[] { System.currentTimeMillis(), resposta.getEntity() });
                }
                return resposta;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity(Map.of("erro", "Consulta interrompida.")).build();
            } finally {
                MAPA_TRAVAS.remove(chaveCache);
            }
        }
    }

    /** Recorte de uma doenca a partir do mapa completo. O seletor continua listando todas as doencas. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> filtrarPorDoenca(Map<String, Object> completo, String nome) {
        Map<String, Object> resposta = new LinkedHashMap<>(completo);
        List<Map<String, Object>> pontos = ((List<Map<String, Object>>) completo.getOrDefault("pontos", List.of())).stream()
                .filter(ponto -> nome.equals(ponto.get("doenca"))).toList();
        List<Map<String, Object>> pequenas = ((List<Map<String, Object>>) completo.getOrDefault("regioesAbaixoMinimo", List.of())).stream()
                .filter(item -> nome.equals(item.get("nome"))).toList();
        long casos = ((List<Map<String, Object>>) completo.getOrDefault("doencas", List.of())).stream()
                .filter(item -> nome.equals(item.get("nome")))
                .mapToLong(item -> ((Number) item.get("casos")).longValue()).findFirst().orElse(0);
        resposta.put("pontos", pontos);
        resposta.put("regioesAbaixoMinimo", pequenas);
        resposta.put("totalCasos", casos);
        resposta.put("casosNoMapa", pontos.stream().mapToLong(ponto -> ((Number) ponto.get("peso")).longValue()).sum());
        resposta.put("casosRegioesPequenas", pequenas.stream().mapToLong(item -> ((Number) item.get("casos")).longValue()).sum());
        return resposta;
    }

    private static final Map<String, Object> MAPA_TRAVAS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Uma regiao de uma doenca, montada a partir da varredura unica de mapaTodasDoencas. */
    private static final class RegiaoDoenca {
        final double latitude;
        final double longitude;
        final java.util.Set<String> atuais = new java.util.HashSet<>();
        final java.util.Set<String> anteriores = new java.util.HashSet<>();
        final java.util.Set<String> aproximados = new java.util.HashSet<>();
        final Map<String, Integer> nomes = new java.util.HashMap<>();
        final java.util.Set<String> confirmados = new java.util.HashSet<>();
        final java.util.Set<String> provaveis = new java.util.HashSet<>();

        RegiaoDoenca(double latitude, double longitude) {
            this.latitude = latitude;
            this.longitude = longitude;
        }
    }

    /**
     * Mapa sem filtro de doenca: uma so consulta classifica cada atendimento em todas as regras e os
     * pontos sao montados aqui. Antes era uma consulta geral e mais uma de 5 janelas por doenca da legenda,
     * o que passava do tempo de transacao. Mantem os mesmos limites e campos de mapaInterno.
     */
    /**
     * Regras com nomes diferentes da mesma doenca ("SRAG" e "Sindrome Respiratoria Aguda Grave") viram uma so no
     * mapa do municipio: o caso de qualquer uma delas passa a contar na primeira, uma vez por paciente, e as demais
     * ficam sem casos (somem da legenda). Mesma regra de nome do painel (chaveDoenca).
     */
    private void fundirRegrasDaMesmaDoenca(List<Object[]> rows, List<Map<String, Object>> regras) {
        int[] alvo = new int[regras.size()];
        Map<String, Integer> primeira = new LinkedHashMap<>();
        boolean haDuplicada = false;
        for (int i = 0; i < regras.size(); i++) {
            String nome = texto(regras.get(i).get("nome"));
            String chave = chaveDoenca(nome.isBlank() ? texto(regras.get(i).get("termos")) : nome);
            Integer ja = primeira.get(chave);
            if (ja == null) {
                primeira.put(chave, i);
                alvo[i] = i;
            } else {
                alvo[i] = ja;
                haDuplicada = true;
            }
        }
        if (!haDuplicada) return;
        for (Object[] row : rows) {
            for (int coluna = 13; coluna <= 15 && coluna < row.length; coluna++) {
                String csv = texto(row[coluna]);
                if (csv.isBlank()) continue;
                java.util.LinkedHashSet<String> novos = new java.util.LinkedHashSet<>();
                for (String indice : csv.split(",")) {
                    if (!indice.isBlank()) novos.add(String.valueOf(alvo[Integer.parseInt(indice.trim())]));
                }
                row[coluna] = String.join(",", novos);
            }
        }
    }

    private Response mapaTodasDoencas(LocalDate dataInicio, LocalDate dataFim, String unidade, String origem, List<Map<String, Object>> regras) {
        long diasPeriodo = java.time.temporal.ChronoUnit.DAYS.between(dataInicio, dataFim) + 1;
        List<Object[]> rows = varrerComHistorico(regras, dataInicio.minusDays(diasPeriodo * 4), dataFim, unidade, origem);
        // A decisao da vigilancia vale aqui tambem: descartado sai do mapa, dos totais e da media anterior.
        List<Map<String, String>> classificacoes = classificacoesPorIndice(regras);
        ClassificacaoCasoEpidemiologico.aplicar(rows, classificacoes);
        if (escopoMunicipal()) fundirRegrasDaMesmaDoenca(rows, regras);
        GeocodificacaoPacienteService.PadraoUnidade padraoUnidade = GeocodificacaoPacienteService.padraoDaUnidade(unidade);
        List<Map<String, RegiaoDoenca>> regioesPorRegra = new ArrayList<>();
        regras.forEach(regra -> regioesPorRegra.add(new LinkedHashMap<>()));
        java.util.Set<String> pacientesAtuais = new java.util.HashSet<>();
        java.util.Set<String> pacientesSemLocal = new java.util.HashSet<>();
        for (Object[] row : rows) {
            String paciente = texto(row[1]);
            boolean atual = !LocalDate.parse(texto(row[4]).substring(0, 10)).isBefore(dataInicio);
            if (atual && !texto(row[13]).isBlank()) pacientesAtuais.add(paciente);
            if (texto(row[13]).isBlank()) continue;
            double[] celula = celulaDoCaso((Number) row[5], (Number) row[6], texto(row[7]), texto(row[8]), texto(row[9]), padraoUnidade);
            if (celula == null) {
                if (atual) pacientesSemLocal.add(paciente);
                continue;
            }
            boolean aproximado = !temCoordenadaPropria((Number) row[5], (Number) row[6]);
            for (String indice : texto(row[13]).split(",")) {
                if (indice.isBlank()) continue;
                RegiaoDoenca regiao = regioesPorRegra.get(Integer.parseInt(indice))
                        .computeIfAbsent(celula[0] + ":" + celula[1], chave -> new RegiaoDoenca(celula[0], celula[1]));
                if (!atual) {
                    regiao.anteriores.add(paciente);
                    continue;
                }
                regiao.atuais.add(paciente);
                if (aproximado) regiao.aproximados.add(paciente);
                regiao.nomes.merge(texto(row[7]) + "|" + texto(row[8]), 1, Integer::sum);
                String classificacao = classificacoes.get(Integer.parseInt(indice)).get(ClassificacaoCasoEpidemiologico.chave(row[0], texto(row[2])));
                if (ClassificacaoCasoEpidemiologico.CONFIRMADO.equals(classificacao)) regiao.confirmados.add(paciente);
                if (ClassificacaoCasoEpidemiologico.PROVAVEL.equals(classificacao)) regiao.provaveis.add(paciente);
            }
        }
        long[][] contagemGhbam = contarDasLinhas(rows, regras.size(), dataInicio, dataFim, "GHBAM");
        long[][] contagemGpec = contarDasLinhas(rows, regras.size(), dataInicio, dataFim, "GPEC");
        List<Map<String, Object>> doencas = new ArrayList<>();
        List<Map<String, Object>> mencoesNegadas = new ArrayList<>();
        List<Map<String, Object>> semCriterio = new ArrayList<>();
        List<Map<String, Object>> regioesAbaixoMinimo = new ArrayList<>();
        List<Map<String, Object>> pontos = new ArrayList<>();
        long casosRegioesPequenasTotal = 0;
        for (int i = 0; i < regras.size(); i++) {
            Map<String, Object> regra = regras.get(i);
            String nome = texto(regra.get("nome"));
            LimitesRegra limites = limitesDe(regra);
            long casosGhbam = contagemGhbam[i][0];
            long casosGpec = contagemGpec[i][0];
            long casos = "GHBAM".equalsIgnoreCase(texto(origem)) ? casosGhbam
                    : "GPEC".equalsIgnoreCase(texto(origem)) ? casosGpec : casosGhbam + casosGpec;
            long negadas = contagemGhbam[i][1] + contagemGpec[i][1];
            long fora = contagemGhbam[i][2] + contagemGpec[i][2];
            // Caso confirmado sempre aparece, mesmo abaixo do minimo da doenca ou da regiao.
            // Visao do municipio: toda doenca da classificacao com caso entra na legenda e no mapa, inclusive as
            // regioes pequenas (quem tem essa visao ja lista os pacientes). Nas demais visoes valem os minimos.
            boolean municipal = escopoMunicipal();
            boolean naLegenda = casos >= (municipal ? 1 : limites.minimo()) || regioesPorRegra.get(i).values().stream().anyMatch(regiao -> !regiao.confirmados.isEmpty());
            if (negadas > 0 && (naLegenda || limites.cadastrada())) {
                Map<String, Object> mencao = new LinkedHashMap<>();
                mencao.put("nome", nome);
                mencao.put("casos", negadas);
                mencoesNegadas.add(mencao);
            }
            if (fora > 0 && limites.cadastrada()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("nome", nome);
                item.put("casos", fora);
                semCriterio.add(item);
            }
            if (!naLegenda) continue;
            // Ocorrencia aberta = doenca em curso na unidade: a regiao com casos nao volta a "dentro do esperado" no pico.
            boolean emCurso = limites.cadastrada() && ocorrenciaSistemaService.automaticaAberta(
                    ocorrenciaEpidemiologica(unidade, regra, new LinkedHashMap<>(), 0, 0)).isPresent();
            long pequenasDaDoenca = 0;
            boolean temPonto = false;
            for (RegiaoDoenca regiao : regioesPorRegra.get(i).values()) {
                long peso = regiao.atuais.size();
                if (peso <= 0) continue;
                if (peso < (municipal ? 1 : limites.minimoRegiao()) && regiao.confirmados.isEmpty()) {
                    pequenasDaDoenca += peso;
                    continue;
                }
                temPonto = true;
                String[] nomes = regiao.nomes.entrySet().stream().max(Map.Entry.comparingByValue())
                        .map(entrada -> entrada.getKey().split("\\|", -1)).orElse(new String[] { "", "" });
                double media = regiao.anteriores.size() / 4d;
                boolean alerta = peso >= limites.minimo() && (peso >= media * limites.fator() || emCurso);
                regiao.provaveis.removeAll(regiao.confirmados);
                Map<String, Object> ponto = new LinkedHashMap<>();
                ponto.put("emCurso", emCurso);
                ponto.put("casosConfirmados", (long) regiao.confirmados.size());
                ponto.put("casosProvaveis", (long) regiao.provaveis.size());
                ponto.put("latitude", regiao.latitude);
                ponto.put("longitude", regiao.longitude);
                ponto.put("peso", peso);
                ponto.put("bairro", nomes[0]);
                ponto.put("municipio", nomes.length > 1 ? nomes[1] : "");
                ponto.put("casosAproximados", (long) regiao.aproximados.size());
                ponto.put("origem", texto(origem).isBlank() ? "TODOS" : texto(origem));
                ponto.put("mediaAnterior", Math.round(media * 10) / 10d);
                ponto.put("sinalParaInvestigacao", alerta);
                ponto.put("nivel", alerta ? (peso >= limites.pesoAlto() || (media > 0 && peso >= media * 3) ? "ALTO" : "ATENCAO") : "NORMAL");
                ponto.put("doenca", nome);
                pontos.add(ponto);
            }
            adicionarRegioesAbaixoMinimo(regioesAbaixoMinimo, nome, pequenasDaDoenca);
            casosRegioesPequenasTotal += pequenasDaDoenca;
            // A legenda so lista doenca com regiao desenhavel: escolher outra deixaria o mapa vazio.
            if (temPonto) {
                Map<String, Object> opcao = new LinkedHashMap<>();
                opcao.put("id", regra.get("id"));
                opcao.put("nome", nome);
                opcao.put("termos", regra.get("termos"));
                opcao.put("casos", casos);
                opcao.put("casosGhbam", casosGhbam);
                opcao.put("casosGpec", casosGpec);
                opcao.put("casosMencaoNegada", negadas);
                doencas.add(opcao);
            }
        }
        pontos.sort((a, b) -> Long.compare(((Number) b.get("peso")).longValue(), ((Number) a.get("peso")).longValue()));
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("totalCasos", (long) pacientesAtuais.size());
        resposta.put("pontos", pontos);
        resposta.put("casosNoMapa", pontos.stream().mapToLong(p -> ((Number) p.get("peso")).longValue()).sum());
        resposta.put("casosSemLocalizacao", (long) pacientesSemLocal.size());
        resposta.put("casosRegioesPequenas", casosRegioesPequenasTotal);
        resposta.put("origem", texto(origem).isBlank() ? "GHBAM" : texto(origem));
        resposta.put("mencoesNegadas", mencoesNegadas);
        resposta.put("semCriterio", semCriterio);
        resposta.put("regioesAbaixoMinimo", regioesAbaixoMinimo);
        resposta.put("doencas", doencas);
        resposta.put("inicio", dataInicio.toString());
        resposta.put("fim", dataFim.toString());
        return Response.ok(resposta).build();
    }

    // Abaixo disso a doenca nem entra na legenda e nao gera sinal (definido pelo Marcelo).
    private static final int MINIMO_INVESTIGACAO = 20;
    private static final long MAPA_CACHE_MS = 5 * 60 * 1000L;
    private static final Map<String, Object[]> MAPA_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    // Banco por municipio: os caches sao estaticos e a chave "todas as unidades" se repete entre municipios.
    private static String porMunicipio(String chave) {
        return io.quarkus.arc.Arc.container().instance(br.com.iv.plataforma.municipio.MunicipioRoteamento.class)
                .get().atual() + "#" + chave;
    }

    /** Texto normalizado do BAM: os mesmos campos no mapa, na legenda, na analise e na lista de casos. */
    static final String TEXTO_BAM_SQL = """
            ' ' || REGEXP_REPLACE(TRANSLATE(LOWER(
              COALESCE(r.queixaprincipal,'') || ' ' || COALESCE(r.obsentrada,'') || ' ' ||
              COALESCE(a.anamnese,'') || ' ' || COALESCE(a.comentario,'') || ' ' ||
              COALESCE(a.risco,'') || ' ' ||
              COALESCE(t.diagnostico_provisorio,'') || ' ' || COALESCE(t.evolucao_prescricao,'') || ' ' ||
              COALESCE(t.obs_enfermagem,'') || ' ' || COALESCE(ai.frente,'') || ' ' || COALESCE(ai.verso,'') || ' ' ||
              COALESCE((SELECT string_agg(e1.relato, ' ') FROM atendimento e1 WHERE e1.bam=b.idbam),'') || ' ' ||
              COALESCE((SELECT string_agg(e2.relato, ' ') FROM evolucaopaciente e2 WHERE e2.nbam=b.idbam AND e2.inativo IS NOT TRUE),'') || ' ' ||
              COALESCE((SELECT string_agg(e3.relato, ' ') FROM evolucaopacienteenf e3 WHERE e3.nbam=b.idbam),'') || ' ' ||
              COALESCE((SELECT string_agg(e4.diagnostico, ' ') FROM novointernado e4 WHERE e4.nbam=b.idbam),'') || ' ' ||
              COALESCE((SELECT string_agg('""" + DefinicaoCasoEpidemiologico.TESTE_RAPIDO_REGISTRADO + """
' || tr.teste || ' reagente', ' ') FROM teste_rapido tr WHERE tr.idbam=b.idbam AND tr.resultado='REAGENTE' AND tr.cancelado_em IS NULL),'') || ' ' ||
              COALESCE((SELECT te.texto_busca FROM triagem_exposicao te WHERE te.idbam=b.idbam ORDER BY te.id DESC LIMIT 1),'')
            ), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g') || ' '
            """;

    /**
     * O BAM cumpre a definicao de caso depois de retirar as mencoes negadas. OFFSET 0 impede o
     * planner de repetir o regex a cada LIKE; o regex so roda nos textos que citam algum termo.
     */
    private static String filtroBamSql(String predicado) {
        return """
            SELECT 1 FROM registro r
            LEFT JOIN avaliacao a ON a.idavaliacao=b.avaliacao_idavaliacao
            LEFT JOIN tratamento t ON t.idtratamento=b.tratamento_idtratamento
            LEFT JOIN anamneseinternacao ai ON ai.nbam=b.idbam
            CROSS JOIN LATERAL (SELECT """ + TEXTO_BAM_SQL + """
             AS txt OFFSET 0) x
            CROSS JOIN LATERAL (SELECT CASE WHEN x.txt ILIKE ANY(CAST(string_to_array(:padroesDoenca, '|') AS text[]))
                THEN REGEXP_REPLACE(x.txt, :negacao, ' ', 'g') ELSE '' END AS limpo OFFSET 0) y
            WHERE r.idregistro=b.registro_idregistro
              AND """ + predicado + "\n";
    }

    /** Criterio de uma ou mais regras: condicao SQL sobre y.limpo, termos citados, regex de negacao e padroes do G-PEC. */
    /** padroesConferencia: termos especificos que poem na lista quem nao cumpre a definicao (ver termosConferencia). */
    record CriterioCaso(String predicado, String padroesCitados, String negacao, String padroesGpec, String padroesConferencia) {}

    CriterioCaso criterioCaso(List<Map<String, Object>> regras) {
        List<String> predicados = new ArrayList<>();
        java.util.Set<String> citados = new java.util.LinkedHashSet<>();
        java.util.Set<String> estruturados = new java.util.LinkedHashSet<>();
        java.util.Set<String> conferencia = new java.util.LinkedHashSet<>();
        for (Map<String, Object> regra : regras) {
            String nome = texto(regra.get("nome"));
            String termos = texto(regra.get("termos"));
            predicados.add(DefinicaoCasoEpidemiologico.predicadoSql("y.limpo", nome, termos));
            citados.addAll(DefinicaoCasoEpidemiologico.termosCitados(nome, termos));
            estruturados.addAll(DefinicaoCasoEpidemiologico.termosEstruturados(nome, termos));
            conferencia.addAll(DefinicaoCasoEpidemiologico.termosConferencia(nome, termos));
        }
        return new CriterioCaso(predicados.isEmpty() ? "FALSE" : "(" + String.join(" OR ", predicados) + ")",
                padroesDe(citados), regexMencaoNegada(String.join(",", citados)), padroesDe(estruturados), padroesDe(conferencia));
    }

    private static String padroesDe(java.util.Collection<String> termos) {
        return termos.stream().map(termo -> "% " + termo + " %").collect(java.util.stream.Collectors.joining("|"));
    }

    /** Regras ativas da unidade (sem filtro) ou a regra dos termos filtrados; termo avulso vira regra sem nome. */
    private List<Map<String, Object>> regrasDaConsulta(String unidade, String doenca) {
        List<Map<String, Object>> ativas = regrasMapa(unidade).stream()
                .filter(regra -> Boolean.TRUE.equals(regra.get("ativo")) && !texto(regra.get("termos")).isBlank())
                .toList();
        if (doenca.isBlank()) return ativas;
        List<Map<String, Object>> escolhidas = ativas.stream().filter(regra -> texto(regra.get("termos")).equals(doenca)).toList();
        return escolhidas.isEmpty() ? List.of(Map.<String, Object>of("nome", "", "termos", doenca)) : escolhidas;
    }

    private static void adicionarRegioesAbaixoMinimo(List<Map<String, Object>> lista, String nome, Object casos) {
        if (!(casos instanceof Number) || ((Number) casos).longValue() <= 0) return;
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("nome", nome);
        item.put("casos", ((Number) casos).longValue());
        lista.add(item);
    }

    private static void limparCaches() {
        MAPA_CACHE.clear();
        ALERTA_CACHE.clear();
        ANALISE_CACHE.clear();
    }

    /**
     * completo=false devolve so os pontos (usado para marcar a doenca de cada ponto),
     * sem total nem contagem por doenca, que so a consulta principal precisa.
     */
    private Response mapaInterno(String inicio, String fim, String unidade, String origem, String doenca, boolean completo) {
        try {
            LocalDate dataInicio = LocalDate.parse(texto(inicio));
            LocalDate dataFim = LocalDate.parse(texto(fim));
            if (dataFim.isBefore(dataInicio)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "A data final nao pode ser anterior a data inicial."))
                        .build();
            }
            if (dataInicio.plusDays(92).isBefore(dataFim)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "O intervalo maximo para o mapa epidemiologico e de 93 dias."))
                        .build();
            }
            // Cada unidade ve so o seu mapa: com JWT vale a unidade da sessao, nunca a
            // da query (unidade vazia faria as consultas devolverem todas as unidades).
            // Excecao: escopo=MUNICIPIO, so para quem tem permissao de vigilancia (escopoMunicipal).
            unidade = unidadeEfetiva(unidade);
            if (unidade.isBlank() && !escopoMunicipal()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login."))
                        .build();
            }
            garantirEstrutura();
            // Sem filtro, o mapa mostra os casos de todas as doenças monitoradas ativas,
            // e não todos os atendimentos do período (a legenda só lista essas doenças).
            List<Map<String, Object>> regrasConsulta = regrasDaConsulta(unidade, texto(doenca));
            CriterioCaso criterio = criterioCaso(regrasConsulta);
            String termosDoenca = regrasConsulta.stream().map(regra -> texto(regra.get("termos"))).collect(java.util.stream.Collectors.joining(","));
            if (termosDoenca.isBlank()) {
                Map<String, Object> vazio = new LinkedHashMap<>();
                vazio.put("totalCasos", 0);
                vazio.put("pontos", List.of());
                vazio.put("origem", texto(origem).isBlank() ? "GHBAM" : texto(origem));
                vazio.put("doencas", List.of());
                vazio.put("inicio", dataInicio.toString());
                vazio.put("fim", dataFim.toString());
                return Response.ok(vazio).build();
            }
            if (completo && texto(doenca).isBlank()) {
                return mapaTodasDoencas(dataInicio, dataFim, unidade, origem, regrasConsulta);
            }

            String sql = """
                    WITH fontes AS (
                        SELECT CAST(p.latitude AS double precision) AS latitude,
                               CAST(p.longitude AS double precision) AS longitude,
                               CAST(b.paciente_idpaciente AS varchar) AS origem_id,
                               NULLIF(UPPER(TRIM(p.bairro)), '') AS bairro,
                               NULLIF(UPPER(TRIM(p.municipio)), '') AS municipio,
                               NULLIF(UPPER(TRIM(p.estado)), '') AS estado,
                               CAST(b.data AS date) >= :inicio AS atual
                        FROM bam b
                        JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                        WHERE CAST(b.data AS date) BETWEEN :inicioBase AND :fim
                          AND (:unidade = '' OR b.unidade = :unidade)
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GHBAM')
                          AND (:doenca = '' OR EXISTS (
                    """ + filtroBamSql(criterio.predicado()) + """
                          ))
                        UNION ALL
                        SELECT d.latitude, d.longitude,
                               CAST(CONCAT('GPEC-', a.id_cidadao) AS varchar) AS origem_id,
                               NULLIF(UPPER(TRIM(d.bairro)), '') AS bairro,
                               CAST(NULL AS varchar) AS municipio,
                               CAST(NULL AS varchar) AS estado,
                               a.data_referencia >= :inicio AS atual
                        FROM aps_atendimento a
                        JOIN aps_cidadao c ON c.id = a.id_cidadao
                        LEFT JOIN aps_familia f ON f.id = c.id_familia
                        LEFT JOIN aps_domicilio d ON d.id = f.id_domicilio
                        WHERE a.data_referencia BETWEEN :inicioBase AND :fim
                          AND a.status <> 'CANCELADO'
                          AND (:unidade = '' OR UPPER(a.unidade) = UPPER(:unidade))
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GPEC')
                          AND (:doenca = '' OR EXISTS (
                              SELECT 1 FROM aps_problema pr
                              WHERE pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                                AND (' ' || REGEXP_REPLACE(TRANSLATE(LOWER(COALESCE(pr.descricao,'') || ' ' || COALESCE(pr.cid10,'') || ' ' || COALESCE(pr.ciap,'')), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g') || ' ')
                                    ILIKE ANY(CAST(string_to_array(:padroesGpec, '|') AS text[]))
                          ))
                    ), marcadas AS (
                        -- Sem coordenada, fora do Brasil ou no ponto padrao antigo de Itaguai
                        -- = sem localizacao propria; esses casos sao posicionados pelo bairro.
                        SELECT f.*, (latitude IS NOT NULL AND longitude IS NOT NULL
                                     AND latitude BETWEEN -34 AND 6 AND longitude BETWEEN -74 AND -33
                                     AND NOT (ABS(latitude - :latPadrao) < 0.000001
                                              AND ABS(longitude - :lonPadrao) < 0.000001)) AS localizado
                        FROM fontes f
                    ), concentracoes AS (
                        -- atual = periodo escolhido; o restante sao as 4 janelas anteriores
                        -- de mesmo tamanho, base historica da mesma regiao.
                        -- O ponto e o centro da celula (~1 km), nunca o endereco do paciente.
                        SELECT ROUND(CAST(latitude AS numeric), 2) AS latitude,
                               ROUND(CAST(longitude AS numeric), 2) AS longitude,
                               COUNT(DISTINCT origem_id) FILTER (WHERE atual) AS peso,
                               MODE() WITHIN GROUP (ORDER BY bairro) FILTER (WHERE atual) AS bairro,
                               MODE() WITHIN GROUP (ORDER BY municipio) FILTER (WHERE atual) AS municipio,
                               COUNT(DISTINCT origem_id) FILTER (WHERE NOT atual) AS base,
                               CAST(NULL AS varchar) AS estado
                        FROM marcadas
                        WHERE localizado
                        GROUP BY 1, 2
                        UNION ALL
                        SELECT NULL, NULL,
                               COUNT(DISTINCT origem_id) FILTER (WHERE atual),
                               bairro, municipio,
                               COUNT(DISTINCT origem_id) FILTER (WHERE NOT atual),
                               estado
                        FROM marcadas
                        WHERE NOT localizado
                        GROUP BY bairro, municipio, estado
                    )
                    SELECT latitude, longitude, peso, bairro, municipio, base, estado
                    FROM concentracoes
                    """;
            @SuppressWarnings("unchecked")
            long diasPeriodo = java.time.temporal.ChronoUnit.DAYS.between(dataInicio, dataFim) + 1;
            List<Object[]> rows = em.createNativeQuery(sql)
                    .setParameter("inicio", dataInicio)
                    .setParameter("inicioBase", dataInicio.minusDays(diasPeriodo * 4))
                    .setParameter("fim", dataFim)
                    .setParameter("unidade", texto(unidade))
                    .setParameter("origem", texto(origem))
                    .setParameter("doenca", termosDoenca)
                    .setParameter("padroesDoenca", criterio.padroesCitados())
                    .setParameter("padroesGpec", criterio.padroesGpec())
                    .setParameter("negacao", criterio.negacao())
                    .setParameter("acentos", ACENTOS)
                    .setParameter("semAcentos", SEM_ACENTOS)
                    .setParameter("latPadrao", GeocodificacaoPacienteService.LATITUDE_PADRAO)
                    .setParameter("lonPadrao", GeocodificacaoPacienteService.LONGITUDE_PADRAO)
                    .getResultList();

            // Casos sem localizacao propria vao para o centro do bairro/municipio (ou o
            // ponto da unidade) e somam na celula de ~1 km correspondente. Celula:
            // [latitude, longitude, peso, base, aproximados, maior peso que deu o nome].
            Map<String, double[]> celulas = new LinkedHashMap<>();
            Map<String, String[]> nomesCelula = new LinkedHashMap<>();
            GeocodificacaoPacienteService.PadraoUnidade padraoUnidade = null;
            long casosSemLocalizacao = 0;
            for (Object[] row : rows) {
                long pesoLinha = ((Number) row[2]).longValue();
                boolean aproximado = row[0] == null || row[1] == null;
                double[] coordenada;
                if (aproximado) {
                    if (padraoUnidade == null) padraoUnidade = GeocodificacaoPacienteService.padraoDaUnidade(unidade);
                    coordenada = GeocodificacaoPacienteService.coordenadaAproximada(texto(row[3]), texto(row[4]), texto(row[6]), padraoUnidade);
                    if (coordenada == null) {
                        casosSemLocalizacao += pesoLinha;
                        continue;
                    }
                } else {
                    coordenada = new double[] { ((Number) row[0]).doubleValue(), ((Number) row[1]).doubleValue() };
                }
                double latitude = Math.round(coordenada[0] * 100) / 100d;
                double longitude = Math.round(coordenada[1] * 100) / 100d;
                String chave = latitude + ":" + longitude;
                double[] celula = celulas.computeIfAbsent(chave, k -> new double[] { latitude, longitude, 0, 0, 0, -1 });
                celula[2] += pesoLinha;
                celula[3] += ((Number) row[5]).longValue();
                if (aproximado) celula[4] += pesoLinha;
                if (pesoLinha > celula[5]) {
                    celula[5] = pesoLinha;
                    nomesCelula.put(chave, new String[] { texto(row[3]), texto(row[4]) });
                }
            }

            String totalSql = """
                    SELECT COUNT(DISTINCT origem_id) FROM (
                        SELECT CAST(b.paciente_idpaciente AS varchar) AS origem_id
                        FROM bam b
                        WHERE CAST(b.data AS date) BETWEEN :inicio AND :fim
                          AND (:unidade = '' OR b.unidade = :unidade)
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GHBAM')
                          AND (:doenca = '' OR EXISTS (
                    """ + filtroBamSql(criterio.predicado()) + """
                          ))
                        UNION ALL
                        SELECT CAST(CONCAT('GPEC-', a.id_cidadao) AS varchar) AS origem_id
                        FROM aps_atendimento a
                        WHERE a.data_referencia BETWEEN :inicio AND :fim
                          AND a.status <> 'CANCELADO'
                          AND (:unidade = '' OR UPPER(a.unidade) = UPPER(:unidade))
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GPEC')
                          AND (:doenca = '' OR EXISTS (
                              SELECT 1 FROM aps_problema pr
                              WHERE pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                                AND (' ' || REGEXP_REPLACE(TRANSLATE(LOWER(COALESCE(pr.descricao,'') || ' ' || COALESCE(pr.cid10,'') || ' ' || COALESCE(pr.ciap,'')), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g') || ' ')
                                    ILIKE ANY(CAST(string_to_array(:padroesGpec, '|') AS text[]))
                          ))
                    ) fontes
                    """;
            Number total = !completo ? Integer.valueOf(0) : (Number) em.createNativeQuery(totalSql)
                    .setParameter("inicio", dataInicio)
                    .setParameter("fim", dataFim)
                    .setParameter("unidade", texto(unidade))
                    .setParameter("origem", texto(origem))
                    .setParameter("doenca", termosDoenca)
                    .setParameter("padroesDoenca", criterio.padroesCitados())
                    .setParameter("padroesGpec", criterio.padroesGpec())
                    .setParameter("negacao", criterio.negacao())
                    .setParameter("acentos", ACENTOS)
                    .setParameter("semAcentos", SEM_ACENTOS)
                    .getSingleResult();

            // Com doenca filtrada valem o minimo e o fator da regra; o catalogo padrao segue o minimo geral.
            LimitesRegra limites = limitesDaRegra(unidade, texto(doenca));
            List<Map<String, Object>> pontos = new ArrayList<>();
            long casosRegioesPequenas = 0;
            for (Map.Entry<String, double[]> entrada : celulas.entrySet()) {
                double[] celula = entrada.getValue();
                long peso = (long) celula[2];
                if (peso <= 0) continue;
                // Quem tem a visao do municipio ja pode listar os pacientes; com uma doenca escolhida o mapa mostra
                // tambem as regioes pequenas, senao doenca rara (poucos casos) ficaria sem nenhum ponto.
                int minimoRegiao = escopoMunicipal() ? 1 : limites.minimoRegiao();
                if (peso < minimoRegiao) {
                    casosRegioesPequenas += peso;
                    continue;
                }
                String[] nomes = nomesCelula.getOrDefault(entrada.getKey(), new String[] { "", "" });
                Map<String, Object> ponto = new LinkedHashMap<>();
                ponto.put("latitude", celula[0]);
                ponto.put("longitude", celula[1]);
                ponto.put("peso", peso);
                // Bairro e município predominantes da região (agregado, nunca do paciente).
                ponto.put("bairro", nomes[0]);
                ponto.put("municipio", nomes[1]);
                // Casos posicionados pelo bairro/município/unidade, sem endereço localizado.
                ponto.put("casosAproximados", (long) celula[4]);
                ponto.put("origem", texto(origem).isBlank() ? "TODOS" : texto(origem));
                // Mesma regra de sinal do analisar(): minimo e fator sobre a media das
                // janelas anteriores de mesmo tamanho.
                double media = celula[3] / 4d;
                boolean alerta = peso >= limites.minimo() && peso >= media * limites.fator();
                ponto.put("mediaAnterior", Math.round(media * 10) / 10d);
                ponto.put("sinalParaInvestigacao", alerta);
                ponto.put("nivel", alerta ? (peso >= limites.pesoAlto() || (media > 0 && peso >= media * 3) ? "ALTO" : "ATENCAO") : "NORMAL");
                pontos.add(ponto);
            }
            pontos.sort((a, b) -> Long.compare(((Number) b.get("peso")).longValue(), ((Number) a.get("peso")).longValue()));

            long casosNoMapa = pontos.stream()
                    .mapToLong(p -> ((Number) p.get("peso")).longValue())
                    .sum();
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("totalCasos", total == null ? 0 : total.longValue());
            resposta.put("pontos", pontos);
            resposta.put("casosNoMapa", casosNoMapa);
            resposta.put("casosSemLocalizacao", casosSemLocalizacao);
            resposta.put("casosRegioesPequenas", casosRegioesPequenas);
            resposta.put("origem", texto(origem).isBlank() ? "GHBAM" : texto(origem));
            List<Map<String, Object>> doencas = new ArrayList<>();
            List<Map<String, Object>> regrasAtivas = new ArrayList<>();
            if (completo) {
                for (Map<String, Object> regra : regrasMapa(unidade)) {
                    if (Boolean.TRUE.equals(regra.get("ativo"))) regrasAtivas.add(regra);
                }
            }
            // Uma consulta por fonte conta todas as doencas (antes: 2 consultas por doenca).
            long[][] contagemGhbam = "GPEC".equalsIgnoreCase(texto(origem)) ? new long[regrasAtivas.size()][3]
                    : contarPorRegra(unidade, regrasAtivas, dataInicio, dataFim, false);
            long[][] contagemGpec = "GHBAM".equalsIgnoreCase(texto(origem)) ? new long[regrasAtivas.size()][3]
                    : contarPorRegra(unidade, regrasAtivas, dataInicio, dataFim, true);
            // Atendimentos que so citam o termo negando: fora da contagem, mas visiveis para conferencia.
            List<Map<String, Object>> mencoesNegadas = new ArrayList<>();
            List<Map<String, Object>> semCriterio = new ArrayList<>();
            for (int indiceRegra = 0; indiceRegra < regrasAtivas.size(); indiceRegra++) {
                Map<String, Object> regra = regrasAtivas.get(indiceRegra);
                long casosGhbam = contagemGhbam[indiceRegra][0];
                long casosGpec = contagemGpec[indiceRegra][0];
                long negadas = contagemGhbam[indiceRegra][1] + contagemGpec[indiceRegra][1];
                long casos = "GHBAM".equalsIgnoreCase(texto(origem)) ? casosGhbam
                        : "GPEC".equalsIgnoreCase(texto(origem)) ? casosGpec : casosGhbam + casosGpec;
                LimitesRegra limitesLegenda = limitesDe(regra);
                // Visao do municipio: todas as doencas da classificacao com caso entram na legenda e no mapa
                // (as regioes pequenas tambem; ver minimoRegiao). Nas demais visoes vale o minimo da regra.
                boolean naLegenda = casos >= (escopoMunicipal() ? 1 : limitesLegenda.minimo());
                if (naLegenda) {
                    Map<String, Object> opcao = new LinkedHashMap<>();
                    opcao.put("id", regra.get("id"));
                    opcao.put("nome", regra.get("nome"));
                    opcao.put("termos", regra.get("termos"));
                    opcao.put("casos", casos);
                    opcao.put("casosGhbam", casosGhbam);
                    opcao.put("casosGpec", casosGpec);
                    opcao.put("casosMencaoNegada", negadas);
                    doencas.add(opcao);
                }
                if (negadas > 0 && (naLegenda || limitesLegenda.cadastrada())) {
                    Map<String, Object> mencao = new LinkedHashMap<>();
                    mencao.put("nome", regra.get("nome"));
                    mencao.put("casos", negadas);
                    mencoesNegadas.add(mencao);
                }
                long foraDoCriterio = contagemGhbam[indiceRegra][2] + contagemGpec[indiceRegra][2];
                if (foraDoCriterio > 0 && limitesLegenda.cadastrada()) {
                    Map<String, Object> fora = new LinkedHashMap<>();
                    fora.put("nome", regra.get("nome"));
                    fora.put("casos", foraDoCriterio);
                    semCriterio.add(fora);
                }
            }
            resposta.put("mencoesNegadas", mencoesNegadas);
            resposta.put("semCriterio", semCriterio);
            List<Map<String, Object>> regioesAbaixoMinimo = new ArrayList<>();
            resposta.put("regioesAbaixoMinimo", regioesAbaixoMinimo);
            // Quando todas as doenças são consultadas, cada círculo precisa manter
            // a doença que o originou. Reutiliza o mesmo endpoint com o filtro de
            // cada regra, sempre passando a unidade efetiva da sessão/JWT.
            if (completo && texto(doenca).isBlank()) {
                // So as doencas da legenda (acima do minimo) aparecem no mapa.
                List<Map<String, Object>> pontosPorDoenca = new ArrayList<>();
                // A legenda/seletor so lista doenca que tem regiao desenhavel no mapa;
                // escolher uma doenca sem nenhum ponto deixaria o mapa vazio.
                List<Map<String, Object>> doencasNoMapa = new ArrayList<>();
                for (Map<String, Object> doencaMapa : doencas) {
                    String termos = texto(doencaMapa.get("termos"));
                    Response respostaDoenca = mapaInterno(inicio, fim, unidade, origem, termos, false);
                    if (respostaDoenca.getStatus() != 200 || !(respostaDoenca.getEntity() instanceof Map)) continue;
                    adicionarRegioesAbaixoMinimo(regioesAbaixoMinimo, texto(doencaMapa.get("nome")),
                            ((Map<?, ?>) respostaDoenca.getEntity()).get("casosRegioesPequenas"));
                    Object pontosDaDoenca = ((Map<?, ?>) respostaDoenca.getEntity()).get("pontos");
                    if (!(pontosDaDoenca instanceof List<?>) || ((List<?>) pontosDaDoenca).isEmpty()) continue;
                    doencasNoMapa.add(doencaMapa);
                    for (Object item : (List<?>) pontosDaDoenca) {
                        if (!(item instanceof Map<?, ?>)) continue;
                        Map<String, Object> pontoDoenca = new LinkedHashMap<>();
                        ((Map<?, ?>) item).forEach((chavePonto, valorPonto) -> pontoDoenca.put(String.valueOf(chavePonto), valorPonto));
                        pontoDoenca.put("doenca", texto(doencaMapa.get("nome")));
                        pontosPorDoenca.add(pontoDoenca);
                    }
                }
                doencas = doencasNoMapa;
                resposta.put("pontos", pontosPorDoenca);
                resposta.put("casosNoMapa", pontosPorDoenca.stream().mapToLong(p -> ((Number) p.get("peso")).longValue()).sum());
            } else if (!texto(doenca).isBlank()) {
                String nomeDoenca = regrasMapa(unidade).stream()
                        .filter(regra -> texto(regra.get("termos")).equals(texto(doenca)))
                        .map(regra -> texto(regra.get("nome")))
                        .findFirst()
                        .orElse(texto(doenca));
                pontos.forEach(ponto -> ponto.put("doenca", nomeDoenca));
                adicionarRegioesAbaixoMinimo(regioesAbaixoMinimo, nomeDoenca, casosRegioesPequenas);
            }
            resposta.put("doencas", doencas);
            resposta.put("inicio", dataInicio.toString());
            resposta.put("fim", dataFim.toString());
            return Response.ok(resposta).build();
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "As datas devem estar no formato YYYY-MM-DD."))
                    .build();
        } catch (Exception e) {
            LOG.error("Falha ao carregar mapa epidemiologico agregado", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel consultar o mapa epidemiologico."))
                    .build();
        }
    }

    /**
     * Selo do InfoDengue do municipio da requisicao (dengue, chikungunya, zika). Fica sob "mapa/" para herdar
     * as permissoes do mapa. So' informativo: nao entra em regra, alerta ou contagem; nunca espera a internet.
     */
    @GET @Path("mapa/infodengue")
    public Response infoDengue() {
        try {
            String municipio = io.quarkus.arc.Arc.container()
                    .instance(br.com.iv.plataforma.municipio.MunicipioRoteamento.class).get().atual();
            return Response.ok(io.quarkus.arc.Arc.container()
                    .instance(br.com.iv.service.InfoDengueService.class).get().resumo(municipio)).build();
        } catch (Exception e) {
            LOG.warn("InfoDengue indisponivel: " + e.getMessage());
            return Response.ok(Map.of("ligado", false, "doencas", Map.of())).build();
        }
    }

    // Janela da lista: uma semana epidemiologica (os semanais); os imediatos mostram o prazo de 24 h vencido.
    private static final int DIAS_NOTIFICACAO_IMEDIATA = 6;
    private static final Map<String, Object[]> NOTIFICACAO_IMEDIATA_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Atendimentos dos ultimos dias cujo texto cita agravo de notificacao IMEDIATA (sem mencao negada) e que
     * ainda nao tem ficha SINAN enviada. So lembra a vigilancia: nao diagnostica nem cria ficha.
     * Rota "vigilancia-epidemiologica" = vigilancia, CCIH e adm (lista pacientes; leitura registrada no log).
     */
    @GET @Path("notificacao-imediata")
    @Transactional
    public Response notificacaoImediata(@QueryParam("unidade") String unidadeInformada, @QueryParam("dias") Integer diasInformados) {
        try {
            String unidade = unidadeEfetiva(unidadeInformada);
            // Padrao: 1 semana. Ate 31 dias para conferir um periodo maior (ex.: revisao mensal da vigilancia).
            int diasAtras = diasInformados == null ? DIAS_NOTIFICACAO_IMEDIATA : Math.max(0, Math.min(30, diasInformados - 1));
            String chave = porMunicipio(LocalDate.now() + "|" + unidade + "|" + diasAtras);
            Object[] cache = NOTIFICACAO_IMEDIATA_CACHE.get(chave);
            if (cache != null && System.currentTimeMillis() - (Long) cache[0] < 5 * 60 * 1000L) {
                return Response.ok(cache[1]).build();
            }
            List<String> termos = NotificacaoImediataCatalogo.todosTermos();
            LocalDate fim = LocalDate.now();
            @SuppressWarnings("unchecked")
            List<Object[]> brutas = em.createNativeQuery(sqlVarredura())
                    .setParameter("inicio", fim.minusDays(diasAtras))
                    .setParameter("fim", fim)
                    .setParameter("unidade", texto(unidade))
                    .setParameter("origem", "GHBAM")
                    .setParameter("padroes", padroesDe(termos))
                    .setParameter("acentos", ACENTOS)
                    .setParameter("semAcentos", SEM_ACENTOS)
                    .getResultList();
            java.util.regex.Pattern negacao = java.util.regex.Pattern.compile(regexMencaoNegada(String.join(",", termos)));
            Map<String, Map<String, Object>> porBam = new LinkedHashMap<>();
            for (Object[] linha : brutas) {
                if (!"GHBAM".equals(texto(linha[0]))) continue;
                String textoSemNegacao = negacao.matcher(" " + texto(linha[13]) + " ").replaceAll(" ");
                List<NotificacaoImediataCatalogo.Agravo> citados = NotificacaoImediataCatalogo.agravosCitados(textoSemNegacao);
                if (citados.isEmpty()) continue;
                List<String> agravos = citados.stream().map(NotificacaoImediataCatalogo.Agravo::nome).toList();
                // A ficha sugerida e a do primeiro agravo imediato (se houver); o profissional pode trocar na tela.
                NotificacaoImediataCatalogo.Agravo principal = citados.stream().filter(NotificacaoImediataCatalogo.Agravo::imediata).findFirst().orElse(citados.get(0));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("bam", texto(linha[2]));
                item.put("idpaciente", texto(linha[1]));
                item.put("paciente", texto(linha[3]));
                item.put("dataAtendimento", linha[4] == null ? null : String.valueOf(linha[4]));
                item.put("setor", texto(linha[10]));
                item.put("diagnostico", texto(linha[12]));
                item.put("agravos", agravos);
                item.put("imediata", principal.imediata());
                item.put("agravoPrincipal", principal.nome());
                item.put("tipoFicha", principal.tipoFicha());
                // Por que entrou: trecho do texto (normalizado) em volta do termo. Lista ja e nominal e restrita.
                item.put("trecho", NotificacaoImediataCatalogo.trecho(textoSemNegacao, principal));
                item.put("ficha", "SEM_FICHA");
                porBam.putIfAbsent(texto(linha[2]), item);
            }
            acrescentarSuspeitosPorDefinicao(porBam, unidade, fim.minusDays(diasAtras), fim);
            if (!porBam.isEmpty()) {
                String bams = porBam.keySet().stream().collect(java.util.stream.Collectors.joining(",", "{", "}"));
                @SuppressWarnings("unchecked") List<Object[]> fichas = em.createNativeQuery(
                        "SELECT CAST(idbam AS varchar), status FROM notificacao_sinan WHERE idbam = ANY(CAST(:bams AS int[]))")
                        .setParameter("bams", bams).getResultList();
                for (Object[] ficha : fichas) {
                    // Ficha enviada (qualquer status alem de rascunho) tira o paciente da lista; rascunho continua pendente.
                    if ("RASCUNHO".equals(texto(ficha[1]))) {
                        Map<String, Object> item = porBam.get(texto(ficha[0]));
                        if (item != null && "SEM_FICHA".equals(item.get("ficha"))) item.put("ficha", "RASCUNHO");
                    } else {
                        porBam.remove(texto(ficha[0]));
                    }
                }
            }
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("geradoEm", java.time.LocalDateTime.now().toString());
            resposta.put("dias", diasAtras + 1);
            // Imediatos primeiro; dentro de cada grupo, o atendimento mais recente.
            List<Map<String, Object>> itens = new ArrayList<>(porBam.values());
            itens.sort(java.util.Comparator.comparing((Map<String, Object> i) -> !Boolean.TRUE.equals(i.get("imediata"))));
            resposta.put("itens", itens);
            resposta.put("aviso", "Texto do atendimento cita agravo de notificação compulsória ou cumpre a definição de caso suspeito de agravo imediato monitorado. Não é diagnóstico: confira o caso; imediatos em até 24 h, os demais na semana.");
            NOTIFICACAO_IMEDIATA_CACHE.put(chave, new Object[] { System.currentTimeMillis(), resposta });
            LOG.infof("VIGILANCIA notificacao-imediata unidade=%s itens=%d", unidade, porBam.size());
            return Response.ok(resposta).build();
        } catch (Exception e) {
            LOG.error("Falha na lista de notificacao imediata", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Não foi possível montar a lista de notificação imediata.")).build();
        }
    }

    /**
     * Agravo de notificacao IMEDIATA da Lista Nacional que a regra ativa monitora (pelo nome e termos da regra), ou null.
     * So os imediatos: suspeito de MERS, meningite, sarampo etc. precisa de ficha em 24 h mesmo sem o nome escrito.
     * Agravo semanal (ex.: dengue) segue so pelo nome citado, senao toda sindrome febril viraria notificacao de dengue.
     */
    static NotificacaoImediataCatalogo.Agravo agravoImediatoDaRegra(String nome, String termos) {
        String texto = " " + String.join(" ", DefinicaoCasoEpidemiologico.normalizar(nome + "," + termos)) + " ";
        return NotificacaoImediataCatalogo.agravosCitados(texto).stream()
                .filter(NotificacaoImediataCatalogo.Agravo::imediata).findFirst().orElse(null);
    }

    /** Atendimentos que cumprem a definicao de caso de regra ativa de agravo imediato entram na lista, mesmo sem citar o nome. */
    private void acrescentarSuspeitosPorDefinicao(Map<String, Map<String, Object>> porBam, String unidade, LocalDate inicio, LocalDate fim) {
        List<Map<String, Object>> regras = new ArrayList<>();
        List<NotificacaoImediataCatalogo.Agravo> agravos = new ArrayList<>();
        for (Map<String, Object> regra : regras(unidade)) {
            if (!Boolean.TRUE.equals(regra.get("ativo")) || texto(regra.get("termos")).isBlank()) continue;
            NotificacaoImediataCatalogo.Agravo agravo = agravoImediatoDaRegra(texto(regra.get("nome")), texto(regra.get("termos")));
            if (agravo == null) continue;
            regras.add(regra);
            agravos.add(agravo);
        }
        if (regras.isEmpty()) return;
        for (Object[] linha : varrer(regras, inicio, fim, unidade, "GHBAM")) {
            if (!"GHBAM".equals(texto(linha[0]))) continue;
            String casos = texto(linha[13]);
            if (casos.isBlank() || porBam.containsKey(texto(linha[2]))) continue;
            int indice = Integer.parseInt(casos.split(",")[0].trim());
            NotificacaoImediataCatalogo.Agravo agravo = agravos.get(indice);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bam", texto(linha[2]));
            item.put("idpaciente", texto(linha[1]));
            item.put("paciente", texto(linha[3]));
            item.put("dataAtendimento", linha[4] == null ? null : String.valueOf(linha[4]));
            item.put("setor", texto(linha[10]));
            item.put("diagnostico", texto(linha[12]));
            item.put("agravos", List.of(agravo.nome()));
            item.put("imediata", true);
            item.put("agravoPrincipal", agravo.nome());
            item.put("tipoFicha", agravo.tipoFicha());
            item.put("trecho", "cumpre a definição de caso suspeito da regra \"" + texto(regras.get(indice).get("nome")) + "\"");
            item.put("porDefinicao", true);
            item.put("ficha", "SEM_FICHA");
            porBam.put(texto(linha[2]), item);
        }
    }

    /**
     * Aumentos fora da lista monitorada: agrupa os diagnosticos do periodo (texto do
     * diagnostico provisorio no GHBAM; CID-10/CIAP do problema do atendimento no G-PEC)
     * e devolve os que passaram de 2x a media das 4 janelas anteriores. So agregados.
     */
    /** Prazo de investigacao de obito materno/MIF (Portaria 1.119/2008) e infantil (Portaria 72/2010). */
    static final int DIAS_INVESTIGACAO_OBITO = 120;

    /** Mesma lista de obitos do Sumario de Obito; em escopo municipal (unidade vazia) vale para todas as unidades. */
    static final String SQL_OBITOS_INVESTIGACAO = SumarioObitoController.SQL_OBITOS
            .replace("b.unidade = :unidade", "(:unidade = '' OR b.unidade = :unidade)")
            .replace("s.unidade = :unidade", "s.unidade = b.unidade");

    /**
     * Obitos dos ultimos 120 dias com investigacao obrigatoria (materno, mulher em idade fertil,
     * infantil), com ou sem Sumario de Obito. So lembra a vigilancia: nao abre investigacao sozinho.
     */
    @GET @Path("obitos-investigacao")
    @Transactional
    public Response obitosInvestigacao(@QueryParam("unidade") String unidadeInformada) {
        String unidade = unidadeEfetiva(unidadeInformada);
        List<?> linhas = em.createNativeQuery(SQL_OBITOS_INVESTIGACAO).setParameter("unidade", unidade).getResultList();
        LocalDate limite = LocalDate.now().minusDays(DIAS_INVESTIGACAO_OBITO);
        List<Object[]> candidatos = new ArrayList<>();
        List<Integer> idsSumario = new ArrayList<>();
        List<String> bams = new ArrayList<>();
        for (Object linha : linhas) {
            Object[] c = (Object[]) linha;
            LocalDate dataObito = ObitoInvestigacao.data(texto(c[15]));
            if (dataObito == null || dataObito.isBefore(limite)) continue;
            candidatos.add(c);
            bams.add(texto(c[0]));
            if (c[19] instanceof Number id) idsSumario.add(id.intValue());
        }
        Map<Integer, Object[]> sumarios = new java.util.HashMap<>();
        if (!idsSumario.isEmpty()) {
            for (Object linha : em.createNativeQuery("SELECT id, periodomulher, investigacaotipo, numerodo FROM sumarioobito WHERE id IN (:ids)")
                    .setParameter("ids", idsSumario).getResultList()) {
                Object[] s = (Object[]) linha;
                sumarios.put(((Number) s[0]).intValue(), s);
            }
        }
        Map<String, Object[]> ciencias = new java.util.HashMap<>();
        if (!bams.isEmpty()) {
            for (Object linha : em.createNativeQuery("SELECT unidade, bam, ciente_por, ciente_em FROM obito_investigacao_ciencia WHERE bam IN (:bams)")
                    .setParameter("bams", bams).getResultList()) {
                Object[] k = (Object[]) linha;
                ciencias.put(texto(k[0]) + "|" + texto(k[1]), k);
            }
        }
        List<Map<String, Object>> itens = new ArrayList<>();
        for (Object[] c : candidatos) {
            Object[] s = c[19] instanceof Number id ? sumarios.get(id.intValue()) : null;
            boolean sumarioAtivo = s != null && !"CANCELADO".equals(texto(c[20]));
            LocalDate dataObito = ObitoInvestigacao.data(texto(c[15]));
            String tipo = sumarioAtivo && !texto(s[2]).isBlank() ? texto(s[2])
                    : ObitoInvestigacao.classificar(texto(c[5]), texto(c[4]), texto(c[3]), dataObito, sumarioAtivo ? texto(s[1]) : null);
            if (tipo == null) continue;
            Object[] k = ciencias.get(texto(c[26]) + "|" + texto(c[0]));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bam", texto(c[0]));
            item.put("unidade", texto(c[26]));
            item.put("paciente", texto(c[1]));
            item.put("prontuario", texto(c[2]));
            item.put("sexo", texto(c[5]));
            item.put("idade", texto(c[4]));
            item.put("dataObito", dataObito.toString());
            item.put("prazoInvestigacao", dataObito.plusDays(DIAS_INVESTIGACAO_OBITO).toString());
            item.put("tipo", tipo);
            item.put("temSumario", sumarioAtivo);
            item.put("numeroDO", sumarioAtivo ? texto(s[3]) : "");
            item.put("cientePor", k == null ? "" : texto(k[2]));
            item.put("cienteEm", k == null ? "" : texto(k[3]));
            itens.add(item);
        }
        // Sem ciencia primeiro; dentro de cada grupo, o obito mais antigo (prazo mais perto) primeiro.
        itens.sort(java.util.Comparator.<Map<String, Object>, Boolean>comparing(i -> !texto(i.get("cientePor")).isBlank())
                .thenComparing(i -> texto(i.get("dataObito"))));
        return Response.ok(Map.of("dias", DIAS_INVESTIGACAO_OBITO, "itens", itens)).build();
    }

    /**
     * Ficha completa de um obito da lista acima (selo do tipo): identificacao, internacao, resumo de
     * alta, Sumario de Obito integral, classificacao, prazo e ciencia. So leitura; mesmo escopo da lista.
     */
    @GET @Path("obitos-investigacao/{bam}")
    @Transactional
    public Response obitoInvestigacaoDetalhe(@PathParam("bam") String bam, @QueryParam("unidade") String unidadeInformada) {
        if (bam == null || !bam.matches("\\d{1,9}")) return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "BAM invalido.")).build();
        Map<String, Object> item = detalheObito(bam, unidadeEfetiva(unidadeInformada));
        if (item == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Obito nao encontrado nesta unidade.")).build();
        return Response.ok(item).build();
    }

    static final String PROMPT_OBITO_SISTEMA = """
            Voce apoia o nucleo de vigilancia epidemiologica hospitalar no Brasil (SUS) diante de um obito com
            investigacao obrigatoria (Portaria GM/MS 1.119/2008: materno e mulher em idade fertil; Portaria
            GM/MS 72/2010: infantil e fetal). Responda em portugues do Brasil, em Markdown curto, com as secoes:
            1. Visao do caso (2 a 4 linhas; aponte se ha indicio de morte materna presumivel ou nao declarada).
            2. Para onde enviar (documentos e destinos: D.O., ficha de investigacao cabivel, SIM, SINAN se houver
               agravo, Comite de Mortalidade Materna/Infantil, vigilancia municipal; diga o prazo).
            3. Quem avisar (setores e funcoes, internos e externos, em ordem de prioridade).
            4. Pendencias nos dados (o que falta ou parece inconsistente).
            Considere tambem outras situacoes: causa externa (D.O. pelo IML e autoridade policial), causa basica
            mal definida (SVO), agravo de notificacao (SINAN), D.O. sem numero, prazo vencido e sumario ausente.
            Use so os dados recebidos; quando faltar dado, diga que falta. Nao invente nomes, numeros ou contatos.
            Termine com: "Apoio a decisao: a posicao final e do medico especialista e da comissao de obito."
            """;

    /** Visao da IA sobre o obito: para onde enviar e quem avisar. Sem nome, endereco ou telefone. Apoio apenas. */
    @POST @Path("obitos-investigacao/{bam}/analise-ia")
    @Transactional
    public Response obitoInvestigacaoAnaliseIa(@PathParam("bam") String bam, @QueryParam("unidade") String unidadeInformada) {
        if (bam == null || !bam.matches("\\d{1,9}")) return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "BAM invalido.")).build();
        Map<String, Object> d = detalheObito(bam, unidadeEfetiva(unidadeInformada));
        if (d == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Obito nao encontrado nesta unidade.")).build();
        br.com.iv.entity.SumarioObito s = (br.com.iv.entity.SumarioObito) d.get("sumario");
        boolean ativo = Boolean.TRUE.equals(d.get("temSumario"));
        StringBuilder t = new StringBuilder();
        t.append("Tipo de investigacao: ").append(d.get("tipo")).append('\n')
         .append("Sexo: ").append(d.get("sexo")).append(" | Idade: ").append(d.get("idade")).append(" (anos completos: ").append(d.get("anosCompletos")).append(")\n")
         .append("Data do obito: ").append(d.get("dataObito")).append(" | Prazo da investigacao: ").append(d.get("prazoInvestigacao")).append('\n')
         .append("Internacao: ").append(d.get("dataInternacao")).append(" | Setor: ").append(d.get("setor")).append('\n')
         .append("Resumo de alta: ").append(Boolean.TRUE.equals(d.get("temResumoAlta")) ? "sim" : "nao")
         .append(" | Causa no resumo: ").append(d.get("causaMorteResumo")).append('\n')
         .append("Ciencia da vigilancia: ").append(texto(d.get("cientePor")).isBlank() ? "nao" : "sim").append('\n')
         .append("Sumario de Obito: ").append(ativo ? "sim" : "nao").append('\n');
        if (ativo && s != null) {
            t.append("Numero da D.O.: ").append(texto(s.getNumeroDO()).isBlank() ? "nao informado" : "informado").append('\n')
             .append("Periodo (mulher 10-49): ").append(texto(s.getPeriodoMulher())).append('\n')
             .append("Causa externa: ").append(texto(s.getCausaExterna())).append('\n')
             .append("A (terminal): ").append(texto(s.getCausaTerminal())).append(" CID ").append(texto(s.getCidTerminal())).append('\n')
             .append("B: ").append(texto(s.getCausaIntermediaria1())).append(" CID ").append(texto(s.getCidIntermediaria1())).append('\n')
             .append("C: ").append(texto(s.getCausaIntermediaria2())).append(" CID ").append(texto(s.getCidIntermediaria2())).append('\n')
             .append("D (basica): ").append(texto(s.getCausaBasica())).append(" CID ").append(texto(s.getCidBasica())).append('\n')
             .append("Contribuintes: ").append(texto(s.getCondicoesContribuintes())).append(" CID ").append(texto(s.getCidContribuintes())).append('\n')
             .append("Agravo de notificacao: ").append(texto(s.getAgravoNotificacao())).append(' ').append(texto(s.getAgravoEspecificar())).append('\n');
        }
        String relato = texto(ativo && s != null && !texto(s.getSumarioAdmissao()).isBlank() ? s.getSumarioAdmissao() : d.get("relatoResumo"));
        if (relato.length() > 2500) relato = relato.substring(0, 2500) + "...";
        t.append("Relato clinico (pode conter abreviacoes):\n").append(relato);
        try {
            var resposta = acessoIa.enviarMensagensComMetadados(List.of(
                    Map.of("role", "system", "content", PROMPT_OBITO_SISTEMA),
                    Map.of("role", "user", "content", t.toString())), null, 0.2, 1400);
            LOG.infof("Analise IA de obito a investigar: bam=%s provedor=%s", bam, resposta.provedor());
            return Response.ok(Map.of("texto", texto(resposta.conteudo()), "provedor", texto(resposta.provedor()))).build();
        } catch (Exception e) {
            LOG.warnf("Falha na analise IA do obito bam=%s: %s", bam, e.getMessage());
            return Response.status(Response.Status.BAD_GATEWAY).entity(Map.of("erro", "A IA esta indisponivel. Tente novamente.")).build();
        }
    }

    private Map<String, Object> detalheObito(String bam, String unidade) {
        List<?> linhas = em.createNativeQuery("SELECT * FROM (" + SQL_OBITOS_INVESTIGACAO + ") o WHERE o.idbam = CAST(:bam AS integer)")
                .setParameter("unidade", unidade).setParameter("bam", bam).getResultList();
        if (linhas.isEmpty()) return null;
        Object[] c = (Object[]) linhas.get(0);
        br.com.iv.entity.SumarioObito sumario = null;
        if (c[19] instanceof Number id) sumario = br.com.iv.entity.SumarioObito.findById(id.intValue());
        boolean sumarioAtivo = sumario != null && !"CANCELADO".equals(sumario.getStatus());
        LocalDate dataObito = ObitoInvestigacao.data(texto(c[15]));
        String tipoSumario = sumarioAtivo ? texto(sumario.getInvestigacaoTipo()) : "";
        String tipo = !tipoSumario.isBlank() ? tipoSumario
                : ObitoInvestigacao.classificar(texto(c[5]), texto(c[4]), texto(c[3]), dataObito, sumarioAtivo ? sumario.getPeriodoMulher() : null);
        Integer anos = ObitoInvestigacao.anosCompletos(texto(c[4]), texto(c[3]), dataObito);
        List<?> ciencia = em.createNativeQuery("SELECT ciente_por, ciente_em FROM obito_investigacao_ciencia WHERE unidade = :unidade AND bam = :bam")
                .setParameter("unidade", texto(c[26])).setParameter("bam", bam).getResultList();
        Object[] k = ciencia.isEmpty() ? null : (Object[]) ciencia.get(0);
        Map<String, Object> item = new LinkedHashMap<>();
        String[] nomes = {"bam", "paciente", "prontuario", "dataNascimento", "idade", "sexo", "endereco", "numero", "bairro", "cep",
                "estado", "municipio", "telefone", null, "dataInternacao", null, "horaObito", "causaMorteResumo", "relatoResumo"};
        for (int i = 0; i < nomes.length; i++) if (nomes[i] != null) item.put(nomes[i], texto(c[i]));
        item.put("temResumoAlta", c[13] != null);
        item.put("setor", texto(c[22]));
        item.put("medicoAlta", texto(c[23]));
        item.put("crmMedicoAlta", texto(c[24]));
        item.put("unidade", texto(c[26]));
        item.put("dataObito", dataObito == null ? "" : dataObito.toString());
        item.put("anosCompletos", anos);
        item.put("tipo", tipo == null ? "" : tipo);
        item.put("tipoPeloSumario", !tipoSumario.isBlank());
        item.put("diasInvestigacao", DIAS_INVESTIGACAO_OBITO);
        item.put("prazoInvestigacao", dataObito == null ? "" : dataObito.plusDays(DIAS_INVESTIGACAO_OBITO).toString());
        item.put("cientePor", k == null ? "" : texto(k[0]));
        item.put("cienteEm", k == null ? "" : texto(k[1]));
        item.put("temSumario", sumarioAtivo);
        item.put("sumario", sumario);
        return item;
    }

    /** Marca que a vigilancia viu o obito. Idempotente: a primeira ciencia vale. */
    @POST @Path("obitos-investigacao/{bam}/ciencia")
    @Transactional
    public Response cienciaObitoInvestigacao(@PathParam("bam") String bam, @QueryParam("unidade") String unidadeInformada) {
        if (bam == null || !bam.matches("\\d{1,9}")) return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "BAM invalido.")).build();
        String unidade = unidadeEfetiva(unidadeInformada);
        List<?> doBam = em.createNativeQuery("SELECT unidade FROM bam WHERE idbam = CAST(:bam AS integer)").setParameter("bam", bam).getResultList();
        if (doBam.isEmpty()) return Response.status(Response.Status.NOT_FOUND).build();
        String unidadeBam = texto(doBam.get(0));
        if (!unidade.isBlank() && !unidade.equals(unidadeBam)) return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "BAM de outra unidade.")).build();
        Object valor = requestContext == null ? null : requestContext.getProperty("ghbam.user");
        String quem = valor instanceof br.com.iv.security.AuthenticatedUser u
                ? ((u.nome() == null ? "" : u.nome().trim()) + " (" + u.matricula() + ")").trim()
                : "nao identificado";
        em.createNativeQuery("""
                INSERT INTO obito_investigacao_ciencia (unidade, bam, ciente_por) VALUES (:unidade, :bam, :quem)
                ON CONFLICT (unidade, bam) DO NOTHING""")
                .setParameter("unidade", unidadeBam).setParameter("bam", bam).setParameter("quem", quem).executeUpdate();
        LOG.infof("Ciencia de obito a investigar registrada: bam=%s unidade=%s", bam, unidadeBam);
        return Response.ok(Map.of("ok", true)).build();
    }

    @GET @Path("emergentes")
    @Transactional
    public Response emergentes(@QueryParam("inicio") String inicio,
                               @QueryParam("fim") String fim,
                               @QueryParam("unidade") String unidade,
                               @QueryParam("origem") String origem) {
        try {
            LocalDate dataInicio = LocalDate.parse(texto(inicio));
            LocalDate dataFim = LocalDate.parse(texto(fim));
            if (dataFim.isBefore(dataInicio) || dataInicio.plusDays(92).isBefore(dataFim)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Informe um intervalo de ate 93 dias.")).build();
            }
            unidade = unidadeEfetiva(unidade);
            if (unidade.isBlank() && !escopoMunicipal()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login."))
                        .build();
            }
            garantirEstrutura();
            long dias = java.time.temporal.ChronoUnit.DAYS.between(dataInicio, dataFim) + 1;
            String sql = """
                    WITH fontes AS (
                        SELECT 'GHBAM' AS fonte,
                               LEFT(TRIM(REGEXP_REPLACE(TRANSLATE(LOWER(t.diagnostico_provisorio), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g')), 80) AS chave,
                               CAST(NULL AS varchar) AS descricao,
                               CAST(b.data AS date) >= :inicio AS atual,
                               CAST(b.paciente_idpaciente AS varchar) AS origem_id
                        FROM bam b
                        JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                        WHERE CAST(b.data AS date) BETWEEN :inicioBase AND :fim
                          AND (:unidade = '' OR b.unidade = :unidade)
                          AND COALESCE(TRIM(t.diagnostico_provisorio), '') <> ''
                          AND NOT (b.idbam = ANY(CAST(:descartados AS int[])))
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GHBAM')
                        UNION ALL
                        SELECT 'GPEC',
                               UPPER(COALESCE(NULLIF(TRIM(pr.cid10), ''), NULLIF(TRIM(pr.ciap), ''),
                                     LEFT(TRIM(TRANSLATE(LOWER(pr.descricao), :acentos, :semAcentos)), 80))),
                               pr.descricao,
                               a.data_referencia >= :inicio,
                               CAST(CONCAT('GPEC-', a.id_cidadao) AS varchar)
                        FROM aps_atendimento a
                        JOIN aps_problema pr ON pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                        WHERE a.data_referencia BETWEEN :inicioBase AND :fim
                          AND a.status <> 'CANCELADO'
                          AND (:unidade = '' OR UPPER(a.unidade) = UPPER(:unidade))
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GPEC')
                    )
                    SELECT fonte, chave, MODE() WITHIN GROUP (ORDER BY descricao) AS descricao,
                           COUNT(DISTINCT origem_id) FILTER (WHERE atual) AS casos,
                           COUNT(DISTINCT origem_id) FILTER (WHERE NOT atual) AS base
                    FROM fontes
                    WHERE COALESCE(chave, '') <> ''
                    GROUP BY fonte, chave
                    HAVING COUNT(DISTINCT origem_id) FILTER (WHERE atual) > 20 -- MINIMO_INVESTIGACAO
                    ORDER BY casos DESC
                    LIMIT 200
                    """;
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery(sql)
                    .setParameter("inicio", dataInicio)
                    .setParameter("inicioBase", dataInicio.minusDays(dias * 4))
                    .setParameter("fim", dataFim)
                    .setParameter("unidade", unidade)
                    .setParameter("origem", texto(origem))
                    .setParameter("acentos", ACENTOS)
                    .setParameter("semAcentos", SEM_ACENTOS)
                    .setParameter("descartados", bamsDescartadosDosAcumulos(unidade, dataInicio.minusDays(dias * 4), dataFim))
                    .getResultList();

            List<String> termosMonitorados = new ArrayList<>();
            for (Map<String, Object> regra : regrasMapa(unidade)) {
                for (String termo : normalizarBusca(texto(regra.get("termos"))).split(",")) {
                    if (!termo.isBlank()) termosMonitorados.add(termo.trim());
                }
            }
            List<Map<String, Object>> itens = new ArrayList<>();
            for (Object[] row : rows) {
                long casos = ((Number) row[3]).longValue();
                double media = ((Number) row[4]).longValue() / 4d;
                // Mesma regra de sinal do analisar(): 2x a media; sem historico, 5 casos.
                if (casos < media * 2) continue;
                String fonte = texto(row[0]);
                String chave = texto(row[1]);
                String descricao = texto(row[2]);
                String rotulo = "GPEC".equals(fonte) && !descricao.isBlank() && !descricao.equalsIgnoreCase(chave)
                        ? chave + " - " + descricao : chave;
                String termos = "GPEC".equals(fonte) && !descricao.isBlank() && !descricao.equalsIgnoreCase(chave)
                        ? normalizarBusca(chave) + ", " + normalizarBusca(descricao) : normalizarBusca(chave);
                String alvo = normalizarBusca(rotulo);
                boolean monitorado = termosMonitorados.stream().anyMatch(alvo::contains);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("fonte", fonte);
                item.put("rotulo", rotulo);
                item.put("termosSugeridos", termos);
                item.put("casos", casos);
                item.put("mediaAnterior", Math.round(media * 10) / 10d);
                item.put("nivel", casos > MINIMO_INVESTIGACAO * 2 || (media > 0 && casos >= media * 3) ? "ALTO" : "ATENCAO");
                item.put("monitorado", monitorado);
                itens.add(item);
            }
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("itens", itens);
            resposta.put("aviso", "Aumento estatistico por agrupamento de texto/CID; exige validacao humana e nao confirma surto.");
            return Response.ok(resposta).build();
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "As datas devem estar no formato YYYY-MM-DD.")).build();
        } catch (Exception e) {
            LOG.error("Falha ao detectar aumentos epidemiologicos", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel analisar os aumentos de casos.")).build();
        }
    }

    /**
     * Pacientes do periodo, um por paciente, com o atendimento mais recente e as doencas em que
     * se enquadram. Doenca e regiao sao filtros opcionais. Fora de /mapa de proposito: o RBAC so
     * libera a vigilancia, a CCIH e a administracao; medico e enfermagem seguem nos agregados.
     */
    @GET @Path("regiao/casos")
    @Transactional
    public Response casosDaRegiao(@QueryParam("inicio") String inicio,
                                  @QueryParam("fim") String fim,
                                  @QueryParam("unidade") String unidadeInformada,
                                  @QueryParam("origem") String origem,
                                  @QueryParam("doenca") String doenca,
                                  @QueryParam("latitude") Double latitude,
                                  @QueryParam("longitude") Double longitude) {
        try {
            LocalDate dataInicio = LocalDate.parse(texto(inicio));
            LocalDate dataFim = LocalDate.parse(texto(fim));
            String unidade = unidadeEfetiva(unidadeInformada);
            if (dataFim.isBefore(dataInicio) || dataInicio.plusDays(92).isBefore(dataFim)
                    || (unidade.isBlank() && !escopoMunicipal()) || (latitude == null) != (longitude == null)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Informe período de até 93 dias, unidade e região completa.")).build();
            }
            garantirEstrutura();
            List<Map<String, Object>> regrasConsulta = regrasDaConsulta(unidade, texto(doenca));
            if (regrasConsulta.isEmpty()) return Response.ok(Map.of("casos", List.of())).build();
            List<Object[]> rows = varrer(regrasConsulta, dataInicio, dataFim, unidade, origem);
            List<Map<String, String>> classificacoes = classificacoesPorIndice(regrasConsulta);
            ClassificacaoCasoEpidemiologico.aplicar(rows, classificacoes);
            GeocodificacaoPacienteService.PadraoUnidade padraoUnidade = GeocodificacaoPacienteService.padraoDaUnidade(unidade);
            Map<String, Map<String, Object>> porPaciente = new LinkedHashMap<>();
            for (Object[] row : rows) {
                // Quem so cita termos, sem cumprir a definicao, nao e caso.
                if (texto(row[13]).isBlank()) continue;
                double[] celula = celulaDoCaso((Number) row[5], (Number) row[6], texto(row[7]), texto(row[8]), texto(row[9]), padraoUnidade);
                if (latitude != null && (celula == null
                        || Math.abs(celula[0] - Math.round(latitude * 100) / 100d) > 0.000001
                        || Math.abs(celula[1] - Math.round(longitude * 100) / 100d) > 0.000001)) continue;
                // A consulta vem do mais recente para o mais antigo: a primeira linha do paciente e a que aparece.
                Map<String, Object> caso = porPaciente.get(texto(row[1]));
                if (caso == null) {
                    caso = new LinkedHashMap<>();
                    caso.put("fonte", texto(row[0]));
                    caso.put("atendimento", texto(row[2]));
                    caso.put("paciente", texto(row[3]));
                    caso.put("data", texto(row[4]));
                    caso.put("bairro", texto(row[7]));
                    caso.put("latitude", celula == null ? null : celula[0]);
                    caso.put("longitude", celula == null ? null : celula[1]);
                    caso.put("setor", texto(row[10]));
                    caso.put("queixa", texto(row[11]));
                    caso.put("diagnostico", texto(row[12]));
                    caso.put("atendimentos", new java.util.LinkedHashSet<String>());
                    caso.put("doencas", new java.util.LinkedHashSet<String>());
                    caso.put("termosRealce", new java.util.LinkedHashSet<String>());
                    porPaciente.put(texto(row[1]), caso);
                }
                @SuppressWarnings("unchecked") java.util.Set<String> atendimentos = (java.util.Set<String>) caso.get("atendimentos");
                atendimentos.add(texto(row[2]));
                @SuppressWarnings("unchecked") java.util.Set<String> doencas = (java.util.Set<String>) caso.get("doencas");
                for (String indice : texto(row[13]).split(",")) {
                    if (indice.isBlank()) continue;
                    Map<String, Object> regraDoCaso = regrasConsulta.get(Integer.parseInt(indice));
                    doencas.add(texto(regraDoCaso.get("nome")));
                    // Termos da propria regra (nome, sintomas e hipoteses) para o realce no historico do paciente.
                    @SuppressWarnings("unchecked") java.util.Set<String> termosRealce = (java.util.Set<String>) caso.get("termosRealce");
                    termosRealce.addAll(DefinicaoCasoEpidemiologico.termosCitados(texto(regraDoCaso.get("nome")), texto(regraDoCaso.get("termos"))));
                    caso.put("classificacao", ClassificacaoCasoEpidemiologico.maisForte(texto(caso.get("classificacao")),
                            classificacoes.get(Integer.parseInt(indice)).get(ClassificacaoCasoEpidemiologico.chave(row[0], texto(row[2])))));
                }
            }
            List<Map<String, Object>> casos = new ArrayList<>();
            for (Map<String, Object> caso : porPaciente.values()) {
                caso.put("atendimentos", ((java.util.Set<?>) caso.get("atendimentos")).size());
                caso.put("doencas", new ArrayList<>((java.util.Set<?>) caso.get("doencas")));
                caso.put("termosRealce", new ArrayList<>((java.util.Set<?>) caso.get("termosRealce")));
                casos.add(caso);
            }
            preencherUnidadeDosCasos(casos);
            // Rastreabilidade do acesso a dado identificado; o log nao leva dado do paciente.
            var usuario = securityPermissionService.resolve(requestContext);
            LOG.infof("Casos do mapa consultados: unidade=%s, matricula=%s, pacientes=%d", unidade.isBlank() ? "MUNICIPIO" : unidade,
                    usuario == null ? "" : usuario.matricula(), casos.size());
            return Response.ok(Map.of("casos", casos)).build();
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "As datas devem estar no formato YYYY-MM-DD.")).build();
        } catch (Exception e) {
            LOG.error("Falha ao listar casos do mapa", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel listar os casos.")).build();
        }
    }

    /** Atendimentos que citam termos das regras, ja com o texto normalizado na ultima coluna. O regex fica no Java: no banco custava dezenas de segundos. */
    /** Unidade de cada atendimento listado (a varredura nao a traz): uma consulta por fonte, so dos ids da lista. */
    @SuppressWarnings("unchecked")
    private void preencherUnidadeDosCasos(List<Map<String, Object>> casos) {
        List<Long> ghbam = new ArrayList<>();
        List<Long> gpec = new ArrayList<>();
        for (Map<String, Object> caso : casos) {
            try {
                long id = Long.parseLong(texto(caso.get("atendimento")));
                ("GPEC".equals(caso.get("fonte")) ? gpec : ghbam).add(id);
            } catch (NumberFormatException ignorado) {
                // sem id numerico: segue sem unidade
            }
        }
        Map<String, String> unidadeGhbam = new java.util.HashMap<>();
        Map<String, String> unidadeGpec = new java.util.HashMap<>();
        if (!ghbam.isEmpty()) {
            for (Object[] r : (List<Object[]>) em.createNativeQuery("SELECT CAST(idbam AS varchar), unidade FROM bam WHERE idbam IN (:ids)")
                    .setParameter("ids", ghbam).getResultList()) unidadeGhbam.put(texto(r[0]), texto(r[1]));
        }
        if (!gpec.isEmpty()) {
            for (Object[] r : (List<Object[]>) em.createNativeQuery("SELECT CAST(id AS varchar), unidade FROM aps_atendimento WHERE id IN (:ids)")
                    .setParameter("ids", gpec).getResultList()) unidadeGpec.put(texto(r[0]), texto(r[1]));
        }
        for (Map<String, Object> caso : casos) {
            Map<String, String> fonte = "GPEC".equals(caso.get("fonte")) ? unidadeGpec : unidadeGhbam;
            caso.put("unidade", fonte.getOrDefault(texto(caso.get("atendimento")), ""));
        }
    }

    /** Numero do campo da avaliacao lido como texto: vazio, zero ou invalido viram NULL (nao medido). */
    private static String numeroAvaliacao(String coluna) {
        // Sem "?" nem "{}" na regex: em consulta nativa o Hibernate le "?" como parametro e "{...}" como marcador.
        return "(CASE WHEN CAST(" + coluna + " AS text) ~ '^[0-9]+([.,][0-9]+|)$' THEN CAST(REPLACE(CAST(" + coluna
                + " AS text), ',', '.') AS double precision) END)";
    }

    private static String marcadoAvaliacao(String coluna) {
        return "LOWER(CAST(" + coluna + " AS text)) IN ('true','t','1')";
    }

    /**
     * Sinais medidos ou marcados na triagem, como marcadores da SindromeEpidemiologica. Sao medida, nao relato:
     * entram depois de retirar as negacoes do texto. Faixas fora do fisiologico (ex.: 385 digitado sem virgula) nao contam.
     */
    static final String SINAIS_TRIAGEM_SQL = "CONCAT_WS(' ',"
            + " CASE WHEN " + numeroAvaliacao("a.tax") + " BETWEEN 37.8 AND 42.5 THEN '" + SindromeEpidemiologica.FEBRE_MEDIDA + "' END,"
            + " CASE WHEN " + numeroAvaliacao("a.spo") + " BETWEEN 50 AND 94.9 THEN '" + SindromeEpidemiologica.SATURACAO_MEDIDA + "' END,"
            // "Icterico" e "anicterico" marcados juntos = clique errado: nao conta.
            + " CASE WHEN " + marcadoAvaliacao("a.icterico") + " AND NOT " + marcadoAvaliacao("a.anicterico") + " THEN '" + SindromeEpidemiologica.ICTERICIA_EXAME + "' END,"
            + " CASE WHEN " + marcadoAvaliacao("a.rigideznuca") + " THEN '" + SindromeEpidemiologica.NUCA_EXAME + "' END,"
            + " CASE WHEN " + marcadoAvaliacao("a.desorientado") + " OR " + marcadoAvaliacao("a.torporoso") + " OR "
            + marcadoAvaliacao("a.comatoso") + " THEN '" + SindromeEpidemiologica.CONSCIENCIA_EXAME + "' END,"
            + " CASE WHEN " + numeroAvaliacao("a.glasgow") + " BETWEEN 3 AND 13 THEN '" + SindromeEpidemiologica.GLASGOW_BAIXO + "' END)";

    static String sqlVarredura() {
        return sqlVarredura(false);
    }

    /**
     * Colunas 0-13 como antes; 14 = sinais medidos na triagem (ou vazio). Com comSinais, o atendimento entra
     * tambem quando so a triagem mediu febre, mesmo sem a palavra no texto (usado pela analise por sindrome).
     */
    static String sqlVarredura(boolean comSinais) {
        // Espaco no inicio: o text block apaga o espaco final de "AND " e o SQL virava "ANDx.txt".
        // Uma regex " (a|b) " no lugar de um LIKE por termo: mesmas linhas, sem reler o texto a cada termo.
        // Os termos sao so [a-z0-9 ]; lista vazia vira NULL (nada casa), como no LIKE ANY de lista vazia.
        String citaTermo = "x.txt ~ (' (' || NULLIF(REPLACE(REPLACE(:padroes, '% ', ''), ' %', ''), '') || ') ')";
        String filtroTexto = comSinais
                ? " (" + citaTermo + " OR s.sinais LIKE '%" + SindromeEpidemiologica.FEBRE_MEDIDA + "%')"
                : " " + citaTermo;
        return """
                    SELECT * FROM (
                        SELECT 'GHBAM' AS fonte, CAST(b.paciente_idpaciente AS varchar) AS paciente_id, CAST(b.idbam AS varchar) AS atendimento,
                               p.nome AS paciente, b.data AS data_caso,
                               CAST(p.latitude AS double precision) AS lat, CAST(p.longitude AS double precision) AS lon,
                               NULLIF(UPPER(TRIM(p.bairro)), '') AS bairro, NULLIF(UPPER(TRIM(p.municipio)), '') AS municipio, NULLIF(UPPER(TRIM(p.estado)), '') AS estado,
                               r.setor AS setor, r.queixaprincipal AS queixa, t.diagnostico_provisorio AS diagnostico, x.txt AS txt,
                               """ + (comSinais ? "CAST(s.sinais AS varchar)" : "CAST('' AS varchar)") + """
                         AS sinais
                        FROM bam b
                        JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente
                        JOIN registro r ON r.idregistro = b.registro_idregistro
                        LEFT JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao
                        LEFT JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                        LEFT JOIN anamneseinternacao ai ON ai.nbam = b.idbam
                        CROSS JOIN LATERAL (SELECT """ + TEXTO_BAM_SQL + """
                         AS txt OFFSET 0) x
                        """ + (comSinais ? "CROSS JOIN LATERAL (SELECT " + SINAIS_TRIAGEM_SQL + " AS sinais OFFSET 0) s" : "") + """

                        WHERE CAST(b.data AS date) BETWEEN :inicio AND :fim
                          AND (:unidade = '' OR b.unidade = :unidade)
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GHBAM')
                          AND """ + filtroTexto + """

                        UNION ALL
                        SELECT 'GPEC', CONCAT('GPEC-', a.id_cidadao), CAST(a.id AS varchar),
                               COALESCE(NULLIF(TRIM(c.nome_social), ''), c.nome), a.data_referencia,
                               CAST(d.latitude AS double precision), CAST(d.longitude AS double precision),
                               NULLIF(UPPER(TRIM(d.bairro)), ''), CAST(NULL AS varchar), CAST(NULL AS varchar),
                               CAST(NULL AS varchar), CAST(NULL AS varchar), pt.descricao, pt.txt, CAST('' AS varchar)
                        FROM aps_atendimento a
                        JOIN aps_cidadao c ON c.id = a.id_cidadao
                        LEFT JOIN aps_familia f ON f.id = c.id_familia
                        LEFT JOIN aps_domicilio d ON d.id = f.id_domicilio
                        CROSS JOIN LATERAL (
                            SELECT MIN(pr.descricao) AS descricao,
                                   ' ' || string_agg(REGEXP_REPLACE(TRANSLATE(LOWER(COALESCE(pr.descricao,'') || ' ' || COALESCE(pr.cid10,'') || ' ' || COALESCE(pr.ciap,'')), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g'), ' ') || ' ' AS txt
                            FROM aps_problema pr
                            WHERE pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                        ) pt
                        WHERE a.data_referencia BETWEEN :inicio AND :fim
                          AND a.status <> 'CANCELADO'
                          AND (:unidade = '' OR UPPER(a.unidade) = UPPER(:unidade))
                          AND COALESCE(NULLIF(UPPER(:origem), ''), 'TODOS') IN ('TODOS', 'GPEC')
                          AND pt.txt IS NOT NULL
                    ) casos
                    ORDER BY data_caso DESC, atendimento DESC
                    """;
    }

    /** Colunas 0-12 como na consulta; 13 = regras em que e caso, 14 = cumpre antes de retirar a negacao, 15 = cita termos. */
    private List<Object[]> varrer(List<Map<String, Object>> regras, LocalDate inicio, LocalDate fim, String unidade, String origem) {
        CriterioCaso criterio = criterioCaso(regras);
        @SuppressWarnings("unchecked")
        List<Object[]> brutas = em.createNativeQuery(sqlVarredura())
                .setParameter("inicio", inicio)
                .setParameter("fim", fim)
                .setParameter("unidade", texto(unidade))
                .setParameter("origem", texto(origem))
                .setParameter("padroes", criterio.padroesCitados())
                .setParameter("acentos", ACENTOS)
                .setParameter("semAcentos", SEM_ACENTOS)
                .getResultList();
        return classificar(brutas, regras, criterio);
    }

    /** Como varrer, com os dias antigos reaproveitados da memoria (HistoricoVarredura): mapa e comparacao dos sinais. */
    private List<Object[]> varrerComHistorico(List<Map<String, Object>> regras, LocalDate inicio, LocalDate fim, String unidade, String origem) {
        return br.com.iv.service.HistoricoVarredura.obter(chaveHistorico(regras, unidade, origem), inicio, fim, LocalDate.now(),
                (de, ate) -> varrer(regras, de, ate, unidade, origem));
    }

    /** As regras entram na chave, na ordem: as linhas guardam o indice de cada uma. */
    private String chaveHistorico(List<Map<String, Object>> regras, String unidade, String origem) {
        String assinatura = regras.stream().map(regra -> texto(regra.get("nome")) + "=" + texto(regra.get("termos")))
                .collect(java.util.stream.Collectors.joining("\n"));
        String fonte = texto(origem).isBlank() ? "TODOS" : texto(origem).toUpperCase(Locale.ROOT);
        return porMunicipio(String.join("|", texto(unidade), fonte, assinatura));
    }

    /** Recarrega de madrugada os dias guardados do mapa do municipio, que e a consulta mais pesada. */
    public void aquecerHistoricoMunicipal() {
        io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().timeout(900).run(() -> {
            garantirEstrutura();
            List<Map<String, Object>> regras = regrasDaConsulta("", "");
            if (regras.isEmpty()) return;
            br.com.iv.service.HistoricoVarredura.esquecer(chaveHistorico(regras, "", "TODOS"));
            // 200 dias cobrem a base de comparacao de periodos de ate 40 dias; os demais carregam sob demanda.
            varrerComHistorico(regras, LocalDate.now().minusDays(199), LocalDate.now(), "", "TODOS");
        });
    }

    /** Unidades com regra ativa, para o job preparar a comparacao dos sinais de cada uma. */
    @SuppressWarnings("unchecked")
    public List<String> unidadesComRegraAtiva() {
        return io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(() -> {
            garantirEstrutura();
            return (List<String>) em.createNativeQuery(
                    "SELECT DISTINCT unidade FROM vigilancia_epidemiologica_regra WHERE ativo AND TRIM(unidade) <> ''").getResultList();
        });
    }

    /** Recarrega de madrugada os periodos de comparacao da tela de sinais; nao gera ocorrencia. */
    public void aquecerSinaisDaUnidade(String unidade) {
        io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().timeout(900).run(() -> {
            List<Map<String, Object>> ativas = regras(unidade).stream().filter(r -> Boolean.TRUE.equals(r.get("ativo"))).toList();
            gruposPorJanela(ativas).values().forEach(grupo ->
                    br.com.iv.service.HistoricoVarredura.esquecer(chaveHistorico(grupo, unidade, "GHBAM")));
            contarPorJanela(unidade, ativas);
        });
    }

    /** Aplica a definicao de caso de cada regra. Sem acesso a banco, para poder ser medido e testado. */
    List<Object[]> classificar(List<Object[]> brutas, List<Map<String, Object>> regras, CriterioCaso criterio) {
        int total = regras.size();
        List<java.util.function.Predicate<String>> definicoes = new ArrayList<>();
        List<List<String>> citados = new ArrayList<>();
        List<List<String>> estruturados = new ArrayList<>();
        for (Map<String, Object> regra : regras) {
            String nome = texto(regra.get("nome"));
            String termos = texto(regra.get("termos"));
            definicoes.add(DefinicaoCasoEpidemiologico.compilar(nome, termos));
            citados.add(comEspacos(DefinicaoCasoEpidemiologico.termosConferencia(nome, termos)));
            estruturados.add(comEspacos(DefinicaoCasoEpidemiologico.termosEstruturados(nome, termos)));
        }
        java.util.regex.Pattern negacao = java.util.regex.Pattern.compile(criterio.negacao());
        List<Object[]> linhas = new ArrayList<>();
        for (Object[] bruta : brutas) {
            String txt = texto(bruta[13]);
            if (!txt.startsWith(" ")) txt = " " + txt;
            if (!txt.endsWith(" ")) txt = txt + " ";
            boolean gpec = "GPEC".equals(bruta[0]);
            String limpo = gpec ? txt : negacao.matcher(txt).replaceAll(" ");
            List<String> casos = new ArrayList<>();
            List<String> cumprem = new ArrayList<>();
            List<String> citam = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                String indice = String.valueOf(i);
                if (gpec) {
                    if (contemAlgum(txt, estruturados.get(i))) {
                        casos.add(indice);
                        cumprem.add(indice);
                        citam.add(indice);
                    }
                    continue;
                }
                boolean caso = definicoes.get(i).test(limpo);
                boolean cumpre = definicoes.get(i).test(txt);
                if (caso) casos.add(indice);
                if (cumpre) cumprem.add(indice);
                // Quem cumpre (antes ou depois da negacao) sempre entra; fora da definicao so com termo especifico.
                if (caso || cumpre || contemAlgum(txt, citados.get(i))) citam.add(indice);
            }
            if (citam.isEmpty()) continue;
            Object[] linha = java.util.Arrays.copyOf(bruta, 16);
            linha[13] = String.join(",", casos);
            linha[14] = String.join(",", cumprem);
            linha[15] = String.join(",", citam);
            linhas.add(linha);
        }
        return linhas;
    }

    private static List<String> comEspacos(List<String> termos) {
        return termos.stream().map(termo -> " " + termo + " ").toList();
    }

    private static boolean contemAlgum(String texto, List<String> termos) {
        for (String termo : termos) {
            if (texto.contains(termo)) return true;
        }
        return false;
    }

    /** {casos, so com mencao negada, citam termos sem cumprir a definicao} por regra, contando cada paciente uma vez. */
    long[][] contarDasLinhas(List<Object[]> linhas, int totalRegras, LocalDate inicio, LocalDate fim, String fonte) {
        List<java.util.Set<String>> casos = new ArrayList<>();
        List<java.util.Set<String>> cumprem = new ArrayList<>();
        List<java.util.Set<String>> citam = new ArrayList<>();
        for (int i = 0; i < totalRegras; i++) {
            casos.add(new java.util.HashSet<>());
            cumprem.add(new java.util.HashSet<>());
            citam.add(new java.util.HashSet<>());
        }
        for (Object[] linha : linhas) {
            if (!fonte.equals(linha[0])) continue;
            LocalDate data = LocalDate.parse(texto(linha[4]).substring(0, 10));
            if (data.isBefore(inicio) || data.isAfter(fim)) continue;
            String paciente = texto(linha[1]);
            marcar(casos, texto(linha[13]), paciente);
            marcar(cumprem, texto(linha[14]), paciente);
            marcar(citam, texto(linha[15]), paciente);
        }
        long[][] contagem = new long[totalRegras][3];
        for (int i = 0; i < totalRegras; i++) {
            contagem[i] = new long[] { casos.get(i).size(), cumprem.get(i).size() - casos.get(i).size(), citam.get(i).size() - cumprem.get(i).size() };
        }
        return contagem;
    }

    private static void marcar(List<java.util.Set<String>> conjuntos, String indices, String paciente) {
        for (String indice : indices.split(",")) {
            if (!indice.isBlank()) conjuntos.get(Integer.parseInt(indice)).add(paciente);
        }
    }

    /** Coordenada no Brasil e fora do ponto padrao antigo de Itaguai. */
    private static boolean temCoordenadaPropria(Number lat, Number lon) {
        if (lat == null || lon == null) return false;
        double latitude = lat.doubleValue();
        double longitude = lon.doubleValue();
        boolean padrao = Math.abs(latitude - GeocodificacaoPacienteService.LATITUDE_PADRAO) < 0.000001
                && Math.abs(longitude - GeocodificacaoPacienteService.LONGITUDE_PADRAO) < 0.000001;
        return latitude >= -34 && latitude <= 6 && longitude >= -74 && longitude <= -33 && !padrao;
    }

    /** Mesma celula do mapa: coordenada propria valida ou posicao aproximada pelo bairro/municipio/unidade. */
    static double[] celulaDoCaso(Number lat, Number lon, String bairro, String municipio, String estado,
                                         GeocodificacaoPacienteService.PadraoUnidade padraoUnidade) {
        if (temCoordenadaPropria(lat, lon)) {
            // HALF_UP afasta do zero, como o ROUND(numeric, 2) da consulta do mapa.
            return new double[] {
                java.math.BigDecimal.valueOf(lat.doubleValue()).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue(),
                java.math.BigDecimal.valueOf(lon.doubleValue()).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue() };
        }
        double[] aproximada = GeocodificacaoPacienteService.coordenadaAproximada(bairro, municipio, estado, padraoUnidade);
        return aproximada == null ? null : new double[] { Math.round(aproximada[0] * 100) / 100d, Math.round(aproximada[1] * 100) / 100d };
    }

    private static final long ALERTA_CACHE_MS = 10 * 60 * 1000L;
    private static final Map<String, Object[]> ALERTA_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Object[]> ANALISE_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Object> ANALISE_TRAVAS = new java.util.concurrent.ConcurrentHashMap<>();
    /** Unidades com calculo do alerta em andamento: evita que o cache vencido dispare N calculos pesados ao mesmo tempo. */
    private static final Map<String, Boolean> ALERTA_CALCULANDO = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Resumo para o alerta do cabecalho (medico/enfermagem): regioes e diagnosticos
     * acima do esperado nos ultimos 7 dias da unidade. Cache de 10 min por unidade,
     * pois todos os profissionais consultam periodicamente.
     */
    @GET @Path("alerta")
    @Transactional
    @SuppressWarnings("unchecked")
    public Response alerta(@QueryParam("unidade") String unidade) {
        String chave = "";
        try {
            chave = unidadeEfetiva(unidade);
            if (chave.isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
            }
            Object[] cache = ALERTA_CACHE.get(porMunicipio(chave));
            if (cache != null && cache.length >= 2 && cache[0] instanceof Long geradoEm
                    && System.currentTimeMillis() - geradoEm < ALERTA_CACHE_MS) {
                return Response.ok(cache[1]).build();
            }
            if (ALERTA_CALCULANDO.putIfAbsent(chave, Boolean.TRUE) != null) {
                // Outro profissional ja esta calculando: devolve o ultimo resultado (mesmo vencido)
                // ou um resumo neutro, sem cachear, ate o calculo terminar.
                if (cache != null && cache.length >= 2) return Response.ok(cache[1]).build();
                Map<String, Object> calculando = new LinkedHashMap<>();
                calculando.put("regioes", 0); calculando.put("diagnosticos", 0); calculando.put("total", 0);
                calculando.put("nivel", "NORMAL"); calculando.put("calculando", true);
                return Response.ok(calculando).build();
            }
            try {
                return calcularAlerta(chave);
            } finally {
                ALERTA_CALCULANDO.remove(chave);
            }
        } catch (Exception e) {
            LOG.errorf(e, "Falha ao calcular alerta epidemiologico. unidade=%s", chave);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel calcular o alerta epidemiologico.")).build();
        }
    }

    @SuppressWarnings("unchecked")
    private Response calcularAlerta(String chave) {
        try {
            garantirEstrutura();
            if (!alertaCabecalhoAtivo(chave)) {
                // Desligado pela unidade: nem calcula, e o cabecalho esconde o selo (total 0).
                Map<String, Object> desligado = new LinkedHashMap<>();
                desligado.put("regioes", 0); desligado.put("diagnosticos", 0); desligado.put("total", 0);
                desligado.put("nivel", "NORMAL"); desligado.put("desativado", true);
                ALERTA_CACHE.put(porMunicipio(chave), new Object[] { System.currentTimeMillis(), desligado });
                return Response.ok(desligado).build();
            }
            String inicio = LocalDate.now().minusDays(6).toString();
            String fim = LocalDate.now().toString();
            Response mapa = mapa(inicio, fim, chave, "TODOS", "");
            Response emergentes = emergentes(inicio, fim, chave, "TODOS");
            if (mapa.getStatus() != 200 || emergentes.getStatus() != 200) {
                LOG.warnf("Calculo do alerta epidemiologico indisponivel. unidade=%s, mapa=%d, emergentes=%d",
                        chave, mapa.getStatus(), emergentes.getStatus());
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Map.of("erro", "Nao foi possivel calcular o alerta epidemiologico.")).build();
            }
            Object mapaEntity = mapa.getEntity();
            Object emergentesEntity = emergentes.getEntity();
            if (!(mapaEntity instanceof Map<?, ?> mapaDados) || !(emergentesEntity instanceof Map<?, ?> emergentesDados)
                    || !(mapaDados.get("pontos") instanceof List<?> pontos)
                    || !(emergentesDados.get("itens") instanceof List<?> itens)) {
                LOG.errorf("Resposta interna invalida ao calcular alerta epidemiologico. unidade=%s", chave);
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Map.of("erro", "Nao foi possivel calcular o alerta epidemiologico.")).build();
            }
            long regioes = pontos.stream().filter(Map.class::isInstance).map(Map.class::cast)
                    .filter(p -> Boolean.TRUE.equals(p.get("sinalParaInvestigacao")))
                    .map(p -> texto(p.get("latitude")) + ":" + texto(p.get("longitude")))
                    .distinct().count();
            boolean alto = itens.stream().filter(Map.class::isInstance).map(Map.class::cast)
                    .anyMatch(i -> "ALTO".equals(i.get("nivel")));
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("regioes", regioes);
            resposta.put("diagnosticos", itens.size());
            resposta.put("total", regioes + itens.size());
            resposta.put("nivel", alto ? "ALTO" : (regioes + itens.size() > 0 ? "ATENCAO" : "NORMAL"));
            resposta.put("inicio", inicio);
            resposta.put("fim", fim);
            ALERTA_CACHE.put(porMunicipio(chave), new Object[] { System.currentTimeMillis(), resposta });
            return Response.ok(resposta).build();
        } catch (Exception e) {
            LOG.errorf(e, "Falha ao calcular alerta epidemiologico. unidade=%s", chave);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel calcular o alerta epidemiologico.")).build();
        }
    }

    private static final Map<String, Object[]> SINDROMES_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Boolean> SINDROMES_CALCULANDO = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Vigilancia sindromica para o especialista: sindromes do periodo, doencas compativeis (diferencial),
     * grau de sustentacao dos casos e escala do evento (aglomerado, possivel surto, possivel epidemia).
     * So agregados, sem nome de paciente; nada aqui confirma doenca. Cache de 10 min por unidade e periodo.
     */
    @GET @Path("sindromes")
    @Transactional
    @SuppressWarnings("unchecked")
    public Response sindromes(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim, @QueryParam("unidade") String unidade) {
        String chave = "";
        try {
            LocalDate dataFim = texto(fim).isBlank() ? LocalDate.now() : LocalDate.parse(texto(fim));
            LocalDate dataInicio = texto(inicio).isBlank() ? dataFim.minusDays(6) : LocalDate.parse(texto(inicio));
            if (dataFim.isBefore(dataInicio) || dataInicio.plusDays(30).isBefore(dataFim)) {
                return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Informe um intervalo de até 31 dias.")).build();
            }
            String unidadeSessao = unidadeEfetiva(unidade);
            if (unidadeSessao.isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
            }
            chave = unidadeSessao + "|" + dataInicio + "|" + dataFim;
            Object[] cache = SINDROMES_CACHE.get(porMunicipio(chave));
            if (cache != null && cache[0] instanceof Long geradoEm && System.currentTimeMillis() - geradoEm < ALERTA_CACHE_MS) {
                return Response.ok(cache[1]).build();
            }
            if (SINDROMES_CALCULANDO.putIfAbsent(chave, Boolean.TRUE) != null) {
                if (cache != null) return Response.ok(cache[1]).build();
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Map.of("erro", "A análise por síndrome já está sendo calculada. Tente novamente em instantes.")).build();
            }
            try {
                long dias = java.time.temporal.ChronoUnit.DAYS.between(dataInicio, dataFim) + 1;
                LocalDate inicioBase = dataInicio.minusDays(dias * 4);
                List<Object[]> brutas = em.createNativeQuery(sqlVarredura(true))
                        .setParameter("inicio", inicioBase)
                        .setParameter("fim", dataFim)
                        .setParameter("unidade", unidadeSessao)
                        .setParameter("origem", "TODOS")
                        .setParameter("padroes", padroesDe(SindromeEpidemiologica.termosDeBusca()))
                        .setParameter("acentos", ACENTOS)
                        .setParameter("semAcentos", SEM_ACENTOS)
                        .getResultList();
                // Negacao ("nega febre", "dengue descartada") sai antes; o G-PEC e problema estruturado, sem negacao.
                java.util.regex.Pattern negacao = java.util.regex.Pattern.compile(
                        regexMencaoNegada(String.join(",", SindromeEpidemiologica.termosNegaveis())));
                List<SindromeEpidemiologica.Caso> casos = new ArrayList<>();
                for (Object[] row : brutas) {
                    String txt = " " + texto(row[13]).trim() + " ";
                    String limpo = "GPEC".equals(row[0]) ? txt : negacao.matcher(txt).replaceAll(" ");
                    // Sinal medido entra depois da negacao: "afebril" no texto nao apaga 38,5 C medidos.
                    if (row.length > 14 && !texto(row[14]).isBlank()) limpo = limpo + texto(row[14]).trim() + " ";
                    // Bairro padronizado: "JD AMERICA" e "JARDIM AMERICA" sao o mesmo aglomerado.
                    casos.add(new SindromeEpidemiologica.Caso(texto(row[1]), LocalDate.parse(texto(row[4]).substring(0, 10)),
                            GeocodificacaoPacienteService.bairroPadronizado(texto(row[7])), limpo));
                }
                double atendimentosAtuais = atendimentos(unidadeSessao, dataInicio, dataFim);
                double atendimentosReferencia = atendimentos(unidadeSessao, inicioBase, dataInicio.minusDays(1)) / 4d;
                Map<String, Object> painel = SindromeEpidemiologica.painel(casos, dataInicio, dataFim,
                        AvaliacaoSinalEpidemiologico.ajustePorAtendimentos(atendimentosAtuais, atendimentosReferencia));
                painel.put("unidade", unidadeSessao);
                SINDROMES_CACHE.put(porMunicipio(chave), new Object[] { System.currentTimeMillis(), painel });
                return Response.ok(painel).build();
            } finally {
                SINDROMES_CALCULANDO.remove(chave);
            }
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Data inválida. Use o formato aaaa-mm-dd.")).build();
        } catch (Exception e) {
            LOG.errorf(e, "Falha na analise sindromica. chave=%s", chave);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Não foi possível calcular a análise por síndrome.")).build();
        }
    }

    /**
     * Pacientes do periodo compativeis com uma hipotese de uma sindrome (os "N caso(s)" do painel), um por
     * paciente, com o atendimento mais recente. Dado identificado: o RBAC de vigilancia-epidemiologica so
     * libera vigilancia, CCIH e administracao, e o acesso fica no log sem dado do paciente.
     */
    @GET @Path("sindromes/casos")
    @Transactional
    @SuppressWarnings("unchecked")
    public Response casosDaHipotese(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim,
                                    @QueryParam("codigo") String codigo, @QueryParam("hipotese") String hipotese,
                                    @QueryParam("unidade") String unidade) {
        try {
            LocalDate dataFim = LocalDate.parse(texto(fim));
            LocalDate dataInicio = LocalDate.parse(texto(inicio));
            if (dataFim.isBefore(dataInicio) || dataInicio.plusDays(30).isBefore(dataFim) || texto(codigo).isBlank() || texto(hipotese).isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Informe síndrome, hipótese e intervalo de até 31 dias.")).build();
            }
            String unidadeSessao = unidadeEfetiva(unidade);
            if (unidadeSessao.isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
            }
            List<Object[]> brutas = em.createNativeQuery(sqlVarredura(true))
                    .setParameter("inicio", dataInicio)
                    .setParameter("fim", dataFim)
                    .setParameter("unidade", unidadeSessao)
                    .setParameter("origem", "TODOS")
                    .setParameter("padroes", padroesDe(SindromeEpidemiologica.termosDeBusca()))
                    .setParameter("acentos", ACENTOS)
                    .setParameter("semAcentos", SEM_ACENTOS)
                    .getResultList();
            java.util.regex.Pattern negacao = java.util.regex.Pattern.compile(
                    regexMencaoNegada(String.join(",", SindromeEpidemiologica.termosNegaveis())));
            Map<String, Map<String, Object>> porPaciente = new LinkedHashMap<>();
            for (Object[] row : brutas) {
                // Mais recente primeiro: fica o atendimento mais recente de cada paciente.
                if (porPaciente.containsKey(texto(row[1]))) continue;
                String txt = " " + texto(row[13]).trim() + " ";
                String limpo = "GPEC".equals(row[0]) ? txt : negacao.matcher(txt).replaceAll(" ");
                if (row.length > 14 && !texto(row[14]).isBlank()) limpo = limpo + texto(row[14]).trim() + " ";
                Map<String, Object> detalhe = SindromeEpidemiologica.casoDaHipotese(limpo, texto(codigo), texto(hipotese));
                if (detalhe == null) continue;
                Map<String, Object> caso = new LinkedHashMap<>();
                caso.put("fonte", texto(row[0]));
                caso.put("atendimento", texto(row[2]));
                // Id so do GHBAM: e o que a ficha SINAN usa para vir preenchida.
                caso.put("idpaciente", "GHBAM".equals(row[0]) ? texto(row[1]) : "");
                caso.put("paciente", texto(row[3]));
                caso.put("data", texto(row[4]));
                caso.put("bairro", GeocodificacaoPacienteService.bairroPadronizado(texto(row[7])));
                caso.put("setor", texto(row[10]));
                caso.put("diagnostico", texto(row[12]));
                caso.putAll(detalhe);
                porPaciente.put(texto(row[1]), caso);
            }
            // Endereco e telefone para a busca ativa da vigilancia; so dos pacientes GHBAM da lista.
            List<Long> ids = porPaciente.values().stream().map(c -> texto(c.get("idpaciente")))
                    .filter(id -> id.matches("\\d+")).map(Long::valueOf).toList();
            if (!ids.isEmpty()) {
                List<Object[]> contatos = em.createNativeQuery(
                        "SELECT CAST(idpaciente AS varchar), endereco, numero, bairro, municipio, telefone FROM pacientes WHERE idpaciente IN (:ids)")
                        .setParameter("ids", ids).getResultList();
                Map<String, Object[]> porId = new java.util.HashMap<>();
                for (Object[] c : contatos) porId.put(texto(c[0]), c);
                for (Map<String, Object> caso : porPaciente.values()) {
                    Object[] c = porId.get(texto(caso.get("idpaciente")));
                    if (c == null) continue;
                    String rua = texto(c[1]).trim();
                    String numero = texto(c[2]).trim();
                    String endereco = String.join(", ", java.util.stream.Stream.of(
                            rua.isBlank() ? "" : (numero.isBlank() ? rua : rua + ", " + numero), texto(c[3]).trim(), texto(c[4]).trim())
                            .filter(p -> !p.isBlank()).toList());
                    caso.put("endereco", endereco);
                    caso.put("telefone", texto(c[5]).trim());
                }
            }
            var usuario = securityPermissionService.resolve(requestContext);
            LOG.infof("Casos da hipotese consultados: unidade=%s, sindrome=%s, matricula=%s, pacientes=%d", unidadeSessao, texto(codigo),
                    usuario == null ? "" : usuario.matricula(), porPaciente.size());
            return Response.ok(Map.of("casos", new ArrayList<>(porPaciente.values()))).build();
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Data inválida. Use o formato aaaa-mm-dd.")).build();
        } catch (java.util.NoSuchElementException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Síndrome ou hipótese desconhecida.")).build();
        } catch (Exception e) {
            LOG.error("Falha ao listar casos da hipotese", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity(Map.of("erro", "Não foi possível listar os casos.")).build();
        }
    }

    /** Com JWT vale a unidade da sessao, nunca a informada; sem JWT (dev legado), a informada. */
    private String unidadeEfetiva(String informada) {
        if (escopoMunicipal()) return "";
        String sessao;
        try {
            sessao = securityPermissionService.unidadeDaSessao(requestContext);
        } catch (RuntimeException foraDeRequisicao) {
            // Chamada pelo job do alerta automatico: sem requisicao HTTP, vale a unidade informada.
            sessao = "";
        }
        String valor = sessao.isBlank() ? texto(informada) : sessao;
        return valor.split(":")[0].trim();
    }

    /** Para o job do alerta automatico: respeita a unidade que desligou o alerta de vigilancia. */
    @jakarta.transaction.Transactional
    public boolean alertaAtivoParaJob(String unidade) {
        garantirEstrutura();
        return alertaCabecalhoAtivo(unidade);
    }

    // ---- Visao do municipio (todas as unidades): so vigilancia, CCIH e administracao ----

    private static final List<String> PERFIS_MUNICIPIO = List.of("pvigilanciaepidemiologica", "pccih", "kadm");
    private static final Map<String, Object[]> MUNICIPIO_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    /** Limita a uma varredura do municipio inteiro por vez (mapa municipal ou painel). */
    private static final java.util.concurrent.Semaphore VARREDURA_MUNICIPAL = new java.util.concurrent.Semaphore(1);

    /** So o job agendado (sem requisicao HTTP) liga isto; evita expor o painel sem permissao a quem chama a API. */
    private static final ThreadLocal<Boolean> CHAMADA_DO_JOB = new ThreadLocal<>();

    /** Painel do municipio para o alerta automatico: mesma conta, sem checar usuario (nao ha sessao no job). */
    @Transactional
    public Response painelMunicipioParaJob(LocalDate inicio, LocalDate fim) {
        CHAMADA_DO_JOB.set(Boolean.TRUE);
        try {
            return painelMunicipio(inicio.toString(), fim.toString());
        } finally {
            CHAMADA_DO_JOB.remove();
        }
    }

    private boolean podeVerMunicipio() {
        try {
            var usuario = securityPermissionService.resolve(requestContext);
            return usuario != null && usuario.hasAnyPermission(PERFIS_MUNICIPIO);
        } catch (RuntimeException foraDeRequisicao) {
            return false;
        }
    }

    /** escopo=MUNICIPIO na query libera "todas as unidades" nos endpoints de mapa; sem a permissao, vale a unidade da sessao. */
    private boolean escopoMunicipal() {
        try {
            String escopo = requestContext.getUriInfo().getQueryParameters().getFirst("escopo");
            return "MUNICIPIO".equalsIgnoreCase(escopo) && podeVerMunicipio();
        } catch (RuntimeException foraDeRequisicao) {
            return false;
        }
    }

    /**
     * Painel do municipio: casos por unidade, crescimento diario por doenca e variacao contra o periodo anterior
     * de mesmo tamanho. Usa a mesma varredura e as mesmas definicoes de caso do mapa (catalogo padrao).
     * So agregados; paciente so aparece em regiao/casos, que fica registrado em log.
     */
    @GET @Path("municipio/painel")
    @Transactional
    public Response painelMunicipio(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim) {
        // Uma varredura do municipio por vez: nao disputa o banco com o atendimento nem empilha consultas.
        try {
            if (!VARREDURA_MUNICIPAL.tryAcquire(90, java.util.concurrent.TimeUnit.SECONDS)) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Map.of("erro", "Outra analise do municipio esta em andamento. Tente novamente em instantes.")).build();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity(Map.of("erro", "Consulta interrompida.")).build();
        }
        try {
            return calcularPainelMunicipio(inicio, fim, null);
        } finally {
            VARREDURA_MUNICIPAL.release();
        }
    }

    /**
     * Mesmo painel do municipio (classificacao por doenca, crescimento diario, variacao), restrito a unidade
     * da sessao. So agregados, como o mapa da unidade; com JWT vale a unidade da sessao, nunca a informada.
     */
    @GET @Path("unidade/painel")
    @Transactional
    public Response painelUnidade(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim,
                                  @QueryParam("unidade") String unidade) {
        String unidadeSessao = unidadeEfetiva(unidade);
        if (unidadeSessao.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        return calcularPainelMunicipio(inicio, fim, unidadeSessao);
    }

    /**
     * Visao regional (banco por prefeitura): o painel AGREGADO de cada municipio, lado a lado - casos,
     * variacao, doencas e escala surto/epidemia. Sem paciente, sem ponto no mapa (LGPD). So o responsavel
     * da plataforma ou quem ele designou (decisao 17/11/2026); a vigilancia de cada prefeitura ve so a sua.
     */
    @GET @Path("regional/painel")
    public Response painelRegional(@QueryParam("inicio") String inicio, @QueryParam("fim") String fim) {
        br.com.iv.plataforma.municipio.MunicipioRoteamento municipios = io.quarkus.arc.Arc.container()
                .instance(br.com.iv.plataforma.municipio.MunicipioRoteamento.class).get();
        var usuario = securityPermissionService.resolve(requestContext);
        if (usuario == null || !(usuario.hasPermission("ksuperusuario") || usuario.hasPermission("superusuario"))
                || !municipios.podeAcessarMunicipios(usuario.matricula())) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("erro", "Somente o responsavel pela plataforma, ou quem ele designar, ve todos os municipios."))
                    .build();
        }
        List<Map<String, Object>> lista = new ArrayList<>();
        for (String cod : municipios.municipios()) {
            // Separacao desligada: executarEm ignora o codigo e roda no banco padrao. Listar os outros
            // municipios repetiria os numeros do padrao com outro nome (bug de 18/11/2026).
            if (!municipios.ativa() && !municipios.ehPadrao(cod)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("codibge", cod);
            item.put("municipio", municipios.nomeMunicipio(cod));
            Object[] resultado = new Object[2];
            try {
                municipios.executarEmNovaThread(cod, () -> {
                    CHAMADA_DO_JOB.set(Boolean.TRUE);
                    try {
                        Response r = io.quarkus.narayana.jta.QuarkusTransaction.requiringNew()
                                .call(() -> calcularPainelMunicipio(inicio, fim, null));
                        resultado[0] = r.getStatus();
                        resultado[1] = r.getEntity();
                    } finally {
                        CHAMADA_DO_JOB.remove();
                    }
                });
            } catch (RuntimeException e) {
                LOG.warn("VIGILANCIA-REGIONAL municipio " + cod + " falhou: " + e.getMessage());
                item.put("erro", "Banco do municipio indisponivel.");
                lista.add(item);
                continue;
            }
            if (resultado[1] instanceof Map<?, ?> painel && Integer.valueOf(200).equals(resultado[0])) {
                for (String k : List.of("casos", "anterior", "variacaoPct", "escalaGeral", "escalaDoencas", "doencas", "serie")) {
                    item.put(k, painel.get(k));
                }
            } else {
                item.put("erro", resultado[1] instanceof Map<?, ?> m && m.get("erro") != null ? m.get("erro") : "Sem dados.");
            }
            lista.add(item);
        }
        return Response.ok(Map.of("municipios", lista,
                "aviso", "Somente números agregados de cada município; casos pela definição do catálogo padrão.")).build();
    }

    @SuppressWarnings("unchecked")
    /** unidadeFixa != null: so essa unidade (visao da unidade); null: todas (exige permissao do municipio). */
    private Response calcularPainelMunicipio(String inicio, String fim, String unidadeFixa) {
        try {
            if (unidadeFixa == null && !Boolean.TRUE.equals(CHAMADA_DO_JOB.get()) && !podeVerMunicipio()) {
                return Response.status(Response.Status.FORBIDDEN)
                        .entity(Map.of("erro", "Sem permissao para a visao do municipio.")).build();
            }
            LocalDate dataFim = texto(fim).isBlank() ? LocalDate.now() : LocalDate.parse(texto(fim));
            LocalDate dataInicio = texto(inicio).isBlank() ? dataFim.minusDays(13) : LocalDate.parse(texto(inicio));
            if (dataFim.isBefore(dataInicio) || dataInicio.plusDays(45).isBefore(dataFim)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("erro", "Informe um intervalo de ate 46 dias.")).build();
            }
            long dias = java.time.temporal.ChronoUnit.DAYS.between(dataInicio, dataFim) + 1;
            LocalDate inicioAnterior = dataInicio.minusDays(dias);
            // Banco por municipio: o cache e' estatico, entao a chave leva o municipio (senao um via os numeros do outro).
            String chave = io.quarkus.arc.Arc.container().instance(br.com.iv.plataforma.municipio.MunicipioRoteamento.class)
                    .get().atual() + "|" + dataInicio + "|" + dataFim + (unidadeFixa == null ? "" : "|U:" + unidadeFixa.toUpperCase(Locale.ROOT));
            Object[] cache = MUNICIPIO_CACHE.get(chave);
            if (cache != null && System.currentTimeMillis() - (Long) cache[0] < ALERTA_CACHE_MS) {
                return Response.ok(cache[1]).build();
            }
            garantirEstrutura();
            List<Map<String, Object>> regras = regrasDaConsulta("", "");
            // Regras que sao a mesma doenca com nomes diferentes (ex.: "SRAG" e "Sindrome Respiratoria Aguda Grave")
            // viram uma so; o paciente continua contado uma vez porque os conjuntos se fundem.
            List<String> nomes = new ArrayList<>();
            Map<String, String> nomePorChave = new LinkedHashMap<>();
            Map<String, String> termosPorNome = new LinkedHashMap<>(); // para a tela filtrar o mapa e a lista pela doenca clicada
            for (Map<String, Object> regra : regras) {
                String nome = texto(regra.get("nome"));
                String bruto = nome.isBlank() ? texto(regra.get("termos")) : nome;
                String nomeUnico = nomePorChave.computeIfAbsent(chaveDoenca(bruto), k -> bruto);
                nomes.add(nomeUnico);
                termosPorNome.putIfAbsent(nomeUnico, texto(regra.get("termos")));
            }
            Map<String, String> unidades = new java.util.TreeMap<>();
            if (unidadeFixa != null) unidades.put(unidadeFixa.toUpperCase(Locale.ROOT), unidadeFixa);
            else for (Object o : em.createNativeQuery("""
                    SELECT unidade FROM (
                        SELECT b.unidade FROM bam b WHERE CAST(b.data AS date) BETWEEN :i AND :f
                        UNION
                        SELECT a.unidade FROM aps_atendimento a WHERE a.data_referencia BETWEEN :i AND :f AND a.status <> 'CANCELADO'
                    ) u WHERE COALESCE(TRIM(unidade), '') <> ''
                    """).setParameter("i", inicioAnterior).setParameter("f", dataFim).getResultList()) {
                unidades.putIfAbsent(texto(o).toUpperCase(Locale.ROOT), texto(o));
            }

            java.util.Set<String> pacientesAtual = new java.util.HashSet<>();
            java.util.Set<String> pacientesAnterior = new java.util.HashSet<>();
            Map<LocalDate, Map<String, java.util.Set<String>>> diario = new java.util.TreeMap<>();
            Map<LocalDate, java.util.Set<String>> diarioTotal = new java.util.TreeMap<>();
            List<Map<String, Object>> porUnidade = new ArrayList<>();
            Map<String, java.util.Set<String>> munAtual = new LinkedHashMap<>();
            Map<String, java.util.Set<String>> munAnterior = new LinkedHashMap<>();
            Map<String, List<String>> unidadesDaDoenca = new LinkedHashMap<>();
            // Taxa por 100 mil so no municipio (a populacao atendida por uma unidade nao e conhecida) e so com moradores.
            br.com.iv.service.PopulacaoMunicipio.Municipio populacao = unidadeFixa != null ? null
                    : br.com.iv.service.PopulacaoMunicipio.de(io.quarkus.arc.Arc.container()
                            .instance(br.com.iv.plataforma.municipio.MunicipioRoteamento.class).get().atual());
            java.util.Set<String> moradores = new java.util.HashSet<>();
            Map<String, java.util.Set<String>> moradoresDaDoenca = new LinkedHashMap<>();
            // Como no mapa: caso descartado pela vigilancia nao conta.
            List<Map<String, String>> classificacoes = classificacoesPorIndice(regras);
            for (String unidade : unidades.values()) {
                java.util.Set<String> pacAtual = new java.util.HashSet<>();
                java.util.Set<String> pacAnterior = new java.util.HashSet<>();
                Map<String, java.util.Set<String>> doencaAtual = new LinkedHashMap<>();
                Map<String, java.util.Set<String>> doencaAnterior = new LinkedHashMap<>();
                List<Object[]> linhas = varrer(regras, inicioAnterior, dataFim, unidade, "TODOS");
                ClassificacaoCasoEpidemiologico.aplicar(linhas, classificacoes);
                for (Object[] linha : linhas) {
                    String indices = texto(linha[13]);
                    if (indices.isBlank()) continue;
                    LocalDate dia = LocalDate.parse(texto(linha[4]).substring(0, 10));
                    String paciente = texto(linha[1]);
                    boolean atual = !dia.isBefore(dataInicio);
                    boolean morador = atual && populacao != null
                            && br.com.iv.service.PopulacaoMunicipio.ehMorador(texto(linha[8]), populacao);
                    if (morador) moradores.add(paciente);
                    if (atual) { pacAtual.add(paciente); pacientesAtual.add(paciente); diarioTotal.computeIfAbsent(dia, d -> new java.util.HashSet<>()).add(paciente); }
                    else { pacAnterior.add(paciente); pacientesAnterior.add(paciente); }
                    for (String indice : indices.split(",")) {
                        String doenca = nomes.get(Integer.parseInt(indice.trim()));
                        (atual ? doencaAtual : doencaAnterior).computeIfAbsent(doenca, d -> new java.util.HashSet<>()).add(paciente);
                        (atual ? munAtual : munAnterior).computeIfAbsent(doenca, d -> new java.util.HashSet<>()).add(paciente);
                        if (morador) moradoresDaDoenca.computeIfAbsent(doenca, d -> new java.util.HashSet<>()).add(paciente);
                        if (atual) diario.computeIfAbsent(dia, d -> new LinkedHashMap<>()).computeIfAbsent(doenca, d -> new java.util.HashSet<>()).add(paciente);
                    }
                }
                if (pacAtual.isEmpty() && pacAnterior.isEmpty()) continue;
                List<Map<String, Object>> doencas = new ArrayList<>();
                for (String doenca : doencaAtual.keySet()) {
                    long casos = doencaAtual.get(doenca).size();
                    long anterior = doencaAnterior.getOrDefault(doenca, java.util.Set.of()).size();
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("nome", doenca); d.put("casos", casos); d.put("anterior", anterior); d.put("variacaoPct", variacaoPct(casos, anterior));
                    doencas.add(d);
                    unidadesDaDoenca.computeIfAbsent(doenca, x -> new ArrayList<>()).add(unidade);
                }
                doencas.sort((a, b) -> Long.compare((Long) b.get("casos"), (Long) a.get("casos")));
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("unidade", unidade); u.put("casos", (long) pacAtual.size()); u.put("anterior", (long) pacAnterior.size());
                u.put("variacaoPct", variacaoPct(pacAtual.size(), pacAnterior.size())); u.put("doencas", doencas);
                porUnidade.add(u);
            }
            porUnidade.sort((a, b) -> Long.compare((Long) b.get("casos"), (Long) a.get("casos")));

            Map<String, Long> totalPorDoenca = new LinkedHashMap<>();
            diario.values().forEach(m -> m.forEach((doenca, pacs) -> totalPorDoenca.merge(doenca, (long) pacs.size(), Long::sum)));
            List<Map<String, Object>> serie = new ArrayList<>();
            for (LocalDate dia = dataInicio; !dia.isAfter(dataFim); dia = dia.plusDays(1)) {
                Map<String, Object> ponto = new LinkedHashMap<>();
                ponto.put("data", dia.toString());
                ponto.put("total", (long) diarioTotal.getOrDefault(dia, java.util.Set.of()).size());
                Map<String, Long> doencasDia = new LinkedHashMap<>();
                diario.getOrDefault(dia, Map.of()).forEach((doenca, pacs) -> doencasDia.put(doenca, (long) pacs.size()));
                ponto.put("doencas", doencasDia);
                serie.add(ponto);
            }
            Map<String, Object> resposta = new LinkedHashMap<>();
            resposta.put("inicio", dataInicio.toString()); resposta.put("fim", dataFim.toString());
            resposta.put("inicioAnterior", inicioAnterior.toString());
            resposta.put("casos", (long) pacientesAtual.size()); resposta.put("anterior", (long) pacientesAnterior.size());
            resposta.put("variacaoPct", variacaoPct(pacientesAtual.size(), pacientesAnterior.size()));
            resposta.put("unidades", porUnidade);
            if (populacao != null) {
                resposta.put("populacao", populacao.habitantes());
                resposta.put("populacaoAno", br.com.iv.service.PopulacaoMunicipio.ano());
                resposta.put("populacaoMunicipio", populacao.nome());
                resposta.put("casosMoradores", (long) moradores.size());
                resposta.put("taxa100mil", br.com.iv.service.PopulacaoMunicipio.taxa100mil(moradores.size(), populacao));
            }
            List<Map<String, Object>> escalas = new ArrayList<>();
            for (Map.Entry<String, java.util.Set<String>> e : munAtual.entrySet()) {
                Map<String, Object> escalaDaDoenca = escalaMunicipal(e.getKey(), e.getValue().size(),
                        munAnterior.getOrDefault(e.getKey(), java.util.Set.of()).size(),
                        unidadesDaDoenca.getOrDefault(e.getKey(), List.of()));
                escalaDaDoenca.put("termos", termosPorNome.getOrDefault(e.getKey(), ""));
                if (populacao != null) {
                    long casosMoradores = moradoresDaDoenca.getOrDefault(e.getKey(), java.util.Set.of()).size();
                    escalaDaDoenca.put("casosMoradores", casosMoradores);
                    escalaDaDoenca.put("taxa100mil", br.com.iv.service.PopulacaoMunicipio.taxa100mil(casosMoradores, populacao));
                }
                escalas.add(escalaDaDoenca);
            }
            escalas.sort((a, b) -> {
                int porNivel = Integer.compare((Integer) b.get("ordem"), (Integer) a.get("ordem"));
                return porNivel != 0 ? porNivel : Long.compare((Long) b.get("casos"), (Long) a.get("casos"));
            });
            resposta.put("escalaDoencas", escalas);
            resposta.put("escalaGeral", escalas.isEmpty() ? "NENHUMA" : escalas.get(0).get("escala"));
            resposta.put("serie", serie);
            resposta.put("doencas", totalPorDoenca.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).map(Map.Entry::getKey).toList());
            resposta.put("aviso", "Casos pela definição do catálogo padrão (paciente contado uma vez); não confirma doença nem surto.");
            if (MUNICIPIO_CACHE.size() > 50) MUNICIPIO_CACHE.clear();
            MUNICIPIO_CACHE.put(chave, new Object[] { System.currentTimeMillis(), resposta });
            return Response.ok(resposta).build();
        } catch (java.time.format.DateTimeParseException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Data invalida. Use aaaa-mm-dd.")).build();
        } catch (Exception e) {
            LOG.error("Falha no painel do municipio", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel montar o painel do municipio.")).build();
        }
    }

    // Criterios iniciais da escala no municipio: sao sinais para a vigilancia analisar, nunca declaracao.
    // A calibrar com a vigilancia (mesma ideia do minimo de 20 casos que ja vale para a legenda do mapa).
    private static final int MUN_MINIMO_SURTO = 5;
    private static final int MUN_MINIMO_EPIDEMIA = MINIMO_INVESTIGACAO;
    private static final double MUN_FATOR_CRESCIMENTO = 2d;
    private static final int MUN_UNIDADES_EPIDEMIA = 3;

    /**
     * Escala de uma doenca no municipio. Surto = crescimento forte com casos concentrados; possivel epidemia =
     * crescimento forte, volume alto e espalhado por varias unidades. Sem historico, vale so o volume.
     */
    static Map<String, Object> escalaMunicipal(String doenca, long casos, long anterior, List<String> unidades) {
        double razao = anterior == 0 ? Double.POSITIVE_INFINITY : (double) casos / anterior;
        boolean crescendo = razao >= MUN_FATOR_CRESCIMENTO;
        String escala = "NENHUMA";
        String motivo = "Sem sinal no periodo.";
        if (casos >= MUN_MINIMO_EPIDEMIA && crescendo && unidades.size() >= MUN_UNIDADES_EPIDEMIA) {
            escala = "POSSIVEL_EPIDEMIA";
            motivo = casos + " casos (periodo anterior: " + anterior + ") em " + unidades.size() + " unidades: crescimento com disseminacao.";
        } else if (casos >= MUN_MINIMO_SURTO && crescendo) {
            escala = "POSSIVEL_SURTO";
            motivo = casos + " casos (periodo anterior: " + anterior + ") em " + unidades.size() + " unidade(s): crescimento acima de "
                    + (int) MUN_FATOR_CRESCIMENTO + "x.";
        } else if (casos >= MUN_MINIMO_SURTO && razao >= 1.5) {
            escala = "ELEVACAO";
            motivo = casos + " casos, acima do periodo anterior (" + anterior + ").";
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("doenca", doenca);
        m.put("escala", escala);
        m.put("ordem", List.of("NENHUMA", "ELEVACAO", "POSSIVEL_SURTO", "POSSIVEL_EPIDEMIA").indexOf(escala));
        m.put("casos", casos);
        m.put("anterior", anterior);
        m.put("variacaoPct", variacaoPct(casos, anterior));
        m.put("unidadesAfetadas", unidades.size());
        m.put("unidades", unidades);
        m.put("motivo", motivo);
        return m;
    }

    /** Chave de comparacao do nome da doenca: sem acento, sem parenteses, e a sigla SRAG igual ao nome por extenso. */
    static String chaveDoenca(String nome) {
        String s = Normalizer.normalize(nome == null ? "" : nome, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)", " ").replaceAll("\\s+", " ").trim();
        return s.equals("srag") ? "sindrome respiratoria aguda grave" : s;
    }

    /** Variacao percentual contra o periodo anterior; sem base de comparacao devolve null (a tela mostra "novo"). */
    private static Long variacaoPct(long atual, long anterior) {
        return anterior == 0 ? null : Math.round((atual - anterior) * 100d / anterior);
    }

    /** Alerta do cabecalho ligado por padrao; a unidade pode desligar (chave = sigla da sessao). */
    private boolean alertaCabecalhoAtivo(String unidade) {
        List<?> rows = em.createNativeQuery("SELECT alerta_cabecalho FROM vigilancia_epidemiologica_unidade WHERE unidade=:u")
                .setParameter("u", unidade).getResultList();
        return rows.isEmpty() || !Boolean.FALSE.equals(rows.get(0));
    }

    @GET @Path("configuracao/alerta-cabecalho")
    @Transactional
    public Response configuracaoAlertaCabecalho(@QueryParam("unidade") String unidade) {
        String chave = unidadeEfetiva(unidade);
        if (chave.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        garantirEstrutura();
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("unidade", chave);
        resposta.put("ativo", alertaCabecalhoAtivo(chave));
        return Response.ok(resposta).build();
    }

    @PUT @Path("configuracao/alerta-cabecalho")
    @Transactional
    public Response salvarAlertaCabecalho(Map<String, Object> dto) {
        if (dto == null || dto.get("ativo") == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Informe se o alerta fica ativo.")).build();
        }
        String chave = unidadeEfetiva(texto(dto.get("unidade")));
        if (chave.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        garantirEstrutura();
        boolean ativo = booleano(dto.get("ativo"), true);
        String usuario = texto(dto.get("usuario"));
        em.createNativeQuery("""
                INSERT INTO vigilancia_epidemiologica_unidade (unidade, alerta_cabecalho, atualizado_por, atualizado_em)
                VALUES (:u, :a, :p, now())
                ON CONFLICT (unidade) DO UPDATE SET alerta_cabecalho=EXCLUDED.alerta_cabecalho,
                    atualizado_por=EXCLUDED.atualizado_por, atualizado_em=now()
                """).setParameter("u", chave).setParameter("a", ativo).setParameter("p", usuario).executeUpdate();
        ALERTA_CACHE.remove(porMunicipio(chave));
        LOG.infof("Alerta epidemiologico do cabecalho %s na unidade %s por %s", ativo ? "ligado" : "desligado", chave, usuario);
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("unidade", chave);
        resposta.put("ativo", ativo);
        return Response.ok(resposta).build();
    }

    @GET @Path("configuracao")
    @Transactional
    public Response configuracao(@QueryParam("unidade") String unidade) {
        try {
            garantirEstrutura();
            List<Map<String, Object>> lista = regras(unidade);
            lista.forEach(regra -> regra.put("criterioCaso", DefinicaoCasoEpidemiologico.descricao(texto(regra.get("nome")), texto(regra.get("termos")))));
            return Response.ok(lista).build();
        } catch (Exception e) {
            LOG.error("Falha ao carregar configuracao da vigilancia epidemiologica", e);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "Nao foi possivel preparar a estrutura da vigilancia epidemiologica. Consulte o log do backend."))
                    .build();
        }
    }

    /** Lista da vigilancia: fica fora de "configuracao" para nao exigir a permissao de configurar regras. */
    @GET @Path("casos/{id}")
    @Transactional
    public Response casosDaVigilancia(@PathParam("id") int id) {
        return casos(id);
    }

    @GET @Path("configuracao/{id}/casos")
    @Transactional
    public Response casos(@PathParam("id") int id) {
        garantirEstrutura();
        List<Map<String, Object>> regra = regras("").stream().filter(item -> numero(item.get("id"), 0) == id).toList();
        if (regra.isEmpty()) return Response.status(Response.Status.NOT_FOUND).build();
        Map<String, Object> r = regra.get(0); int janela = numero(r.get("janelaDias"), 7);
        // Lista pacientes: regra de outra unidade e recusada, e regra sem unidade so mostra a unidade da sessao.
        String unidadeSessao = unidadeEfetiva("");
        String unidadeRegra = texto(r.get("unidade")).split(":")[0].trim();
        if (!unidadeSessao.isBlank() && !unidadeRegra.isBlank() && !unidadeSessao.equalsIgnoreCase(unidadeRegra)) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Esta regra não pertence à unidade da sessão.")).build();
        }
        String unidadeConsulta = unidadeRegra.isBlank() ? unidadeSessao : texto(r.get("unidade"));
        CriterioCaso criterio = criterioCaso(List.of(r));
        String noTextoOriginal = criterio.predicado().replace("y.limpo", "x.txt");
        String sql = """
                SELECT DISTINCT ON (b.idbam)
                       b.idbam,p.idpaciente,p.nome,b.data,b.unidade,r.setor,r.queixaprincipal,t.diagnostico_provisorio,
                       a.anamnese,a.comentario,a.hpp,t.evolucao_prescricao,t.obs_enfermagem,ai.frente,ai.verso,
                       (""" + noTextoOriginal + " AND NOT " + criterio.predicado() + """
                       ) AS mencao_negada,
                       NOT """ + noTextoOriginal + """
                        AS sem_criterio, x.txt AS texto_completo
                FROM bam b
                JOIN pacientes p ON p.idpaciente=b.paciente_idpaciente
                JOIN registro r ON r.idregistro=b.registro_idregistro
                LEFT JOIN avaliacao a ON a.idavaliacao=b.avaliacao_idavaliacao
                LEFT JOIN tratamento t ON t.idtratamento=b.tratamento_idtratamento
                LEFT JOIN anamneseinternacao ai ON ai.nbam=b.idbam
                CROSS JOIN LATERAL (SELECT """ + TEXTO_BAM_SQL + """
                 AS txt OFFSET 0) x
                CROSS JOIN LATERAL (SELECT CASE WHEN x.txt ILIKE ANY(CAST(string_to_array(:padroes,'|') AS text[]))
                    THEN REGEXP_REPLACE(x.txt, :negacao, ' ', 'g') ELSE '' END AS limpo OFFSET 0) y
                WHERE CAST(b.data AS date) BETWEEN :inicio AND :fim
                  AND (:unidade='' OR b.unidade=:unidade)
                  AND x.txt ILIKE ANY(CAST(string_to_array(:padroes,'|') AS text[]))
                  AND (""" + noTextoOriginal + """
                       OR x.txt ILIKE ANY(CAST(string_to_array(:conferencia,'|') AS text[])))
                ORDER BY b.idbam, b.data DESC
                LIMIT 500
                """;
        @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery(sql)
                .setParameter("inicio", LocalDate.now().minusDays(janela - 1))
                .setParameter("fim", LocalDate.now())
                .setParameter("unidade", unidadeConsulta)
                .setParameter("acentos", ACENTOS)
                .setParameter("semAcentos", SEM_ACENTOS)
                .setParameter("padroes", criterio.padroesCitados())
                .setParameter("negacao", criterio.negacao())
                .setParameter("conferencia", criterio.padroesConferencia())
                .getResultList();
        List<Map<String,Object>> out = new ArrayList<>();
        for (Object[] x : rows) {
            Map<String,Object> m = new LinkedHashMap<>();
            String[] k={"bam","idpaciente","paciente","data","unidade","setor","queixaPrincipal","diagnostico","anamneseTriagem","comentarioTriagem","hpp","evolucaoMedica","observacaoEnfermagem","anamneseMedicaFrente","anamneseMedicaVerso","mencaoNegada","semCriterio"};
            for(int i=0;i<k.length;i++)m.put(k[i],x[i]);
            m.put("fonte", "GHBAM");
            m.put("atendimento", x[0]);
            // O texto buscado tem mais campos que os informes da tela: mostra o que foi encontrado e de onde veio.
            List<String> encontrados = DefinicaoCasoEpidemiologico.termosNoTexto(texto(x[k.length]),
                    DefinicaoCasoEpidemiologico.termosCitados(texto(r.get("nome")), texto(r.get("termos"))));
            m.put("termosEncontrados", encontrados);
            m.put("trechosEncontrados", DefinicaoCasoEpidemiologico.trechosDoTexto(texto(x[k.length]), encontrados, 70, 4));
            out.add(m);
        }
        anexarEvidencias(r, out);
        out.addAll(casosGpec(r, criterio, unidadeConsulta, janela));
        anexarClassificacoes(id, out);
        anexarLeiturasIa(id, out);
        // Rastreabilidade do acesso a dado identificado; o log nao leva dado do paciente.
        String matricula;
        try {
            var usuario = securityPermissionService.resolve(requestContext);
            matricula = usuario == null ? "" : usuario.matricula();
        } catch (RuntimeException foraDeRequisicao) {
            matricula = "SISTEMA-VIGILANCIA"; // job da segunda leitura automatica
        }
        LOG.infof("Casos da regra consultados: regra=%d, unidade=%s, matricula=%s, atendimentos=%d", id, unidadeConsulta,
                matricula, out.size());
        return Response.ok(out).build();
    }

    /** Atendimentos do G-PEC com o problema (CID/CIAP) da regra. Mesmo criterio da contagem do mapa. */
    private List<Map<String, Object>> casosGpec(Map<String, Object> regra, CriterioCaso criterio, String unidade, int janela) {
        @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
                SELECT a.id, c.id_paciente, COALESCE(NULLIF(TRIM(c.nome_social), ''), c.nome), a.data_referencia, a.unidade, pt.descricao, pt.txt
                FROM aps_atendimento a
                JOIN aps_cidadao c ON c.id = a.id_cidadao
                CROSS JOIN LATERAL (
                    SELECT string_agg(CONCAT_WS(' ', pr.descricao, NULLIF(CONCAT_WS(' / ', NULLIF(pr.cid10, ''), NULLIF(pr.ciap, '')), '')), '; ') AS descricao,
                           ' ' || string_agg(REGEXP_REPLACE(TRANSLATE(LOWER(COALESCE(pr.descricao,'') || ' ' || COALESCE(pr.cid10,'') || ' ' || COALESCE(pr.ciap,'')), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g'), ' ') || ' ' AS txt
                    FROM aps_problema pr
                    WHERE pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                ) pt
                WHERE a.data_referencia BETWEEN :inicio AND :fim
                  AND a.status <> 'CANCELADO'
                  AND (:unidade = '' OR UPPER(a.unidade) = UPPER(:unidade))
                  AND pt.txt ILIKE ANY(CAST(string_to_array(:padroesGpec, '|') AS text[]))
                ORDER BY a.data_referencia DESC, a.id DESC
                LIMIT 500
                """)
                .setParameter("inicio", LocalDate.now().minusDays(janela - 1)).setParameter("fim", LocalDate.now())
                .setParameter("unidade", unidade).setParameter("acentos", ACENTOS).setParameter("semAcentos", SEM_ACENTOS)
                .setParameter("padroesGpec", criterio.padroesGpec())
                .getResultList();
        List<String> termos = DefinicaoCasoEpidemiologico.termosEstruturados(texto(regra.get("nome")), texto(regra.get("termos")));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] x : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fonte", "GPEC");
            m.put("atendimento", x[0]);
            m.put("idpaciente", x[1]);
            m.put("paciente", x[2]);
            m.put("data", texto(x[3]));
            m.put("unidade", x[4]);
            m.put("setor", "G-PEC");
            m.put("diagnostico", x[5]);
            m.put("mencaoNegada", false);
            m.put("semCriterio", false);
            m.put("termosEncontrados", DefinicaoCasoEpidemiologico.termosNoTexto(texto(x[6]), termos));
            out.add(m);
        }
        return out;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON_FICHA = new com.fasterxml.jackson.databind.ObjectMapper();

    /** Laudo e ficha SINAN de cada BAM viram evidencia e, se seguro, sugestao. Nada e gravado; a ficha nao sai do servidor. */
    private void anexarEvidencias(Map<String, Object> regra, List<Map<String, Object>> casos) {
        if (casos.isEmpty()) return;
        String nome = texto(regra.get("nome"));
        String termos = texto(regra.get("termos"));
        String bams = casos.stream().map(caso -> texto(caso.get("bam"))).distinct().collect(java.util.stream.Collectors.joining(",", "{", "}"));
        Map<String, List<EvidenciaCasoEpidemiologico.Evidencia>> porBam = new LinkedHashMap<>();
        // O arquivo do laudo fica de fora: pode ser base64 grande, e a tela so precisa saber que existe.
        @SuppressWarnings("unchecked") List<Object[]> laudos = em.createNativeQuery("""
                SELECT p.bam, p.descricao, p.grupopedidos, CAST(NULL AS varchar), i.nome_exame, i.valor
                FROM pedidoresultadolaboratorio p
                LEFT JOIN pedidoresultadolaboratorio_item i ON i.idpedidoresultado = p.idpedidoresultado
                WHERE p.bam = ANY(CAST(:bams AS int[]))
                """).setParameter("bams", bams).getResultList();
        for (Object[] laudo : laudos) {
            boolean temItem = laudo[4] != null;
            String exame = temItem ? texto(laudo[4]) : texto(laudo[1]) + " " + texto(laudo[2]);
            // Sem item estruturado, o valor pode ser de outro exame do mesmo pedido: nunca vira "reagente", so "ver laudo".
            String valor = temItem ? texto(laudo[5]) : "";
            EvidenciaCasoEpidemiologico.Evidencia evidencia = EvidenciaCasoEpidemiologico.doExame(temItem ? exame : resumoExame(exame), valor, nome, termos);
            if (evidencia != null) porBam.computeIfAbsent(texto(laudo[0]), bam -> new ArrayList<>()).add(evidencia);
        }
        @SuppressWarnings("unchecked") List<Object[]> rapidos = em.createNativeQuery("""
                SELECT idbam, teste, resultado FROM teste_rapido
                WHERE idbam = ANY(CAST(:bams AS int[])) AND cancelado_em IS NULL AND resultado <> 'INVALIDO'
                """).setParameter("bams", bams).getResultList();
        for (Object[] rapido : rapidos) {
            String valor = "REAGENTE".equals(texto(rapido[2])) ? "Reagente" : "Não reagente";
            EvidenciaCasoEpidemiologico.Evidencia evidencia = EvidenciaCasoEpidemiologico.doExame(texto(rapido[1]) + " (teste rápido)", valor, nome, termos);
            if (evidencia != null) porBam.computeIfAbsent(texto(rapido[0]), bam -> new ArrayList<>()).add(evidencia);
        }
        // Desligado ate a leitura do PDF ser conferida com laudos reais: captura, mas nao influencia a vigilancia.
        if (sugestoesLaudoPdf) {
            @SuppressWarnings("unchecked") List<Object[]> lidos = em.createNativeQuery(
                    "SELECT bam, nome_exame, resultado FROM laboratorio_resultado_infeccioso WHERE bam = ANY(CAST(:bams AS int[]))")
                    .setParameter("bams", bams).getResultList();
            for (Object[] lido : lidos) {
                String valor = "REAGENTE".equals(texto(lido[2])) ? "Reagente" : "Não reagente";
                EvidenciaCasoEpidemiologico.Evidencia evidencia = EvidenciaCasoEpidemiologico.doExame(texto(lido[1]), valor, nome, termos);
                if (evidencia != null) porBam.computeIfAbsent(texto(lido[0]), bam -> new ArrayList<>()).add(evidencia);
            }
        }
        @SuppressWarnings("unchecked") List<Object[]> fichas = em.createNativeQuery("""
                SELECT idbam, tipo, dados FROM notificacao_sinan
                WHERE idbam = ANY(CAST(:bams AS int[])) AND status <> 'RASCUNHO'
                """).setParameter("bams", bams).getResultList();
        for (Object[] ficha : fichas) {
            try {
                @SuppressWarnings("unchecked") Map<String, Object> dados = JSON_FICHA.readValue(texto(ficha[2]), Map.class);
                EvidenciaCasoEpidemiologico.Evidencia evidencia = EvidenciaCasoEpidemiologico.daFichaSinan(texto(ficha[1]), dados, nome, termos);
                if (evidencia != null) porBam.computeIfAbsent(texto(ficha[0]), bam -> new ArrayList<>()).add(evidencia);
                List<EvidenciaCasoEpidemiologico.Evidencia> exames = EvidenciaCasoEpidemiologico.examesDaFichaSinan(dados, nome, termos);
                if (!exames.isEmpty()) porBam.computeIfAbsent(texto(ficha[0]), bam -> new ArrayList<>()).addAll(exames);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                // A mensagem da excecao pode citar trecho da ficha: registra so o BAM.
                LOG.warnf("Ficha SINAN com dados ilegiveis ignorada na vigilancia: bam=%s", texto(ficha[0]));
            }
        }
        for (Map<String, Object> caso : casos) {
            List<EvidenciaCasoEpidemiologico.Evidencia> doCaso = porBam.getOrDefault(texto(caso.get("bam")), List.of());
            if (doCaso.isEmpty()) continue;
            caso.put("evidencias", doCaso.stream().map(EvidenciaCasoEpidemiologico::paraTela).toList());
            EvidenciaCasoEpidemiologico.Sugestao sugestao = EvidenciaCasoEpidemiologico.sugerir(doCaso);
            if (sugestao != null) caso.put("sugestao", EvidenciaCasoEpidemiologico.paraTela(sugestao));
        }
    }

    /** grupopedidos pode ser longo: a evidencia mostra so o inicio do que foi pedido. */
    private static String resumoExame(String pedido) {
        String limpo = pedido.replaceAll("\\s+", " ").trim();
        return limpo.length() > 120 ? limpo.substring(0, 120) + "..." : limpo;
    }

    /** Mesma chave de ClassificacaoCasoEpidemiologico.chave(), para BAM ou atendimento do G-PEC. */
    private static final String CHAVE_CASO_SQL = "COALESCE(CAST(idbam AS varchar), 'GPEC-' || CAST(id_aps_atendimento AS varchar))";

    /** Ultima decisao de cada atendimento nesta regra; sem registro o caso segue suspeito. */
    private void anexarClassificacoes(int regraId, List<Map<String, Object>> casos) {
        @SuppressWarnings("unchecked") List<Object[]> rows = !tabelaClassificacaoExiste() ? List.of() : em.createNativeQuery("""
                SELECT DISTINCT ON (idbam, id_aps_atendimento) """ + " " + CHAVE_CASO_SQL + """
                , classificacao, criterio, justificativa, profissional, CAST(criado_em AS varchar)
                FROM vigilancia_caso_classificacao WHERE regra_id=:regra ORDER BY idbam, id_aps_atendimento, id DESC
                """).setParameter("regra", regraId).getResultList();
        Map<String, Object[]> porCaso = new LinkedHashMap<>();
        rows.forEach(row -> porCaso.put(texto(row[0]), row));
        for (Map<String, Object> caso : casos) {
            Object[] row = porCaso.get(ClassificacaoCasoEpidemiologico.chave(caso.get("fonte"), texto(caso.get("atendimento"))));
            caso.put("classificacao", row == null ? ClassificacaoCasoEpidemiologico.SUSPEITO : row[1]);
            if (row == null) continue;
            caso.put("classificacaoCriterio", row[2]);
            caso.put("classificacaoJustificativa", row[3]);
            caso.put("classificacaoProfissional", row[4]);
            caso.put("classificacaoEm", texto(row[5]));
        }
    }

    /** Grava uma nova linha a cada decisao: a anterior fica como historico. Nao altera o prontuario. */
    @POST @Path("casos/{regraId}/{bam}/classificacao") @Transactional
    public Response classificarCaso(@PathParam("regraId") int regraId, @PathParam("bam") int bam, Map<String, Object> dto) {
        return gravarClassificacao(regraId, bam, false, dto);
    }

    @POST @Path("casos/{regraId}/gpec/{atendimento}/classificacao") @Transactional
    public Response classificarCasoGpec(@PathParam("regraId") int regraId, @PathParam("atendimento") long atendimento, Map<String, Object> dto) {
        return gravarClassificacao(regraId, atendimento, true, dto);
    }

    /**
     * Segunda leitura por IA de um caso suspeito do GHBAM: compativel, pouco provavel ou insuficiente, com trechos
     * do proprio texto. Nao grava nada e nao muda a contagem: quem classifica e a vigilancia.
     */
    @POST @Path("casos/{regraId}/{bam}/segunda-leitura") @Transactional
    public Response segundaLeituraCaso(@PathParam("regraId") int regraId, @PathParam("bam") int bam) {
        garantirEstrutura();
        var usuario = securityPermissionService.resolve(requestContext);
        if (usuario == null || texto(usuario.matricula()).isBlank()) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("erro", "Profissional não identificado na sessão.")).build();
        }
        Map<String, Object> regra = regras("").stream().filter(item -> numero(item.get("id"), 0) == regraId).findFirst().orElse(null);
        if (regra == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Regra não encontrada.")).build();
        Object[] resultado = lerCasoComIa(regraId, regra, bam, "TELA", usuario.matricula());
        return Response.status((Integer) resultado[0]).entity(resultado[1]).build();
    }

    /**
     * Le o caso com a IA e grava a leitura (V305). Devolve {status HTTP, corpo}. Na origem AUTOMATICA, atendimento
     * sem mudanca desde a ultima leitura nao chama a IA de novo (status 304).
     */
    private Object[] lerCasoComIa(int regraId, Map<String, Object> regra, int bam, String origem, String matricula) {
        @SuppressWarnings("unchecked") List<Object[]> linhas = em.createNativeQuery("""
                SELECT p.nome, b.unidade, CAST(b.data AS varchar), r.queixaprincipal, r.obsentrada, a.anamnese, a.comentario, a.hpp,
                       CAST(a.tax AS text), CAST(a.spo AS text), CAST(a.glasgow AS text),
                       t.diagnostico_provisorio, t.evolucao_prescricao, t.obs_enfermagem, ai.frente, ai.verso,
                       (SELECT string_agg(e1.relato, ' | ') FROM atendimento e1 WHERE e1.bam=b.idbam),
                       (SELECT string_agg(e2.relato, ' | ') FROM evolucaopaciente e2 WHERE e2.nbam=b.idbam AND e2.inativo IS NOT TRUE),
                       (SELECT string_agg(e3.relato, ' | ') FROM evolucaopacienteenf e3 WHERE e3.nbam=b.idbam),
                       (SELECT string_agg(e4.diagnostico, ' | ') FROM novointernado e4 WHERE e4.nbam=b.idbam),
                       (SELECT string_agg(tr.teste || ' reagente', ', ') FROM teste_rapido tr
                         WHERE tr.idbam=b.idbam AND tr.resultado='REAGENTE' AND tr.cancelado_em IS NULL)
                FROM bam b
                JOIN pacientes p ON p.idpaciente=b.paciente_idpaciente
                JOIN registro r ON r.idregistro=b.registro_idregistro
                LEFT JOIN avaliacao a ON a.idavaliacao=b.avaliacao_idavaliacao
                LEFT JOIN tratamento t ON t.idtratamento=b.tratamento_idtratamento
                LEFT JOIN anamneseinternacao ai ON ai.nbam=b.idbam
                WHERE b.idbam=:bam
                LIMIT 1
                """).setParameter("bam", bam).getResultList();
        if (linhas.isEmpty()) return new Object[] { 404, Map.of("erro", "BAM não encontrado.") };
        Object[] c = linhas.get(0);
        if (!unidadeEfetiva(texto(regra.get("unidade"))).equalsIgnoreCase(texto(c[1]))) {
            return new Object[] { 403, Map.of("erro", "Este atendimento não pertence à unidade da sessão.") };
        }
        Map<String, String> secoes = new LinkedHashMap<>();
        secoes.put("Data do atendimento", texto(c[2]));
        secoes.put("Queixa principal", texto(c[3]));
        secoes.put("Observação da entrada", texto(c[4]));
        secoes.put("Triagem - anamnese", texto(c[5]));
        secoes.put("Triagem - comentário", texto(c[6]));
        secoes.put("Antecedentes (HPP)", texto(c[7]));
        secoes.put("Medido na triagem", String.join(" | ", java.util.stream.Stream.of(
                texto(c[8]).isBlank() ? "" : "temperatura " + texto(c[8]),
                texto(c[9]).isBlank() ? "" : "SpO2 " + texto(c[9]),
                texto(c[10]).isBlank() ? "" : "Glasgow " + texto(c[10])).filter(v -> !v.isBlank()).toList()));
        secoes.put("Teste rápido", texto(c[20]));
        secoes.put("Exposição perguntada na triagem", exposicaoDaTriagem(bam));
        secoes.put("Diagnóstico provisório", texto(c[11]));
        secoes.put("Diagnóstico da internação", texto(c[19]));
        secoes.put("Atendimento médico", texto(c[16]));
        secoes.put("Evolução e prescrição", texto(c[12]));
        secoes.put("Anamnese da internação", (texto(c[14]) + " " + texto(c[15])).trim());
        secoes.put("Evoluções médicas", texto(c[17]));
        secoes.put("Observação de enfermagem", texto(c[13]));
        secoes.put("Evoluções de enfermagem", texto(c[18]));
        String textoCaso = SegundaLeituraCasoEpidemiologico.montarTexto(secoes, texto(c[0]));
        String nomeRegra = texto(regra.get("nome")).isBlank() ? texto(regra.get("termos")) : texto(regra.get("nome"));
        String definicao = DefinicaoCasoEpidemiologico.descricao(texto(regra.get("nome")), texto(regra.get("termos")));
        String hash = sha256(nomeRegra + "|" + definicao + "|" + textoCaso);
        if ("AUTOMATICA".equals(origem) && tabelaLeituraIaExiste() && !em.createNativeQuery("""
                SELECT 1 FROM vigilancia_caso_leitura_ia WHERE regra_id=:regra AND idbam=:bam AND texto_hash=:hash LIMIT 1
                """).setParameter("regra", regraId).setParameter("bam", bam).setParameter("hash", hash).getResultList().isEmpty()) {
            return new Object[] { 304, Map.of() };
        }
        try {
            br.com.iv.iaauditoria.IaAuditoriaContexto.registrar("VIGILANCIA_SEGUNDA_LEITURA", null, bam, "Segunda leitura: " + nomeRegra);
            var resposta = acessoIa.enviarMensagensComMetadados(List.of(
                    Map.of("role", "system", "content", SegundaLeituraCasoEpidemiologico.promptSistema(nomeRegra, definicao)),
                    Map.of("role", "user", "content", textoCaso)), null, 0.1, 1200, "low");
            Map<String, Object> out = SegundaLeituraCasoEpidemiologico.interpretar(resposta.conteudo(), textoCaso);
            out.put("definicao", definicao);
            out.put("provedor", texto(resposta.provedor()));
            out.put("origem", origem);
            gravarLeituraIa(regraId, bam, texto(c[1]), out, hash, origem, matricula);
            LOG.infof("Segunda leitura IA de caso: regra=%d, bam=%d, leitura=%s, origem=%s, matricula=%s, provedor=%s", regraId, bam,
                    out.get("leitura"), origem, matricula, resposta.provedor());
            return new Object[] { 200, out };
        } catch (Exception e) {
            LOG.warnf("Falha na segunda leitura IA regra=%d bam=%d: %s", regraId, bam, e.getMessage());
            return new Object[] { 502, Map.of("erro", "A IA está indisponível. Tente novamente em 1 minuto.") };
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON_LEITURA = new com.fasterxml.jackson.databind.ObjectMapper();
    private volatile boolean tabelaLeituraIaPronta;

    private boolean tabelaLeituraIaExiste() {
        if (tabelaLeituraIaPronta) return true;
        tabelaLeituraIaPronta = Boolean.TRUE.equals(em.createNativeQuery("SELECT to_regclass('vigilancia_caso_leitura_ia') IS NOT NULL").getSingleResult());
        return tabelaLeituraIaPronta;
    }

    private static String sha256(String valor) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(valor.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sem a V305 a leitura so vai para a tela; nunca derruba a resposta. */
    private void gravarLeituraIa(int regraId, int bam, String unidade, Map<String, Object> leitura, String hash, String origem, String matricula) {
        if (!tabelaLeituraIaExiste()) return;
        try {
            em.createNativeQuery("""
                    INSERT INTO vigilancia_caso_leitura_ia (regra_id, idbam, unidade, leitura, motivo, a_favor, contra, falta,
                        trechos_descartados, provedor, texto_hash, origem, matricula)
                    VALUES (:regra, :bam, :unidade, :leitura, :motivo, :afavor, :contra, :falta, :descartados, :provedor, :hash, :origem, :matricula)
                    """)
                    .setParameter("regra", regraId).setParameter("bam", bam).setParameter("unidade", unidade)
                    .setParameter("leitura", texto(leitura.get("leitura"))).setParameter("motivo", texto(leitura.get("motivo")))
                    .setParameter("afavor", JSON_LEITURA.writeValueAsString(leitura.get("aFavor")))
                    .setParameter("contra", JSON_LEITURA.writeValueAsString(leitura.get("contra")))
                    .setParameter("falta", JSON_LEITURA.writeValueAsString(leitura.get("falta")))
                    .setParameter("descartados", leitura.get("trechosDescartados") instanceof Number n ? n.intValue() : 0)
                    .setParameter("provedor", texto(leitura.get("provedor"))).setParameter("hash", hash)
                    .setParameter("origem", origem).setParameter("matricula", texto(matricula))
                    .executeUpdate();
        } catch (Exception e) {
            LOG.warnf("Leitura IA nao gravada regra=%d bam=%d: %s", regraId, bam, e.getMessage());
        }
    }

    /** Ultima leitura de cada BAM da regra, para a tela ja abrir com ela. */
    @SuppressWarnings("unchecked")
    private void anexarLeiturasIa(int regraId, List<Map<String, Object>> casos) {
        if (casos.isEmpty() || !tabelaLeituraIaExiste()) return;
        List<Object[]> rows = em.createNativeQuery("""
                SELECT DISTINCT ON (idbam) CAST(idbam AS varchar), leitura, motivo, a_favor, contra, falta, trechos_descartados, origem,
                       CAST(criado_em AS varchar)
                FROM vigilancia_caso_leitura_ia WHERE regra_id=:regra ORDER BY idbam, id DESC
                """).setParameter("regra", regraId).getResultList();
        Map<String, Object[]> porBam = new java.util.HashMap<>();
        rows.forEach(row -> porBam.put(texto(row[0]), row));
        for (Map<String, Object> caso : casos) {
            if ("GPEC".equals(caso.get("fonte"))) continue;
            Object[] row = porBam.get(texto(caso.get("bam")));
            if (row == null) continue;
            Map<String, Object> leitura = new LinkedHashMap<>();
            leitura.put("leitura", texto(row[1]));
            leitura.put("motivo", texto(row[2]));
            leitura.put("aFavor", listaJson(row[3]));
            leitura.put("contra", listaJson(row[4]));
            leitura.put("falta", listaJson(row[5]));
            leitura.put("trechosDescartados", row[6] instanceof Number n ? n.intValue() : 0);
            leitura.put("origem", texto(row[7]));
            leitura.put("lidoEm", texto(row[8]));
            caso.put("leituraIa", leitura);
        }
    }

    private List<String> listaJson(Object valor) {
        try {
            return texto(valor).isBlank() ? List.of() : JSON_LEITURA.readValue(texto(valor),
                    JSON_LEITURA.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    /** Ultima exposicao perguntada na triagem (V306), em texto para a IA. Sem a migration, vazio. */
    @SuppressWarnings("unchecked")
    private String exposicaoDaTriagem(int bam) {
        if (!Boolean.TRUE.equals(em.createNativeQuery("SELECT to_regclass('triagem_exposicao') IS NOT NULL").getSingleResult())) return "";
        List<Object[]> rows = em.createNativeQuery("""
                SELECT viagem, viagem_local, contato_caso, contato_caso_doenca, exposicao_animal, exposicao_animal_qual
                FROM triagem_exposicao WHERE idbam=:bam ORDER BY id DESC LIMIT 1
                """).setParameter("bam", bam).getResultList();
        if (rows.isEmpty()) return "";
        Object[] e = rows.get(0);
        return br.com.iv.service.ExposicaoEpidemiologicaTriagem.textoLeitura(texto(e[0]), texto(e[1]), texto(e[2]), texto(e[3]), texto(e[4]), texto(e[5]));
    }

    /**
     * Para o job: BAMs suspeitos (sem decisao da vigilancia e que contam como caso) das regras da unidade com sinal
     * para investigacao. Mapa regraId -> BAMs, no maximo {@code maximo} no total.
     */
    @Transactional
    public Map<Integer, List<Integer>> casosParaLeituraAutomatica(String unidade, int maximo) {
        Map<Integer, List<Integer>> out = new LinkedHashMap<>();
        if (!tabelaLeituraIaExiste()) return out;
        Response analise = analisar(unidade);
        if (analise.getStatus() != 200 || !(analise.getEntity() instanceof Map<?, ?> dados) || !(dados.get("sinais") instanceof List<?> sinais)) return out;
        int total = 0;
        for (Object o : sinais) {
            if (!(o instanceof Map<?, ?> sinal) || !Boolean.TRUE.equals(sinal.get("sinalParaInvestigacao"))) continue;
            int regraId = numero(sinal.get("id"), 0);
            if (regraId <= 0) continue;
            Response resposta = casos(regraId);
            if (resposta.getStatus() != 200 || !(resposta.getEntity() instanceof List<?> lista)) continue;
            for (Object item : lista) {
                if (total >= maximo) return out;
                if (!(item instanceof Map<?, ?> caso) || !"GHBAM".equals(caso.get("fonte"))) continue;
                if (Boolean.TRUE.equals(caso.get("mencaoNegada")) || Boolean.TRUE.equals(caso.get("semCriterio"))) continue;
                if (!ClassificacaoCasoEpidemiologico.SUSPEITO.equals(caso.get("classificacao"))) continue;
                int bam = numero(caso.get("bam"), 0);
                if (bam <= 0) continue;
                out.computeIfAbsent(regraId, k -> new ArrayList<>()).add(bam);
                total++;
            }
        }
        return out;
    }

    /** Para o job: le um caso. true quando a IA foi chamada (atendimento novo ou alterado). */
    @Transactional
    public boolean lerCasoAutomatico(int regraId, int bam) {
        Map<String, Object> regra = regras("").stream().filter(item -> numero(item.get("id"), 0) == regraId).findFirst().orElse(null);
        if (regra == null) return false;
        Object[] resultado = lerCasoComIa(regraId, regra, bam, "AUTOMATICA", "SISTEMA-VIGILANCIA");
        return (Integer) resultado[0] != 304;
    }

    private Response gravarClassificacao(int regraId, long idAtendimento, boolean gpec, Map<String, Object> dto) {
        garantirEstrutura();
        String classificacao = texto(dto == null ? null : dto.get("classificacao")).toUpperCase(Locale.ROOT);
        String criterio = texto(dto == null ? null : dto.get("criterio")).toUpperCase(Locale.ROOT);
        String justificativa = texto(dto == null ? null : dto.get("justificativa"));
        String invalida = ClassificacaoCasoEpidemiologico.validar(classificacao, criterio, justificativa);
        if (invalida != null) return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", invalida)).build();
        if (!tabelaClassificacaoExiste()) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity(Map.of("erro", "A classificação de casos ainda não está disponível. Confirme a aplicação da migration V240.")).build();
        }
        var usuario = securityPermissionService.resolve(requestContext);
        if (usuario == null || texto(usuario.matricula()).isBlank()) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("erro", "Profissional não identificado na sessão.")).build();
        }
        Map<String, Object> regra = regras("").stream().filter(item -> numero(item.get("id"), 0) == regraId).findFirst().orElse(null);
        if (regra == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Regra não encontrada.")).build();
        @SuppressWarnings("unchecked") List<Object[]> atendimento = em.createNativeQuery(gpec
                ? "SELECT a.unidade, c.id_paciente FROM aps_atendimento a JOIN aps_cidadao c ON c.id = a.id_cidadao WHERE a.id=:id AND a.status <> 'CANCELADO'"
                : "SELECT unidade, paciente_idpaciente FROM bam WHERE idbam=:id")
                .setParameter("id", idAtendimento).getResultList();
        if (atendimento.isEmpty()) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", gpec ? "Atendimento do G-PEC não encontrado." : "BAM não encontrado.")).build();
        String unidade = unidadeEfetiva(texto(regra.get("unidade")));
        String unidadeCaso = texto(atendimento.get(0)[0]);
        if (!unidade.equalsIgnoreCase(unidadeCaso)) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Este atendimento não pertence à unidade da sessão.")).build();
        }
        em.createNativeQuery("""
                INSERT INTO vigilancia_caso_classificacao
                    (regra_id, doenca, unidade, """ + (gpec ? "id_aps_atendimento" : "idbam") + """
                , idpaciente, classificacao, criterio, justificativa, matricula, profissional)
                VALUES (:regra, :doenca, :unidade, :id, CAST(NULLIF(:paciente, '') AS integer), :classificacao, :criterio, :justificativa, :matricula, :profissional)
                """)
                .setParameter("regra", regraId).setParameter("doenca", texto(regra.get("nome"))).setParameter("unidade", unidadeCaso)
                .setParameter("id", idAtendimento).setParameter("paciente", texto(atendimento.get(0)[1])).setParameter("classificacao", classificacao)
                .setParameter("criterio", criterio).setParameter("justificativa", justificativa)
                .setParameter("matricula", usuario.matricula()).setParameter("profissional", texto(usuario.nome()))
                .executeUpdate();
        limparCaches();
        LOG.infof("Caso epidemiologico classificado: regra=%d, atendimento=%s, classificacao=%s, matricula=%s", regraId,
                ClassificacaoCasoEpidemiologico.chave(gpec ? "GPEC" : "GHBAM", idAtendimento), classificacao, usuario.matricula());
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("classificacao", classificacao);
        resposta.put("classificacaoCriterio", criterio);
        resposta.put("classificacaoJustificativa", justificativa);
        resposta.put("classificacaoProfissional", texto(usuario.nome()));
        return Response.status(Response.Status.CREATED).entity(resposta).build();
    }

    private String motivoDoSinal(AvaliacaoSinalEpidemiologico.Resultado r, boolean ocorrenciaAberta) {
        return switch (r.estado()) {
            case CASO_RARO -> "Agravo raro ou grave: um caso já justifica investigar.";
            case SUBINDO -> r.compativelComEpoca()
                    ? "Acima das últimas semanas, mas dentro do esperado para a época do ano."
                    : String.format("Acima do esperado para as últimas semanas (esperado: %.1f).", r.esperadoRecente());
            case ACIMA_DA_EPOCA -> String.format("Estável nas últimas semanas, mas acima da mesma época de anos anteriores (esperado: %.1f).", r.esperadoEpoca());
            case EM_CURSO -> "Em curso: os casos seguem no patamar do alerta e a ocorrência fica aberta até alguém encerrar.";
            case REVISADO -> "Acima do esperado, mas a ocorrência já foi encerrada ou descartada nesta janela.";
            case NORMAL -> ocorrenciaAberta ? "Dentro do esperado, com ocorrência ainda aberta para encerrar." : "Dentro do esperado.";
        };
    }

    @POST @Path("configuracao") @Transactional
    public Response criar(Map<String, Object> dto) {
        garantirEstrutura(); validar(dto); limparCaches(); String unidade = unidadeEfetiva(texto(dto.get("unidade")));
        em.createNativeQuery("INSERT INTO vigilancia_epidemiologica_regra (unidade,nome,termos,ativo,janela_dias,minimo_casos,fator_alerta,responsavel) VALUES (:u,:n,:t,:a,:j,:m,:f,:r)")
          .setParameter("u", unidade).setParameter("n", texto(dto.get("nome"))).setParameter("t", texto(dto.get("termos"))).setParameter("a", booleano(dto.get("ativo"), true)).setParameter("j", numero(dto.get("janelaDias"), 7)).setParameter("m", numero(dto.get("minimoCasos"), 3)).setParameter("f", decimal(dto.get("fatorAlerta"), 2)).setParameter("r", texto(dto.get("responsavel"))).executeUpdate();
        return Response.status(Response.Status.CREATED).build();
    }

    @PUT @Path("configuracao/{id}") @Transactional
    public Response atualizar(@PathParam("id") int id, Map<String, Object> dto) {
        garantirEstrutura(); validar(dto); limparCaches();
        int total = em.createNativeQuery("UPDATE vigilancia_epidemiologica_regra SET nome=:n,termos=:t,ativo=:a,janela_dias=:j,minimo_casos=:m,fator_alerta=:f,responsavel=:r,atualizado_em=now() WHERE id=:id")
          .setParameter("id", id).setParameter("n", texto(dto.get("nome"))).setParameter("t", texto(dto.get("termos"))).setParameter("a", booleano(dto.get("ativo"), true)).setParameter("j", numero(dto.get("janelaDias"), 7)).setParameter("m", numero(dto.get("minimoCasos"), 3)).setParameter("f", decimal(dto.get("fatorAlerta"), 2)).setParameter("r", texto(dto.get("responsavel"))).executeUpdate();
        return total == 0 ? Response.status(Response.Status.NOT_FOUND).build() : Response.noContent().build();
    }

    @POST @Path("ocorrencia/{id}/investigacao")
    public Response registrarInvestigacao(@PathParam("id") int id, Map<String, Object> dto) {
        String acao = texto(dto == null ? null : dto.get("acao")).toLowerCase();
        String justificativa = texto(dto == null ? null : dto.get("justificativa"));
        String medida = texto(dto == null ? null : dto.get("medida"));
        if (!List.of("assumir", "confirmar", "descartar", "encerrar").contains(acao)) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Acao de investigacao invalida.")).build();
        }
        if (!"assumir".equals(acao) && (justificativa.isBlank() || medida.isBlank())) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Justificativa e medida adotada sao obrigatorias.")).build();
        }
        Map<String, Object> atual;
        try {
            atual = ocorrenciaSistemaService.dados(id);
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Ocorrência não encontrada.")).build();
        }
        String sessao = unidadeEfetiva("");
        // "TODAS" = ocorrencia que perdeu a unidade no bug antigo de atualizacao parcial; precisa poder ser encerrada.
        if (!sessao.isBlank() && !"TODAS".equalsIgnoreCase(texto(atual.get("unidade"))) && !sessao.equalsIgnoreCase(texto(atual.get("unidade")))) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Esta ocorrência não pertence à unidade da sessão.")).build();
        }
        var usuario = securityPermissionService.resolve(requestContext);
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("usuario", usuario == null ? texto(dto == null ? null : dto.get("usuario")) : texto(usuario.nome()));
        patch.put("observacao", "Investigacao " + acao + ". Justificativa: " + justificativa + ". Medida: " + medida);
        if ("assumir".equals(acao)) { patch.put("status", "analise"); patch.put("responsavel", texto(dto == null ? null : dto.get("responsavel"))); }
        if ("confirmar".equals(acao)) patch.put("status", "analise");
        // Descartar tambem encerra: senao o sinal ficaria "em curso" para sempre.
        if ("encerrar".equals(acao) || "descartar".equals(acao)) patch.put("status", "resolvida");
        Map<String, Object> atualizada = ocorrenciaSistemaService.atualizarCampos(id, patch);
        limparCaches();
        return Response.ok(atualizada).build();
    }

    @POST @Path("sinan/{id}/fluxo")
    public Response atualizarFluxoSinan(@PathParam("id") Long id, Map<String, Object> dto) {
        if (dto == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Dados da acao SINAN sao obrigatorios.")).build();
        }
        try {
            NotificacaoSinan item = notificacaoSinanService.avancarFluxo(
                    id,
                    texto(dto.get("acao")),
                    texto(dto.get("usuario")),
                    texto(dto.get("referencia")),
                    texto(dto.get("observacao"))
            );
            if (item == null) {
                return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "Ficha SINAN nao encontrada.")).build();
            }
            return Response.ok(item).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", e.getMessage())).build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(Map.of("erro", e.getMessage())).build();
        } catch (Exception e) {
            LOG.errorf(e, "Falha ao atualizar fluxo SINAN. notificacaoId=%s, acao=%s", id, texto(dto.get("acao")));
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("erro", "O fluxo SINAN esta temporariamente indisponivel. Tente novamente; se persistir, consulte o log do backend."))
                    .build();
        }
    }

    @DELETE @Path("configuracao/{id}") @Transactional
    public Response excluir(@PathParam("id") int id) {
        garantirEstrutura(); limparCaches();
        int total = em.createNativeQuery("DELETE FROM vigilancia_epidemiologica_regra WHERE id=:id")
                .setParameter("id", id).executeUpdate();
        return total == 0 ? Response.status(Response.Status.NOT_FOUND).build() : Response.noContent().build();
    }

    /**
     * Conta pacientes (uma vez cada) por regra numa unica consulta: o texto de cada
     * atendimento e montado e limpo uma vez e testado contra a definicao de cada regra.
     * Devolve {casos, so com mencao negada, citam termos sem cumprir a definicao}, na ordem
     * das regras. O G-PEC usa problema estruturado: conta o agravo registrado pelo profissional.
     */
    private long[][] contarPorRegra(String unidade, List<Map<String, Object>> regras, LocalDate inicio, LocalDate fim, boolean gpec) {
        if (regras.isEmpty()) return new long[0][3];
        String fonte = gpec ? "GPEC" : "GHBAM";
        return contarDasLinhas(varrer(regras, inicio, fim, unidade, fonte), regras.size(), inicio, fim, fonte);
    }

    private record ContagemRegra(long atual, long base, long negadas, long semCriterio, Double mediaEpoca, double ajusteRecente,
                                 double ajusteEpoca, long confirmados, long provaveis, long descartados) {}
    private static final ContagemRegra CONTAGEM_VAZIA = new ContagemRegra(0, 0, 0, 0, null, 1d, 1d, 0, 0, 0);
    private static final int ANOS_EPOCA = 2;
    // Janela de meio ano ou mais ja cobre a sazonalidade e encareceria a varredura.
    private static final int JANELA_MAXIMA_EPOCA = 180;

    /** Contagens por regra, ja com a decisao humana por caso; uma varredura por janela distinta, nao por regra. */
    private Map<Map<String, Object>, ContagemRegra> contarPorJanela(String unidade, List<Map<String, Object>> regras) {
        Map<Map<String, Object>, ContagemRegra> resultado = new java.util.IdentityHashMap<>();
        regras.forEach(regra -> resultado.put(regra, CONTAGEM_VAZIA));
        Map<Integer, List<Map<String, Object>>> porJanela = gruposPorJanela(regras);
        Map<Integer, Map<String, String>> classificacoes = classificacoesDasRegras(regras);
        LocalDate hoje = LocalDate.now();
        porJanela.forEach((janela, grupo) -> {
            List<Map<String, String>> porRegra = grupo.stream()
                    .map(regra -> classificacoes.getOrDefault(numero(regra.get("id"), 0), Map.<String, String>of())).toList();
            LocalDate inicioAtual = hoje.minusDays(janela - 1);
            List<Object[]> linhasAtuais = varrer(grupo, inicioAtual, hoje, unidade, "GHBAM");
            long[][] resumo = ClassificacaoCasoEpidemiologico.aplicar(linhasAtuais, porRegra);
            long[][] atual = contarDasLinhas(linhasAtuais, grupo.size(), inicioAtual, hoje, "GHBAM");
            LocalDate inicioBase = hoje.minusDays(janela * 5L);
            LocalDate fimBase = hoje.minusDays(janela);
            long[][] base = contarComClassificacao(grupo, porRegra, inicioBase, fimBase, unidade);
            double atendimentosAtuais = atendimentos(unidade, inicioAtual, hoje);
            double ajusteRecente = AvaliacaoSinalEpidemiologico.ajustePorAtendimentos(atendimentosAtuais, atendimentos(unidade, inicioBase, fimBase) / 4d);
            // Ano sem nenhum atendimento na unidade e falta de historico, nao "zero casos".
            long[] casosEpoca = new long[grupo.size()];
            long atendimentosEpoca = 0;
            int anosComDado = 0;
            for (int ano = 1; janela < JANELA_MAXIMA_EPOCA && ano <= ANOS_EPOCA; ano++) {
                LocalDate inicio = inicioAtual.minusYears(ano);
                LocalDate fim = hoje.minusYears(ano);
                long noAno = atendimentos(unidade, inicio, fim);
                if (noAno == 0) continue;
                long[][] contagem = contarComClassificacao(grupo, porRegra, inicio, fim, unidade);
                for (int i = 0; i < grupo.size(); i++) casosEpoca[i] += contagem[i][0];
                atendimentosEpoca += noAno;
                anosComDado++;
            }
            double ajusteEpoca = anosComDado == 0 ? 1d
                    : AvaliacaoSinalEpidemiologico.ajustePorAtendimentos(atendimentosAtuais, (double) atendimentosEpoca / anosComDado);
            for (int i = 0; i < grupo.size(); i++) {
                resultado.put(grupo.get(i), new ContagemRegra(atual[i][0], base[i][0], atual[i][1], atual[i][2],
                        anosComDado == 0 ? null : (double) casosEpoca[i] / anosComDado, ajusteRecente, ajusteEpoca,
                        resumo[i][0], resumo[i][1], resumo[i][2]));
            }
        });
        return resultado;
    }

    private Map<Integer, List<Map<String, Object>>> gruposPorJanela(List<Map<String, Object>> regras) {
        Map<Integer, List<Map<String, Object>>> porJanela = new LinkedHashMap<>();
        for (Map<String, Object> regra : regras) {
            if (texto(regra.get("termos")).isBlank()) continue;
            porJanela.computeIfAbsent(numero(regra.get("janelaDias"), 7), j -> new ArrayList<>()).add(regra);
        }
        return porJanela;
    }

    private long[][] contarComClassificacao(List<Map<String, Object>> grupo, List<Map<String, String>> porRegra, LocalDate inicio, LocalDate fim, String unidade) {
        // So periodos de comparacao passam por aqui: os dias antigos vem da memoria. A janela atual e sempre lida na hora.
        List<Object[]> linhas = varrerComHistorico(grupo, inicio, fim, unidade, "GHBAM");
        ClassificacaoCasoEpidemiologico.aplicar(linhas, porRegra);
        return contarDasLinhas(linhas, grupo.size(), inicio, fim, "GHBAM");
    }

    private long atendimentos(String unidade, LocalDate inicio, LocalDate fim) {
        return ((Number) em.createNativeQuery("SELECT count(*) FROM bam b WHERE CAST(b.data AS date) BETWEEN :inicio AND :fim AND (:unidade='' OR b.unidade=:unidade)")
                .setParameter("inicio", inicio).setParameter("fim", fim).setParameter("unidade", texto(unidade))
                .getSingleResult()).longValue();
    }

    /** BAMs descartados cujo diagnostico cita a doenca da regra, como literal de array do PostgreSQL. */
    private String bamsDescartadosDosAcumulos(String unidade, LocalDate inicio, LocalDate fim) {
        if (!tabelaClassificacaoExiste()) return "{}";
        @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
                SELECT * FROM (
                    SELECT DISTINCT ON (c.regra_id, c.idbam) c.regra_id, c.idbam, c.classificacao, t.diagnostico_provisorio
                    FROM vigilancia_caso_classificacao c
                    JOIN bam b ON b.idbam = c.idbam
                    LEFT JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                    WHERE b.unidade = :unidade AND CAST(b.data AS date) BETWEEN :inicio AND :fim
                    ORDER BY c.regra_id, c.idbam, c.id DESC
                ) ultima WHERE classificacao = 'DESCARTADO'
                """).setParameter("unidade", unidade).setParameter("inicio", inicio).setParameter("fim", fim).getResultList();
        if (rows.isEmpty()) return "{}";
        Map<Integer, Map<String, Object>> regrasPorId = new LinkedHashMap<>();
        regras(unidade).forEach(regra -> regrasPorId.put(numero(regra.get("id"), 0), regra));
        java.util.Set<String> bams = new java.util.LinkedHashSet<>();
        for (Object[] row : rows) {
            Map<String, Object> regra = regrasPorId.get(((Number) row[0]).intValue());
            if (regra != null && DefinicaoCasoEpidemiologico.diagnosticoCitaRegra(texto(row[3]), texto(regra.get("nome")), texto(regra.get("termos")))) {
                bams.add(String.valueOf(((Number) row[1]).intValue()));
            }
        }
        return "{" + String.join(",", bams) + "}";
    }

    private static volatile boolean tabelaClassificacaoPronta = false;

    /** Sem a V240 o sinal e o mapa seguem pela leitura do texto: consulta com erro abortaria a transacao inteira. */
    private boolean tabelaClassificacaoExiste() {
        if (tabelaClassificacaoPronta) return true;
        tabelaClassificacaoPronta = Boolean.TRUE.equals(em.createNativeQuery("SELECT to_regclass('vigilancia_caso_classificacao') IS NOT NULL").getSingleResult());
        return tabelaClassificacaoPronta;
    }

    /** Classificacoes na ordem das regras; regra do catalogo padrao ("padrao-N") nao tem id numerico nem classificacao. */
    private List<Map<String, String>> classificacoesPorIndice(List<Map<String, Object>> regras) {
        Map<Integer, Map<String, String>> porRegra = classificacoesDasRegras(regras);
        return regras.stream().map(regra -> porRegra.getOrDefault(numero(regra.get("id"), 0), Map.<String, String>of())).toList();
    }

    /** regra -> atendimento (chave com a fonte) -> classificacao mais recente. */
    private Map<Integer, Map<String, String>> classificacoesDasRegras(List<Map<String, Object>> regras) {
        Map<Integer, Map<String, String>> out = new LinkedHashMap<>();
        List<Integer> ids = regras.stream().map(regra -> numero(regra.get("id"), 0)).filter(id -> id > 0).toList();
        if (ids.isEmpty() || !tabelaClassificacaoExiste()) return out;
        @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
                SELECT DISTINCT ON (regra_id, idbam, id_aps_atendimento) regra_id, """ + " " + CHAVE_CASO_SQL + """
                , classificacao
                FROM vigilancia_caso_classificacao WHERE regra_id IN (:ids) ORDER BY regra_id, idbam, id_aps_atendimento, id DESC
                """).setParameter("ids", ids).getResultList();
        for (Object[] row : rows) {
            out.computeIfAbsent(((Number) row[0]).intValue(), id -> new LinkedHashMap<>()).put(texto(row[1]), texto(row[2]));
        }
        return out;
    }

    private long contar(String unidade, String termos, LocalDate inicio, LocalDate fim) {
        if (termos.isBlank()) return 0;
        String sql = """
                SELECT count(DISTINCT b.idbam)
                FROM bam b
                JOIN registro r ON r.idregistro=b.registro_idregistro
                LEFT JOIN avaliacao a ON a.idavaliacao=b.avaliacao_idavaliacao
                LEFT JOIN tratamento t ON t.idtratamento=b.tratamento_idtratamento
                LEFT JOIN anamneseinternacao ai ON ai.nbam=b.idbam
                WHERE CAST(b.data AS date) BETWEEN :inicio AND :fim
                  AND (:unidade='' OR b.unidade=:unidade)
                  AND (' ' || REGEXP_REPLACE(TRANSLATE(LOWER(
                    COALESCE(r.queixaprincipal,'') || ' ' ||
                    COALESCE(r.obsentrada,'') || ' ' ||
                    COALESCE(a.anamnese,'') || ' ' ||
                    COALESCE(a.comentario,'') || ' ' ||
                    COALESCE(a.hpp,'') || ' ' ||
                    COALESCE(a.risco,'') || ' ' ||
                    COALESCE(t.diagnostico_provisorio,'') || ' ' ||
                    COALESCE(t.evolucao_prescricao,'') || ' ' ||
                    COALESCE(t.obs_enfermagem,'') || ' ' ||
                    COALESCE(ai.frente,'') || ' ' ||
                    COALESCE(ai.verso,'')
                  ), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g') || ' ') ILIKE ANY(CAST(string_to_array(:padroes, '|') AS text[]))
                """;
        Query q = em.createNativeQuery(sql)
                .setParameter("inicio", inicio)
                .setParameter("fim", fim)
                .setParameter("unidade", texto(unidade))
                .setParameter("acentos", ACENTOS)
                .setParameter("semAcentos", SEM_ACENTOS)
                .setParameter("padroes", padroesBusca(termos));
        return ((Number) q.getSingleResult()).longValue();
    }

    private long contarGpec(String unidade, String termos, LocalDate inicio, LocalDate fim) {
        if (termos.isBlank()) return 0;
        String sql = """
                SELECT count(DISTINCT a.id)
                FROM aps_atendimento a
                JOIN aps_problema pr ON pr.id_atendimento = a.id AND pr.tipo = 'PROBLEMA'
                WHERE a.data_referencia BETWEEN :inicio AND :fim
                  AND a.status <> 'CANCELADO'
                  AND (:unidade='' OR UPPER(a.unidade)=UPPER(:unidade))
                  AND (' ' || REGEXP_REPLACE(TRANSLATE(LOWER(COALESCE(pr.descricao,'') || ' ' || COALESCE(pr.cid10,'') || ' ' || COALESCE(pr.ciap,'')), :acentos, :semAcentos), '[^a-z0-9]+', ' ', 'g') || ' ')
                      ILIKE ANY(CAST(string_to_array(:padroes, '|') AS text[]))
                """;
        return ((Number) em.createNativeQuery(sql)
                .setParameter("inicio", inicio)
                .setParameter("fim", fim)
                .setParameter("unidade", texto(unidade))
                .setParameter("acentos", ACENTOS)
                .setParameter("semAcentos", SEM_ACENTOS)
                .setParameter("padroes", padroesBusca(termos))
                .getSingleResult()).longValue();
    }

    private void carregarPendenciasSinan(Map<String, Object> resposta, String unidade) {
        try {
            resposta.put("pendenciasSinan", notificacaoSinanService.listarPendenciasPorUnidade(unidade));
            resposta.put("pendenciasSinanDisponivel", true);
        } catch (Exception e) {
            LOG.errorf(e, "Falha ao consultar pendencias SINAN. unidade=%s", texto(unidade));
            resposta.put("pendenciasSinan", List.of());
            resposta.put("pendenciasSinanDisponivel", false);
            resposta.put("erroPendenciasSinan", "Nao foi possivel carregar a fila SINAN. Atualize a tela; se persistir, consulte o log do backend.");
        }
    }

    private static volatile boolean estruturaPronta = false;
    private static final Object LOCK_ESTRUTURA = new Object();

    private void garantirEstrutura() {
        if (estruturaPronta) return;
        synchronized (LOCK_ESTRUTURA) {
            if (estruturaPronta) return;
            em.createNativeQuery("""
                    CREATE TABLE IF NOT EXISTS vigilancia_epidemiologica_regra (
                        id SERIAL PRIMARY KEY, unidade VARCHAR(30) NOT NULL DEFAULT '', nome VARCHAR(120) NOT NULL,
                        termos TEXT NOT NULL, ativo BOOLEAN NOT NULL DEFAULT TRUE, janela_dias INTEGER NOT NULL DEFAULT 7,
                        minimo_casos INTEGER NOT NULL DEFAULT 3, fator_alerta NUMERIC(8,2) NOT NULL DEFAULT 2,
                        responsavel VARCHAR(500) NOT NULL DEFAULT '', criado_em TIMESTAMP NOT NULL DEFAULT now(),
                        atualizado_em TIMESTAMP NOT NULL DEFAULT now()
                    )
                    """).executeUpdate();
            em.createNativeQuery("CREATE INDEX IF NOT EXISTS idx_vigilancia_regra_unidade ON vigilancia_epidemiologica_regra (unidade, ativo)").executeUpdate();
            em.createNativeQuery("""
                    CREATE TABLE IF NOT EXISTS vigilancia_epidemiologica_unidade (
                        unidade VARCHAR(30) PRIMARY KEY, alerta_cabecalho BOOLEAN NOT NULL DEFAULT TRUE,
                        atualizado_por VARCHAR(120) NOT NULL DEFAULT '', atualizado_em TIMESTAMP NOT NULL DEFAULT now()
                    )
                    """).executeUpdate();
            // Chave do alerta automatico (valor unico do municipio): coluna propria na mesma tabela, sem tabela nova.
            em.createNativeQuery("ALTER TABLE vigilancia_epidemiologica_unidade ADD COLUMN IF NOT EXISTS alerta_automatico BOOLEAN").executeUpdate();
            estruturaPronta = true;
        }
    }

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "ghbam.vigilancia.alerta-automatico.enabled", defaultValue = "false")
    boolean alertaAutomaticoPadrao;

    private static final List<String> PERFIS_CONFIGURAR_ALERTA = List.of("pconfiguracaovigilanciaepidemiologica", "pccih", "kadm");

    /** Alerta automatico de UMA unidade: o valor gravado por ela vale; sem registro, vale o padrao da configuracao do servidor. */
    @Transactional
    public boolean alertaAutomaticoAtivo(String unidade, boolean padrao) {
        garantirEstrutura();
        List<?> rows = em.createNativeQuery("SELECT alerta_automatico FROM vigilancia_epidemiologica_unidade WHERE unidade=:u")
                .setParameter("u", texto(unidade)).getResultList();
        return rows.isEmpty() || rows.get(0) == null ? padrao : Boolean.TRUE.equals(rows.get(0));
    }

    /** Cada unidade liga/desliga so o seu: a chave e sempre a unidade da sessao (JWT), nunca a do corpo ou da query. */
    @GET @Path("configuracao/alerta-automatico")
    @Transactional
    public Response configuracaoAlertaAutomatico() {
        String chave = unidadeEfetiva("");
        if (chave.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        garantirEstrutura();
        List<?> rows = em.createNativeQuery("SELECT alerta_automatico, atualizado_por, atualizado_em FROM vigilancia_epidemiologica_unidade WHERE unidade=:u")
                .setParameter("u", chave).getResultList();
        Map<String, Object> resposta = new LinkedHashMap<>();
        boolean gravado = !rows.isEmpty() && ((Object[]) rows.get(0))[0] != null;
        resposta.put("unidade", chave);
        resposta.put("ativo", alertaAutomaticoAtivo(chave, alertaAutomaticoPadrao));
        resposta.put("definidoNaPagina", gravado);
        resposta.put("podeAlterar", temPerfil(PERFIS_CONFIGURAR_ALERTA));
        if (gravado) {
            Object[] r = (Object[]) rows.get(0);
            resposta.put("atualizadoPor", texto(r[1]));
            resposta.put("atualizadoEm", texto(r[2]));
        }
        return Response.ok(resposta).build();
    }

    @PUT @Path("configuracao/alerta-automatico")
    @Transactional
    public Response salvarAlertaAutomatico(Map<String, Object> dto) {
        if (!temPerfil(PERFIS_CONFIGURAR_ALERTA)) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Sem permissao para configurar o alerta automatico.")).build();
        }
        if (dto == null || dto.get("ativo") == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Informe se o alerta automatico fica ativo.")).build();
        }
        String chave = unidadeEfetiva("");
        if (chave.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        garantirEstrutura();
        boolean ativo = booleano(dto.get("ativo"), false);
        var usuario = securityPermissionService.resolve(requestContext);
        String quem = usuario == null ? "" : usuario.matricula(); // do login, nunca do corpo da requisicao
        em.createNativeQuery("""
                INSERT INTO vigilancia_epidemiologica_unidade (unidade, alerta_cabecalho, alerta_automatico, atualizado_por, atualizado_em)
                VALUES (:u, TRUE, :a, :p, now())
                ON CONFLICT (unidade) DO UPDATE SET alerta_automatico=EXCLUDED.alerta_automatico,
                    atualizado_por=EXCLUDED.atualizado_por, atualizado_em=now()
                """).setParameter("u", chave).setParameter("a", ativo).setParameter("p", quem).executeUpdate();
        LOG.infof("Alerta epidemiologico automatico %s na unidade %s por matricula=%s", ativo ? "ligado" : "desligado", chave, quem);
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("unidade", chave);
        resposta.put("ativo", ativo);
        resposta.put("definidoNaPagina", true);
        return Response.ok(resposta).build();
    }

    // Sugestoes do sistema na tela de configuracao: os aumentos fora da lista monitorada (mesma conta do
    // "emergentes" do mapa) da ultima semana, sem os ja monitorados e sem os que a vigilancia ignorou.
    // Incluir = POST configuracao (igual ao "Monitorar" do mapa). Nada entra sozinho.
    // Rota "vigilancia-epidemiologica/configuracao": so quem configura (RoutePermissionCatalog).
    private static final int DIAS_SUGESTAO = 7;

    private String chaveSugestao(String rotulo) {
        String chave = normalizarBusca(rotulo);
        return chave.length() > 200 ? chave.substring(0, 200) : chave;
    }

    @GET @Path("configuracao/sugestoes")
    @Transactional
    public Response sugestoes() {
        String unidade = unidadeEfetiva("");
        if (unidade.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Unidade de trabalho não identificada. Saia e entre novamente selecionando a unidade no login.")).build();
        }
        LocalDate fim = LocalDate.now();
        Response base = emergentes(fim.minusDays(DIAS_SUGESTAO - 1L).toString(), fim.toString(), unidade, "");
        if (base.getStatus() != 200 || !(base.getEntity() instanceof Map<?, ?> corpo)) return base;
        @SuppressWarnings("unchecked") List<Map<String, Object>> encontrados = (List<Map<String, Object>>) corpo.get("itens");
        @SuppressWarnings("unchecked") List<Object[]> ignoradasRows = em.createNativeQuery(
                "SELECT id, chave, rotulo, ignorado_por, CAST(ignorado_em AS varchar) FROM vigilancia_epidemiologica_sugestao_ignorada WHERE unidade=:u ORDER BY ignorado_em DESC")
                .setParameter("u", unidade).getResultList();
        java.util.Set<String> chavesIgnoradas = new java.util.HashSet<>();
        List<Map<String, Object>> ignoradas = new ArrayList<>();
        for (Object[] r : ignoradasRows) {
            chavesIgnoradas.add(texto(r[1]));
            Map<String, Object> ig = new LinkedHashMap<>();
            ig.put("id", ((Number) r[0]).intValue());
            ig.put("rotulo", texto(r[2]));
            ig.put("ignoradoPor", texto(r[3]));
            ig.put("ignoradoEm", texto(r[4]));
            ignoradas.add(ig);
        }
        List<Map<String, Object>> itens = new ArrayList<>();
        for (Map<String, Object> item : encontrados == null ? List.<Map<String, Object>>of() : encontrados) {
            if (Boolean.TRUE.equals(item.get("monitorado"))) continue;
            String chave = chaveSugestao(texto(item.get("rotulo")));
            if (chavesIgnoradas.contains(chave)) continue;
            Map<String, Object> sugestao = new LinkedHashMap<>(item);
            sugestao.put("chave", chave);
            // Agravo de notificacao compulsoria pesa mais: vem com destaque e na frente.
            List<NotificacaoImediataCatalogo.Agravo> agravos = NotificacaoImediataCatalogo.agravosCitados(chave);
            sugestao.put("notificavel", agravos.isEmpty() ? null : agravos.get(0).nome());
            itens.add(sugestao);
        }
        itens.sort(java.util.Comparator.comparing((Map<String, Object> i) -> i.get("notificavel") == null)
                .thenComparing(i -> !"ALTO".equals(i.get("nivel"))));
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("dias", DIAS_SUGESTAO);
        resposta.put("itens", itens);
        resposta.put("ignoradas", ignoradas);
        resposta.put("aviso", "Aumento estatístico por agrupamento do diagnóstico escrito; não confirma surto. Inclua só o que vale acompanhar.");
        return Response.ok(resposta).build();
    }

    @POST @Path("configuracao/sugestoes/ignorar")
    @Transactional
    public Response ignorarSugestao(Map<String, Object> dto) {
        String unidade = unidadeEfetiva("");
        String rotulo = texto(dto == null ? null : dto.get("rotulo"));
        if (unidade.isBlank() || rotulo.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", "Informe a sugestão a ignorar.")).build();
        }
        var usuario = securityPermissionService.resolve(requestContext);
        String quem = usuario == null ? "" : usuario.matricula(); // do login, nunca do corpo da requisicao
        em.createNativeQuery("""
                INSERT INTO vigilancia_epidemiologica_sugestao_ignorada (unidade, chave, rotulo, ignorado_por)
                VALUES (:u, :c, :r, :p) ON CONFLICT (unidade, chave) DO NOTHING
                """).setParameter("u", unidade).setParameter("c", chaveSugestao(rotulo))
                .setParameter("r", rotulo.length() > 200 ? rotulo.substring(0, 200) : rotulo).setParameter("p", quem).executeUpdate();
        LOG.infof("Vigilancia: sugestao ignorada unidade=%s rotulo=%s matricula=%s", unidade, rotulo, quem);
        return Response.noContent().build();
    }

    @DELETE @Path("configuracao/sugestoes/ignoradas/{id}")
    @Transactional
    public Response desfazerIgnorar(@PathParam("id") int id) {
        String unidade = unidadeEfetiva("");
        int total = em.createNativeQuery("DELETE FROM vigilancia_epidemiologica_sugestao_ignorada WHERE id=:id AND unidade=:u")
                .setParameter("id", id).setParameter("u", unidade).executeUpdate();
        return total == 0 ? Response.status(Response.Status.NOT_FOUND).build() : Response.noContent().build();
    }

    private boolean temPerfil(List<String> perfis) {
        try {
            var usuario = securityPermissionService.resolve(requestContext);
            return usuario != null && usuario.hasAnyPermission(perfis);
        } catch (RuntimeException foraDeRequisicao) {
            return false;
        }
    }

    private Map<String, Object> ocorrenciaEpidemiologica(String unidade, Map<String, Object> regra, Map<String, Object> item, long atual, double media) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("unidade", texto(unidade)); dto.put("tipo", "epidemiologia"); dto.put("gravidade", "ALTO".equals(item.get("nivel")) ? "alta" : "media");
        dto.put("status", "aberta"); dto.put("modulo", "Vigilancia epidemiologica"); dto.put("responsavel", texto(regra.get("responsavel")));
        dto.put("origem", "Automatica"); dto.put("criadoPor", "Sistema"); dto.put("path", "/base2/vigilancia-epidemiologica");
        dto.put("titulo", "Sinal epidemiologico: " + texto(regra.get("nome")));
        dto.put("descricao", "Casos no periodo: " + atual + ". Media historica: " + media + ". Validacao humana obrigatoria.");
        return dto;
    }
    @SuppressWarnings("unchecked") private List<Map<String,Object>> regras(String unidade) {
        List<Object[]> rows=em.createNativeQuery("SELECT id,unidade,nome,termos,ativo,janela_dias,minimo_casos,fator_alerta,responsavel FROM vigilancia_epidemiologica_regra WHERE :u='' OR unidade=:u ORDER BY nome").setParameter("u",texto(unidade)).getResultList(); List<Map<String,Object>> out=new ArrayList<>(); for(Object[] r:rows){Map<String,Object> x=new LinkedHashMap<>(); String[] k={"id","unidade","nome","termos","ativo","janelaDias","minimoCasos","fatorAlerta","responsavel"}; for(int i=0;i<k.length;i++)x.put(k[i],r[i]);out.add(x);}return out;
    }
    /**
     * Agravos/sindromes vigiados no mapa mesmo sem regra cadastrada na unidade
     * (base: notificacao compulsoria e sindromes de surto). Busca por texto:
     * gera sinal para investigacao, nunca diagnostico.
     */
    private static final String[][] CATALOGO_PADRAO = {
        {"Arboviroses (dengue, chikungunya, zika)", "dengue, chikungunya, chicungunha, zika, arbovirose"},
        {"Síndrome gripal / influenza", "sindrome gripal, influenza, gripe"},
        {"SRAG", "srag, sindrome respiratoria aguda grave"},
        {"COVID-19", "covid, sars-cov-2, coronavirus"},
        {"Doença diarreica aguda", "diarreia, diarreica, gastroenterite, gastroenterocolite"},
        {"Doença transmitida por alimento", "intoxicacao alimentar, toxinfeccao alimentar"},
        {"Leptospirose", "leptospirose"},
        {"Hepatites", "hepatite"},
        {"Sarampo", "sarampo"},
        {"Rubéola", "rubeola"},
        {"Varicela", "varicela, catapora"},
        {"Caxumba", "caxumba, parotidite"},
        {"Coqueluche", "coqueluche"},
        {"Meningite", "meningite, meningococ"},
        {"Tuberculose", "tuberculose"},
        {"Conjuntivite", "conjuntivite"},
        {"Escabiose", "escabiose, sarna"},
        {"Doença mão-pé-boca", "mao-pe-boca, mao pe boca"},
        {"Escarlatina", "escarlatina"},
        {"Mpox", "mpox, monkeypox"},
        {"Febre amarela", "febre amarela"},
        {"Malária", "malaria"},
        {"Hantavirose", "hantavirose, hantavirus, hanta virus"},
        {"Sífilis", "sifilis"},
        {"Atendimento antirrábico", "mordedura, antirrabica, antirrabico, agressao por animal"},
    };

    /**
     * Doencas do mapa: as regras ativas da unidade mais o catalogo padrao, sem repetir
     * termo ja coberto por regra da unidade. Os casos continuam filtrados pela unidade.
     */
    private List<Map<String,Object>> regrasMapa(String unidade) {
        List<Map<String,Object>> out = new ArrayList<>(regras(unidade));
        java.util.Set<String> termosUsados = new java.util.HashSet<>();
        for (Map<String,Object> regra : out) {
            for (String termo : normalizarBusca(texto(regra.get("termos"))).split(",")) termosUsados.add(termo.trim());
        }
        for (int i = 0; i < CATALOGO_PADRAO.length; i++) {
            String termos = CATALOGO_PADRAO[i][1];
            boolean coberto = false;
            for (String termo : termos.split(",")) coberto |= termosUsados.contains(termo.trim());
            if (coberto) continue;
            Map<String,Object> regra = new LinkedHashMap<>();
            regra.put("id", "padrao-" + i);
            regra.put("unidade", "");
            regra.put("nome", CATALOGO_PADRAO[i][0]);
            regra.put("termos", termos);
            regra.put("ativo", true);
            out.add(regra);
        }
        return out;
    }
    private void validar(Map<String,Object> d){if(d==null||texto(d.get("nome")).isBlank()||texto(d.get("termos")).isBlank())throw new jakarta.ws.rs.BadRequestException("Nome e termos sao obrigatorios.");}
    private String normalizarBusca(String valor) {
        String semAcento = Normalizer.normalize(texto(valor), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return semAcento.toLowerCase(Locale.ROOT).trim();
    }
    private String padroesBusca(String termos) {
        List<String> padroes = new ArrayList<>();
        for (String termo : termosNormalizados(termos)) padroes.add("% " + termo + " %");
        return String.join("|", padroes);
    }
    /** Termos como aparecem no texto normalizado: sem acento, minusculos, so letras, digitos e um espaco. */
    static List<String> termosNormalizados(String termos) {
        String semAcento = Normalizer.normalize(termos == null ? "" : termos, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        List<String> out = new ArrayList<>();
        for (String parte : semAcento.toLowerCase(Locale.ROOT).split(",")) {
            String normalizado = parte.replaceAll("[^a-z0-9]+", " ").trim();
            if (!normalizado.isBlank() && !out.contains(normalizado)) out.add(normalizado);
        }
        return out;
    }
    /**
     * Regex (PostgreSQL e Java) das mencoes negadas dos termos: "nega febre", "sem sinais de
     * sarampo", "mpox descartado". O que for "nao descartado" ou "descartar" continua contando.
     * Lista de negacao ("nega tosse e febre") nao e reconhecida e tambem continua contando:
     * na duvida o atendimento fica no sinal, porque a CCIH confere; caso escondido ninguem ve.
     */
    static String regexMencaoNegada(String termos) {
        List<String> lista = termosNormalizados(termos);
        if (lista.isEmpty()) return "^$"; // o texto normalizado nunca e vazio: nao remove nada
        lista.sort((a, b) -> b.length() - a.length());
        String t = String.join("|", lista);
        return "(?<! nao)(?<! nao se)(?<! nao foi) (?:"
                + "(?:nega|negam|negou|nego|negando|sem|ausencia de|nao ha|nao apresenta|nao tem|nao possui"
                + "|descartado|descartada|descarta|afastado|afastada|afasta|excluido|excluida|exclui) "
                + "(?:(?:de|da|do|sinais de|sintomas de|relato de|historia de|quadro de|suspeita de|hipotese de) )?(?:" + t + ")"
                + "|(?:" + t + ") (?:descartad[oa]|afastad[oa]|excluid[oa]|negativ[oa])"
                + ")(?= )";
    }
    /** Minimo e fator do sinal; regra cadastrada usa os seus, catalogo padrao usa o minimo geral. */
    private record LimitesRegra(int minimo, double fator, int pesoAlto, boolean cadastrada, int minimoRegiao) {}
    // Regiao com menos casos nao vira circulo em doenca comum; os casos seguem no total e no aviso.
    private static final int MINIMO_REGIAO = 3;
    private LimitesRegra limitesDe(Map<String,Object> regra) {
        boolean cadastrada = regra != null && regra.containsKey("minimoCasos");
        double fator = cadastrada ? decimal(regra.get("fatorAlerta"), 2d) : 2d;
        if (regra != null && DefinicaoCasoEpidemiologico.casoUnicoImporta(texto(regra.get("nome")), texto(regra.get("termos")))) {
            return new LimitesRegra(1, fator, 2, cadastrada, 1);
        }
        if (cadastrada) {
            int minimo = numero(regra.get("minimoCasos"), 3);
            return new LimitesRegra(minimo, fator, minimo * 2, true, Math.min(MINIMO_REGIAO, minimo));
        }
        return new LimitesRegra(MINIMO_INVESTIGACAO + 1, fator, MINIMO_INVESTIGACAO * 2 + 1, false, MINIMO_REGIAO);
    }
    private LimitesRegra limitesDaRegra(String unidade, String termos) {
        if (termos.isBlank()) return limitesDe(null);
        return limitesDe(regrasMapa(unidade).stream()
                .filter(regra -> Boolean.TRUE.equals(regra.get("ativo")) && texto(regra.get("termos")).equals(termos))
                .findFirst().orElse(null));
    }
    private String texto(Object v){return v==null?"":String.valueOf(v).trim();} private int numero(Object v,int p){try{return Math.max(1,Integer.parseInt(texto(v)));}catch(Exception e){return p;}} private double decimal(Object v,double p){try{return Math.max(1d,Double.parseDouble(texto(v)));}catch(Exception e){return p;}} private boolean booleano(Object v,boolean p){return v==null?p:Boolean.parseBoolean(texto(v));}
}
