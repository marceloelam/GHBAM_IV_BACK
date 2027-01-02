package br.com.iv.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.service.BalancoHidricoDia;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("historicoPaciente")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class HistoricoPacienteController {

    @Inject
    EntityManager entityManager;

    @GET
    @Path("/buscar/{nome}/unidade/{unidade}")
    public Response buscarPorNome(@PathParam("nome") String nome, @PathParam("unidade") String unidade) {
        List<Map<String, Object>> pacientes = buscarPacientes(nome, unidade);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pacientes", pacientes);
        if (pacientes.isEmpty()) {
            response.put("historico", null);
            response.put("message", "Nenhum paciente localizado.");
            return Response.ok(response).build();
        }

        Number idpaciente = (Number) pacientes.get(0).get("idpaciente");
        response.put("historico", montarHistorico(idpaciente.intValue(), unidade));
        return Response.ok(response).build();
    }

    @GET
    @Path("/idpaciente/{idpaciente}/unidade/{unidade}")
    public Response buscarPorId(@PathParam("idpaciente") int idpaciente, @PathParam("unidade") String unidade) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pacientes", buscarPacientesPorId(idpaciente, unidade));
        response.put("historico", montarHistorico(idpaciente, unidade));
        return Response.ok(response).build();
    }

    @GET
    @Path("/bam/{bam}/unidade/{unidade}")
    public Response buscarPorBam(@PathParam("bam") int bam, @PathParam("unidade") String unidade) {
        String sql = """
                SELECT p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns,
                       MAX(b.idbam) AS ultimo_bam, MAX(CAST(b.data AS date)) AS ultima_data
                FROM pacientes p
                JOIN bam b ON b.paciente_idpaciente = p.idpaciente
                WHERE b.idbam = :bam
                GROUP BY p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns
                LIMIT 1
                """;
        // O BAM pode ter nascido em outro municipio (banco proprio): procura em todos no historico completo.
        List<Map<String, Object>> pacientes = deTodosMunicipios(unidade, 1, () -> rows(
                entityManager.createNativeQuery(sql).setParameter("bam", bam),
                "idpaciente", "nome", "idade", "prontuario", "mae", "cns", "ultimoBam", "ultimaData"));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pacientes", pacientes);
        if (pacientes.isEmpty()) {
            response.put("historico", null);
            response.put("message", "Nenhum paciente localizado para o BAM informado.");
            return Response.ok(response).build();
        }
        Number idpaciente = (Number) pacientes.get(0).get("idpaciente");
        response.put("historico", montarHistorico(idpaciente.intValue(), unidade));
        return Response.ok(response).build();
    }

    @GET
    @Path("/prontuario/{prontuario}/unidade/{unidade}")
    public Response buscarPorProntuario(@PathParam("prontuario") String prontuario, @PathParam("unidade") String unidade) {
        String sql = """
                SELECT p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns,
                       MAX(b.idbam) AS ultimo_bam, MAX(CAST(b.data AS date)) AS ultima_data
                FROM pacientes p
                LEFT JOIN bam b ON b.paciente_idpaciente = p.idpaciente
                WHERE TRIM(UPPER(p.prontuario)) = TRIM(UPPER(:prontuario))
                GROUP BY p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns
                ORDER BY ultimo_bam DESC
                LIMIT 1
                """;
        List<Map<String, Object>> pacientes = rows(
                entityManager.createNativeQuery(sql).setParameter("prontuario", prontuario),
                "idpaciente", "nome", "idade", "prontuario", "mae", "cns", "ultimoBam", "ultimaData");

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pacientes", pacientes);
        if (pacientes.isEmpty()) {
            response.put("historico", null);
            response.put("message", "Nenhum paciente localizado para o prontuário informado.");
            return Response.ok(response).build();
        }
        Number idpaciente = (Number) pacientes.get(0).get("idpaciente");
        response.put("historico", montarHistorico(idpaciente.intValue(), unidade));
        return Response.ok(response).build();
    }

    @Inject
    br.com.iv.service.CirurgiaHistoricoService cirurgiaHistorico;

    @Inject
    br.com.iv.hospital.HospHistoricoService servicosHospitalares;

    @Inject
    br.com.iv.service.ObitoPacienteService obitoPaciente;

    @Inject
    br.com.iv.plataforma.municipio.MunicipioRoteamento municipios;

    @Inject
    br.com.iv.plataforma.municipio.PacienteEntreMunicipios pacienteEntreMunicipios;

    @Inject
    jakarta.enterprise.inject.Instance<org.eclipse.microprofile.jwt.JsonWebToken> jwt;

    private static final org.jboss.logging.Logger LOG =
            org.jboss.logging.Logger.getLogger(HistoricoPacienteController.class);

    /**
     * Historico do paciente: o deste municipio e, no historico completo (todas as unidades), o mesmo
     * paciente nos outros municipios (banco por prefeitura) - continuidade do cuidado, como ja era
     * entre unidades. Somente leitura; cada evento/BAM de fora leva "municipio" e "municipioCodigo".
     */
    private Map<String, Object> montarHistorico(int idpaciente, String unidade) {
        Map<String, Object> historico = montarHistoricoLocal(idpaciente, unidade);
        if (municipios == null || !municipios.ativa() || !isTodas(unidade)) {
            return historico;
        }
        try {
            juntarOutrosMunicipios(historico, unidade);
        } catch (RuntimeException e) {
            // Outro municipio fora do ar nunca derruba o historico local.
            LOG.warn("[HISTORICO_MUNICIPIO] falha ao juntar historico de outros municipios: " + e.getMessage());
        }
        return historico;
    }

    @SuppressWarnings("unchecked")
    private void juntarOutrosMunicipios(Map<String, Object> historico, String unidade) {
        Map<String, Object> paciente = (Map<String, Object>) historico.get("paciente");
        if (paciente == null || paciente.isEmpty()) {
            return;
        }
        List<Map<String, Object>> origens = new ArrayList<>();
        for (var v : pacienteEntreMunicipios.localizar(paciente.get("idpaciente"),
                paciente.get("nome"), paciente.get("prontuario"), paciente.get("cpf"), paciente.get("cns"))) {
            Map<String, Object>[] la = new Map[1];
            municipios.executarEmNovaThread(v.codibge(), () -> la[0] = montarHistoricoLocal(v.idpaciente(), unidade));
            if (la[0] == null) {
                continue;
            }
            List<Map<String, Object>> bamsLa = (List<Map<String, Object>>) la[0].get("bams");
            List<Map<String, Object>> eventosLa = (List<Map<String, Object>>) la[0].get("eventos");
            for (Map<String, Object> b : bamsLa) {
                b.put("municipio", v.municipio());
                b.put("municipioCodigo", v.codibge());
            }
            for (Map<String, Object> e : eventosLa) {
                e.put("municipio", v.municipio());
                e.put("municipioCodigo", v.codibge());
            }
            ((List<Map<String, Object>>) historico.get("bams")).addAll(bamsLa);
            ((List<Map<String, Object>>) historico.get("eventos")).addAll(eventosLa);
            Map<String, Object> resumo = (Map<String, Object>) historico.get("resumo");
            Map<String, Object> resumoLa = (Map<String, Object>) la[0].get("resumo");
            for (String k : List.of("totalBams", "totalAtendimentos", "totalPedidos", "totalPrescricoes",
                    "totalInternacoes", "totalCirurgias", "totalPlanoCuidadosGhbam")) {
                if (resumo.get(k) instanceof Number a && resumoLa.get(k) instanceof Number b) {
                    resumo.put(k, a.longValue() + b.longValue());
                }
            }
            if (resumo.get("obito") == null && resumoLa.get("obito") != null) {
                resumo.put("obito", resumoLa.get("obito"));
            }
            Map<String, Object> origem = new LinkedHashMap<>();
            origem.put("municipio", v.municipio());
            origem.put("municipioCodigo", v.codibge());
            origem.put("totalBams", bamsLa.size());
            origens.add(origem);
            LOG.info("[HISTORICO_MUNICIPIO] matricula=" + matriculaSessao() + " municipio_sessao=" + municipios.atual()
                    + " leu historico do municipio=" + v.codibge() + " paciente(local)=" + paciente.get("idpaciente"));
        }
        if (!origens.isEmpty()) {
            historico.put("outrosMunicipios", origens);
        }
    }

    /**
     * BAMs do mesmo paciente nos OUTROS municipios (cadastro unico), so para consulta: a reimpressao
     * mostra a lista e abre o historico; reimprimir continua sendo da prefeitura de origem.
     */
    @GET
    @Path("/outrosmunicipios/idpaciente/{idpaciente}/bams")
    public Response bamsEmOutrosMunicipios(@PathParam("idpaciente") int idpaciente) {
        List<Map<String, Object>> saida = new ArrayList<>();
        if (municipios == null || !municipios.ativa()) {
            return Response.ok(saida).build();
        }
        Map<String, Object> paciente = buscarPaciente(idpaciente);
        if (paciente == null || paciente.isEmpty()) {
            return Response.ok(saida).build();
        }
        for (var v : pacienteEntreMunicipios.localizar(paciente.get("idpaciente"), paciente.get("nome"),
                paciente.get("prontuario"), paciente.get("cpf"), paciente.get("cns"))) {
            List<Map<String, Object>>[] la = new List[1];
            try {
                municipios.executarEmNovaThread(v.codibge(), () -> la[0] = rows(entityManager.createNativeQuery("""
                        SELECT idbam, CAST(data AS date), hora, unidade, cor
                        FROM bam WHERE paciente_idpaciente = :id
                        ORDER BY idbam DESC LIMIT 50
                        """).setParameter("id", v.idpaciente()), "idbam", "data", "hora", "unidade", "cor"));
            } catch (RuntimeException e) {
                LOG.warn("[HISTORICO_MUNICIPIO] BAMs do municipio " + v.codibge() + " indisponiveis: " + e.getMessage());
                continue;
            }
            if (la[0] == null) {
                continue;
            }
            for (Map<String, Object> b : la[0]) {
                b.put("municipio", v.municipio());
                b.put("municipioCodigo", v.codibge());
                b.put("outroMunicipio", true);
                saida.add(b);
            }
            LOG.info("[HISTORICO_MUNICIPIO] matricula=" + matriculaSessao() + " municipio_sessao=" + municipios.atual()
                    + " listou BAMs do municipio=" + v.codibge() + " paciente(local)=" + idpaciente);
        }
        return Response.ok(saida).build();
    }

    private String matriculaSessao() {
        try {
            org.eclipse.microprofile.jwt.JsonWebToken t = br.com.iv.plataforma.municipio.MunicipioRoteamento.tokenDaRequisicao();
            Object m = t == null ? null : t.getClaim("matricula");
            return m == null ? "" : m.toString().replace("\"", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    private Map<String, Object> montarHistoricoLocal(int idpaciente, String unidade) {
        Map<String, Object> historico = new LinkedHashMap<>();
        List<Map<String, Object>> bams = listarBams(idpaciente, unidade);
        Map<String, Object> paciente = buscarPaciente(idpaciente);
        Map<String, Object> ultimoBam = bams.isEmpty() ? new LinkedHashMap<>() : bams.get(0);
        List<Map<String, Object>> eventos = new ArrayList<>();

        for (Map<String, Object> bam : bams) {
            int idbam = ((Number) bam.get("idbam")).intValue();
            eventos.addAll(listarAtendimentos(idbam));
            eventos.addAll(listarPrescricoes(idbam));
            eventos.addAll(listarPrescricoesEstruturadas(idbam));
            eventos.addAll(listarPedidos(idbam));
            eventos.addAll(listarResultadosLaboratorio(idbam));
            eventos.addAll(listarEvolucoesMedicas(idbam));
            eventos.addAll(listarEvolucoesEnfermagem(idbam));
            eventos.addAll(listarAnamneseInternacao(idbam));
            eventos.addAll(listarPareceresRespondidos(idbam));
            eventos.addAll(listarInternacoes(idbam));
            eventos.addAll(listarNir(idbam));
            eventos.addAll(listarResumoAlta(idbam));
            eventos.addAll(listarAnotacoesEnfermagem(idbam));
            eventos.addAll(listarSaeEnfermagem(idbam));
        }

        eventos.addAll(listarBalancoHidrico(bams.stream().map(b -> ((Number) b.get("idbam")).intValue()).toList()));

        // Partograma, hemoterapia, hemodialise, quimioterapia, regulacao externa e coleta do laboratorio.
        eventos.addAll(servicosHospitalares.eventos(bams.stream().map(b -> ((Number) b.get("idbam")).intValue()).toList()));

        // Cirurgia e fila cirurgica sao vinculadas ao paciente, nao ao BAM: entram
        // fora do laco. Sem isto o paciente podia ter sido operado, ou ter tido a
        // cirurgia cancelada com motivo registrado, e o historico completo nao
        // mostrava nada disso.
        eventos.addAll(listarCirurgias(idpaciente));
        eventos.addAll(cirurgiaHistorico.eventos(idpaciente,
                bams.stream().map(b -> ((Number) b.get("idbam")).intValue()).toList()));
        eventos.addAll(listarListaEsperaCirurgica(idpaciente));
        eventos.addAll(listarDemandasAssistenciaisCirurgicas(idpaciente));
        eventos.addAll(listarPlanoCuidadosGhbam(idpaciente));

        // Obito pode ser registrado em varios pontos (resumo de alta, sumario de
        // obito, saida do NIR, internacao). Sem este evento o historico completo
        // nao informava que o paciente faleceu.
        List<Map<String, Object>> obitos = new ArrayList<>();
        for (Map<String, Object> bam : bams) {
            obitos.addAll(listarObitos(((Number) bam.get("idbam")).intValue()));
        }
        eventos.addAll(obitos);

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("totalBams", bams.size());
        resumo.put("totalAtendimentos", contarTipo(eventos, "ATENDIMENTO"));
        resumo.put("totalPedidos", contarTipos(eventos, List.of("PEDIDO", "RESULTADO_LAB")));
        resumo.put("totalPrescricoes", contarTipos(eventos, List.of("PRESCRICAO", "PRESCRICAO_ESTRUTURADA")));
        resumo.put("totalInternacoes", contarTipos(eventos, List.of("INTERNACAO", "NIR", "RESUMO_ALTA")));
        resumo.put("totalCirurgias", contarTipos(eventos, List.of("CIRURGIA", "LISTA_ESPERA_CIRURGICA")));
        resumo.put("totalPlanoCuidadosGhbam", contarTipo(eventos, "PLANO_GHBAM"));
        Map<String, Object> obito = obitoPrincipal(obitos);
        // Os BAMs acima podem ser so os da unidade: o obito registrado em outra unidade (ou so no
        // cadastro) tambem precisa aparecer no prontuario.
        Map<String, Object> obitoGeral = obitoPaciente.registrado(idpaciente);
        resumo.put("obito", obito != null ? obito : obitoGeral);
        resumo.put("obitoDivergente", obitoGeral != null && Boolean.TRUE.equals(obitoGeral.get("divergente")));

        historico.put("paciente", paciente);
        historico.put("ultimoBam", ultimoBam);
        historico.put("bams", bams);
        historico.put("eventos", eventos);
        historico.put("resumo", resumo);
        return historico;
    }

    /**
     * Eventos do plano GHBAM vinculados diretamente ao paciente e ao BAM.
     * A tabela de auditoria do catalogo identifica o item, mas o plano possui
     * os dados assistenciais necessarios para a linha do tempo do paciente.
     */
    private List<Map<String, Object>> listarPlanoCuidadosGhbam(int idpaciente) {
        String sql = """
                SELECT p.uuid::text AS evento_id, p.bam, p.incluido_em AS ocorrido_em,
                       p.incluido_por AS profissional, p.unidade,
                       'PLANO_GHBAM' AS tipo_evento,
                       'Plano GHBAM incluído' AS titulo,
                       CONCAT('Cuidado ', p.item_codigo, ' v', p.item_versao, ': ', p.item_titulo,
                              CASE WHEN NULLIF(TRIM(p.observacao), '') IS NULL THEN '' ELSE ' | Observação: ' || p.observacao END) AS detalhe,
                       p.status AS situacao
                FROM classificacao_ghbam_plano_item p
                WHERE p.idpaciente = :idpaciente

                UNION ALL

                SELECT e.id::text AS evento_id, e.bam, e.executado_em AS ocorrido_em,
                       e.executado_por AS profissional, p.unidade,
                       'PLANO_GHBAM' AS tipo_evento,
                       CASE WHEN e.situacao = 'REALIZADO' THEN 'Cuidado GHBAM realizado'
                            ELSE 'Cuidado GHBAM não realizado' END AS titulo,
                       CONCAT(p.item_codigo, ' — ', p.item_titulo,
                              ' | Situação: ', e.situacao,
                              CASE WHEN NULLIF(TRIM(e.observacao), '') IS NULL THEN '' ELSE ' | Observação: ' || e.observacao END) AS detalhe,
                       e.situacao AS situacao
                FROM classificacao_ghbam_plano_execucao e
                JOIN classificacao_ghbam_plano_item p ON p.uuid = e.plano_item_uuid
                WHERE p.idpaciente = :idpaciente

                UNION ALL

                SELECT (p.uuid || '-avaliacao')::text AS evento_id, p.bam, p.avaliado_em AS ocorrido_em,
                       p.avaliado_por AS profissional, p.unidade,
                       'PLANO_GHBAM' AS tipo_evento,
                       'Resultado GHBAM avaliado' AS titulo,
                       CONCAT(p.item_codigo, ' — ', p.item_titulo,
                              ' | Avaliação: ', p.avaliacao,
                              CASE WHEN NULLIF(TRIM(p.avaliacao_observacao), '') IS NULL THEN '' ELSE ' | Observação: ' || p.avaliacao_observacao END) AS detalhe,
                       p.avaliacao AS situacao
                FROM classificacao_ghbam_plano_item p
                WHERE p.idpaciente = :idpaciente AND p.avaliado_em IS NOT NULL

                UNION ALL

                SELECT (p.uuid || '-encerramento')::text AS evento_id, p.bam, p.encerrado_em AS ocorrido_em,
                       p.encerrado_por AS profissional, p.unidade,
                       'PLANO_GHBAM' AS tipo_evento,
                       'Cuidado GHBAM encerrado' AS titulo,
                       CONCAT(p.item_codigo, ' — ', p.item_titulo,
                              CASE WHEN NULLIF(TRIM(p.motivo_encerramento), '') IS NULL THEN '' ELSE ' | Motivo: ' || p.motivo_encerramento END) AS detalhe,
                       p.status AS situacao
                FROM classificacao_ghbam_plano_item p
                WHERE p.idpaciente = :idpaciente AND p.encerrado_em IS NOT NULL

                ORDER BY ocorrido_em DESC
                """;
        try {
            List<Object[]> registros = entityManager.createNativeQuery(sql)
                    .setParameter("idpaciente", idpaciente)
                    .getResultList();
            List<Map<String, Object>> eventos = new ArrayList<>();
            for (Object[] registro : registros) {
                Map<String, Object> evento = new LinkedHashMap<>();
                evento.put("tipo", registro[5]);
                evento.put("titulo", registro[6]);
                evento.put("id", registro[0]);
                evento.put("bam", registro[1]);
                evento.put("data", registro[2]);
                evento.put("hora", null);
                evento.put("profissional", registro[3]);
                evento.put("local", registro[4]);
                evento.put("conteudo", "<p>" + registro[7] + "</p>");
                evento.put("status", registro[8]);
                eventos.add(evento);
            }
            return eventos;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private List<Map<String, Object>> buscarPacientes(String nome, String unidade) {
        String sql = """
                SELECT p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns, MAX(b.idbam) AS ultimo_bam,
                       MAX(CAST(b.data AS date)) AS ultima_data
                FROM pacientes p
                JOIN bam b ON b.paciente_idpaciente = p.idpaciente
                WHERE UPPER(p.nome) LIKE UPPER(:nome)
                GROUP BY p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns
                ORDER BY ultimo_bam DESC
                LIMIT 12
                """;
        // Cadastro unico: o paciente pode ter BAM so em outro municipio; no historico completo procura em todos.
        return deTodosMunicipios(unidade, 12, () -> rows(
                // Palavras em ordem com qualquer coisa entre elas: "MOACIR DUARTE" acha
                // "MOACIR DA SILVA DUARTE". Antes tirava os espacos e exigia o nome colado.
                entityManager.createNativeQuery(sql).setParameter("nome",
                        String.join("%", (nome == null ? "" : nome.trim().replace("%", "").replace("_", "")).split("\\s+")) + "%"),
                "idpaciente", "nome", "idade", "prontuario", "mae", "cns", "ultimoBam", "ultimaData"));
    }

    /**
     * Separacao por municipio ligada e historico de todas as unidades: roda a busca em cada banco e
     * junta por idpaciente (cadastro unico), ficando com o BAM mais recente. Caso contrario, so a local.
     */
    private List<Map<String, Object>> deTodosMunicipios(String unidade, int limite,
            java.util.function.Supplier<List<Map<String, Object>>> consulta) {
        if (municipios == null || !municipios.ativa() || !isTodas(unidade)) {
            return consulta.get();
        }
        Map<Object, Map<String, Object>> porPaciente = new LinkedHashMap<>();
        for (Map<String, Object> p : municipios.juntarDeTodos(consulta)) {
            Object id = p.get("idpaciente") instanceof Number n ? n.longValue() : p.get("idpaciente");
            Map<String, Object> atual = porPaciente.get(id);
            if (atual == null || numero(p.get("ultimoBam")) > numero(atual.get("ultimoBam"))) {
                porPaciente.put(id, p);
            }
        }
        List<Map<String, Object>> saida = new ArrayList<>(porPaciente.values());
        saida.sort((a, b) -> Long.compare(numero(b.get("ultimoBam")), numero(a.get("ultimoBam"))));
        return saida.size() > limite ? new ArrayList<>(saida.subList(0, limite)) : saida;
    }

    private static long numero(Object v) {
        return v instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    private List<Map<String, Object>> buscarPacientesPorId(int idpaciente, String unidade) {
        String sql = """
                SELECT p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns, MAX(b.idbam) AS ultimo_bam,
                       MAX(CAST(b.data AS date)) AS ultima_data
                FROM pacientes p
                LEFT JOIN bam b ON b.paciente_idpaciente = p.idpaciente
                WHERE p.idpaciente = :idpaciente 
                GROUP BY p.idpaciente, p.nome, p.idade, p.prontuario, p.mae, p.cns
                """;
        Query query = entityManager.createNativeQuery(sql)
                .setParameter("idpaciente", idpaciente);
                
        return rows(query, "idpaciente", "nome", "idade", "prontuario", "mae", "cns", "ultimoBam", "ultimaData");
    }

    private Map<String, Object> buscarPaciente(int idpaciente) {
        String sql = """
                SELECT idpaciente, nome, idade, prontuario, mae, pai, nascimento, cns, cpf, telefone,
                       endereco, numero, bairro, municipio, estado, pacienteespecial, sexo
                FROM pacientes WHERE idpaciente = :idpaciente
                """;
        // sexo: usado pelos escores de risco do Prontuario Completo (Framingham/CKD-EPI dependem dele).
        List<Map<String, Object>> pacientes = rows(entityManager.createNativeQuery(sql).setParameter("idpaciente", idpaciente),
                "idpaciente", "nome", "idade", "prontuario", "mae", "pai", "nascimento", "cns", "cpf", "telefone",
                "endereco", "numero", "bairro", "municipio", "estado", "pacienteespecial", "sexo");
        return pacientes.isEmpty() ? new LinkedHashMap<>() : pacientes.get(0);
    }

    private List<Map<String, Object>> listarBams(int idpaciente, String unidade) {
        boolean filtrarUnidade = !isTodas(unidade);
        String sql = """
                SELECT b.idbam, b.data, b.hora, b.unidade, b.cor, b.internar, b.ematendimento, b.transferido,
                       r.setor, r.especialidade, r.tipochegada, r.tipoocorrencia, r.queixaprincipal, r.obsentrada,
                       r.temlabo, r.temrx, r.temtomo, r.temmed, r.temenfe,
                       a.risco, a.anamnese, a.comentario, a.hpp, a.pasist, a.padiast, a.fc, a.fr, a.spo, a.tax, a.peso, a.glasgow, a.niveldor,
                       t.diagnostico_provisorio, t.exames_solicitados, t.prescricao_inicial, t.destino, t.encaminhamento,
                       t.tipo_alta, t.tratado, t.obs_saida, t.medicoecrm
                FROM bam b
                JOIN registro r ON r.idregistro = b.registro_idregistro
                JOIN avaliacao a ON a.idavaliacao = b.avaliacao_idavaliacao
                JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                WHERE b.paciente_idpaciente = :idpaciente
                """ + (filtrarUnidade ? " AND b.unidade = :unidade " : "") + """
                ORDER BY b.idbam DESC
                """;
        Query query = entityManager.createNativeQuery(sql)
                .setParameter("idpaciente", idpaciente);
        if (filtrarUnidade) {
            query.setParameter("unidade", unidade);
        }
        return rows(query,
                "idbam", "data", "hora", "unidade", "cor", "internar", "ematendimento", "transferido",
                "setor", "especialidade", "tipochegada", "tipoocorrencia", "queixaPrincipal", "obsentrada",
                "temlabo", "temrx", "temtomo", "temmed", "temenfe",
                "risco", "anamnese", "comentario", "hpp", "pasist", "padiast", "fc", "fr", "spo", "tax", "peso", "glasgow", "niveldor",
                "diagnosticoProvisorio", "examesSolicitados", "prescricaoInicial", "destino", "encaminhamento",
                "tipoAlta", "tratado", "obsSaida", "medicoecrm");
    }

    private List<Map<String, Object>> listarAtendimentos(int bam) {
        String sql = "SELECT idatendimento, data, hora, nomedomedico, NULL AS local, relato, receita FROM atendimento WHERE bam = :bam ORDER BY data DESC, hora DESC";
        return eventos(sql, bam, "ATENDIMENTO", "Atendimento medico", "idatendimento", "data", "hora", "nomedomedico", null, "relato", "receita");
    }

    private List<Map<String, Object>> listarPrescricoes(int bam) {
        String sql = "SELECT idprescricao, data, hora, medicoq, localsolicitante, prescricao, medicacao, feito, inativo FROM prescricao WHERE bam = :bam ORDER BY data DESC, hora DESC";
        return eventos(sql, bam, "PRESCRICAO", "Prescricao/medicamentos", "idprescricao", "data", "hora", "medicoq", "localsolicitante", "prescricao", "medicacao", "feito", "inativo");
    }

    private List<Map<String, Object>> listarPrescricoesEstruturadas(int bam) {
        String sql = """
                SELECT iditem, criado_em, NULL AS hora, prescrito_por, unidade, medicamento, dose, via,
                       frequencia, duracao, observacao, status, motivo_suspensao
                FROM prescricao_item_estruturado
                WHERE idbam = :bam
                ORDER BY criado_em DESC, iditem DESC
                """;
        return eventos(sql, bam, "PRESCRICAO_ESTRUTURADA", "Prescricao estruturada", "iditem", "criado_em", "hora", "prescrito_por", "unidade", "medicamento", "dose", "via", "frequencia", "duracao", "observacao", "status", "motivo_suspensao");
    }

    private List<Map<String, Object>> listarPedidos(int bam) {
        String sql = "SELECT idpedidomedico, dt, hr, medico, local, pedido, obs, crm AS crm_solicitante, obs2 AS resposta_execucao, executado_por, to_char(executado_em, 'DD/MM/YYYY HH24:MI') AS executado_em, liberouexame, efetuado, coletar, confirmado, internado, emergencia FROM pedidomedico2 WHERE bam = :bam ORDER BY dt DESC, hr DESC";
        return eventos(sql, bam, "PEDIDO", "Pedido de exame/medicacao", "idpedidomedico", "dt", "hr", "medico", "local", "pedido", "obs", "crm_solicitante", "resposta_execucao", "executado_por", "executado_em", "liberouexame", "efetuado", "coletar", "confirmado", "internado", "emergencia");
    }

    private List<Map<String, Object>> listarResultadosLaboratorio(int bam) {
        String sql = "SELECT idpedidoresultado, dt, hr, medico, local, descricao, grupopedidos, arquivo FROM pedidoresultadolaboratorio WHERE bam = :bam ORDER BY dt DESC, hr DESC";
        return eventos(sql, bam, "RESULTADO_LAB", "Resultado de laboratorio", "idpedidoresultado", "dt", "hr", "medico", "local", "descricao", "grupopedidos", "arquivo");
    }

    private List<Map<String, Object>> listarEvolucoesMedicas(int bam) {
        String sql = "SELECT idevolucao, data, horaev, medico, local, relato, pedido, pedidodomed, inativo FROM evolucaopaciente WHERE nbam = :bam ORDER BY data DESC, horaev DESC";
        return eventos(sql, bam, "EVOLUCAO_MEDICA", "Evolucao medica", "idevolucao", "data", "horaev", "medico", "local", "relato", "pedido", "pedidodomed", "inativo");
    }

    private List<Map<String, Object>> listarEvolucoesEnfermagem(int bam) {
        String sql = """
                SELECT idevolucao, data, hora, enfermeiro, local, relato, pedido, pedidodomed,
                       CASE
                           WHEN UPPER(TRIM(COALESCE(quem, ''))) IN ('', 'ENFERMEIRO', 'TECNICO', 'TÉCNICO', 'TEC')
                                OR quem IS NULL
                           THEN 'EVOLUCAO_ENFERMAGEM'
                           ELSE 'EVOLUCAO_MULTIDISCIPLINAR'
                       END AS tipo_evento
                FROM evolucaopacienteenf
                WHERE nbam = :bam
                ORDER BY data DESC, hora DESC
                """;

        try {
            List<Map<String, Object>> registros = rows(entityManager.createNativeQuery(sql).setParameter("bam", bam),
                    "idevolucao", "data", "hora", "enfermeiro", "local", "relato", "pedido", "pedidodomed", "tipoEvento");
            List<Map<String, Object>> eventos = new ArrayList<>();

            for (Map<String, Object> registro : registros) {
                String tipo = String.valueOf(registro.get("tipoEvento"));
                Map<String, Object> evento = new LinkedHashMap<>();
                evento.put("tipo", tipo);
                evento.put("titulo", "EVOLUCAO_MULTIDISCIPLINAR".equals(tipo)
                        ? "Evolucao multidisciplinar"
                        : "Evolucao de enfermagem");
                evento.put("id", registro.get("idevolucao"));
                evento.put("bam", bam);
                evento.put("data", registro.get("data"));
                evento.put("hora", registro.get("hora"));
                evento.put("profissional", registro.get("enfermeiro"));
                evento.put("local", registro.get("local"));
                evento.put("conteudo", montarConteudo(registro,
                        new String[] { "idevolucao", "data", "hora", "enfermeiro", "local", "relato", "pedido", "pedidodomed" }, 5));
                evento.put("status", "Ativa");
                eventos.add(evento);
            }
            return eventos;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private List<Map<String, Object>> listarAnamneseInternacao(int bam) {
        String sql = "SELECT idanamneseinternacao, data, NULL AS hora, medico, NULL AS local, frente, verso, crm FROM anamneseinternacao WHERE nbam = :bam ORDER BY idanamneseinternacao DESC";
        return eventos(sql, bam, "ANAMNESE_INTERNACAO", "Anamnese de internacao", "idanamneseinternacao", "data", "hora", "medico", "local", "frente", "verso", "crm");
    }

    List<Map<String, Object>> listarPareceresRespondidos(int bam) {
        String sql = """
                SELECT idparecerespecialista, dataresp, NULL AS hora, medicorecebedor,
                       unidade AS local, desc1 AS solicitacao, desc2 AS resposta,
                       crmrecebedor AS crm_especialista, medicorequisitante AS solicitante,
                       crm AS crm_solicitante, especialidadeorigem AS especialidade_origem,
                       especialidadedestino AS especialidade_destino, prontuario, data AS data_solicitacao
                FROM parecerespecialista
                WHERE nbam = :bam AND NULLIF(TRIM(desc2), '') IS NOT NULL
                ORDER BY dataresp DESC NULLS LAST, idparecerespecialista DESC
                """;
        return eventos(sql, bam, "PARECER_ESPECIALISTA", "Resposta do especialista",
                "idparecerespecialista", "dataresp", "hora", "medicorecebedor", "local",
                "solicitacao", "resposta", "crm_especialista", "solicitante", "crm_solicitante",
                "especialidade_origem", "especialidade_destino", "prontuario", "data_solicitacao");
    }

    private List<Map<String, Object>> listarInternacoes(int bam) {
        String sql = "SELECT idninternado, datainternacao, NULL AS hora, medicoqueinternou, local, obs, cid, datasaida, motivodaalta, medicodeualta FROM internacao WHERE bam = CAST(:bam AS text) ORDER BY datainternacao DESC";
        return eventos(sql, bam, "INTERNACAO", "Internacao", "idninternado", "datainternacao", "hora", "medicoqueinternou", "local", "obs", "cid", "datasaida", "motivodaalta", "medicodeualta");
    }

    private List<Map<String, Object>> listarNir(int bam) {
        String sql = """
                SELECT n.idninternado, n.diainternacao, NULL AS hora, n.quemalocou,
                       COALESCE(s.setor, n.tipo) AS local, n.diagnostico, n.leitoocupado, n.alta, n.motivosaida, n.pendencia
                FROM novointernado n
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam = :bam
                ORDER BY n.diainternacao DESC
                """;
        return eventos(sql, bam, "NIR", "NIR/leito", "idninternado", "diainternacao", "hora", "quemalocou", "local", "diagnostico", "leitoocupado", "alta", "motivosaida", "pendencia");
    }

    private List<Map<String, Object>> listarResumoAlta(int bam) {
        String sql = "SELECT idresumoalta, dataalta, horaobito, nome, NULL AS local, relato, diagfinal, cid2 FROM resumodealta WHERE bam = CAST(:bam AS text) ORDER BY idresumoalta DESC";
        return eventos(sql, bam, "RESUMO_ALTA", "Resumo de alta", "idresumoalta", "dataalta", "horaobito", "nome", "local", "relato", "diagfinal", "cid2");
    }

    // Fonte mais confiavel primeiro: o sumario de obito e o resumo de alta trazem a data
    // declarada do obito; o desfecho do atendimento e a menos precisa.
    private static final List<String> PRIORIDADE_OBITO = List.of(
            "Sumario de obito", "Obito (resumo de alta)", "Obito (saida do leito/NIR)",
            "Obito (internacao)", "Obito (desfecho do atendimento)");

    static Map<String, Object> obitoPrincipal(List<Map<String, Object>> obitos) {
        if (obitos == null || obitos.isEmpty()) return null;
        for (String titulo : PRIORIDADE_OBITO) {
            for (Map<String, Object> obito : obitos) {
                if (titulo.equals(obito.get("titulo")) && obito.get("data") != null) return obito;
            }
        }
        return obitos.get(0);
    }

    private List<Map<String, Object>> listarObitos(int bam) {
        List<Map<String, Object>> obitos = new ArrayList<>();
        obitos.addAll(eventos("""
                SELECT idresumoalta, COALESCE(dataobito, dataalta), horaobito, NULL AS profissional, NULL AS local, diagfinal, cid2
                FROM resumodealta
                WHERE bam = CAST(:bam AS text) AND obito = true AND COALESCE(status, 'ATIVO') <> 'CANCELADO'
                """, bam, "OBITO", "Obito (resumo de alta)",
                "idresumoalta", "dataobito", "horaobito", "profissional", "local", "diagfinal", "cid2"));
        // b.data/b.hora sao a ABERTURA do BAM, nao o obito: o paciente que deu entrada
        // dia 29 e faleceu dia 02 aparecia como obito em 29. tratamento nao guarda a
        // data do desfecho, entao a data vem de quem a registrou (resumo, NIR, internacao);
        // sem nenhuma, fica sem data em vez de mostrar uma data errada.
        obitos.addAll(eventos("""
                SELECT b.idbam,
                       COALESCE(
                         (SELECT r.dataobito FROM resumodealta r WHERE r.bam = CAST(b.idbam AS text) AND r.obito = true AND r.dataobito IS NOT NULL AND COALESCE(r.status, 'ATIVO') <> 'CANCELADO' ORDER BY r.idresumoalta DESC LIMIT 1),
                         (SELECT n.datadaacao FROM novointernado n WHERE n.nbam = b.idbam AND n.motivosaida ILIKE '%bito%' AND n.datadaacao IS NOT NULL ORDER BY n.idninternado DESC LIMIT 1),
                         (SELECT i.datasaida FROM internacao i WHERE i.bam = CAST(b.idbam AS text) AND i.motivodaalta ILIKE '%bito%' AND i.datasaida IS NOT NULL ORDER BY i.idninternado DESC LIMIT 1)
                       ) AS data,
                       (SELECT r.horaobito FROM resumodealta r WHERE r.bam = CAST(b.idbam AS text) AND r.obito = true AND r.dataobito IS NOT NULL AND COALESCE(r.status, 'ATIVO') <> 'CANCELADO' ORDER BY r.idresumoalta DESC LIMIT 1) AS hora,
                       t.medicoecrm, b.unidade, t.tipo_alta, t.obs_saida
                FROM bam b JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento
                WHERE b.idbam = :bam AND t.tipo_alta ILIKE '%bito%'
                """, bam, "OBITO", "Obito (desfecho do atendimento)",
                "idbam", "data", "hora", "medicoecrm", "unidade", "tipo_alta", "obs_saida"));
        obitos.addAll(eventos("""
                SELECT idninternado, datasaida, NULL AS hora, medicodeualta, local, motivodaalta, cid
                FROM internacao
                WHERE bam = CAST(:bam AS text) AND motivodaalta ILIKE '%bito%'
                """, bam, "OBITO", "Obito (internacao)",
                "idninternado", "datasaida", "hora", "medicodeualta", "local", "motivodaalta", "cid"));
        obitos.addAll(eventos("""
                SELECT n.idninternado, n.datadaacao AS data, NULL AS hora, n.quemdeualta, COALESCE(s.setor, n.tipo) AS local, n.motivosaida
                FROM novointernado n
                LEFT JOIN setorcenso s ON s.idsetorcenso = n.setor_idsetorcenso
                WHERE n.nbam = :bam AND n.motivosaida ILIKE '%bito%'
                """, bam, "OBITO", "Obito (saida do leito/NIR)",
                "idninternado", "data", "hora", "quemdeualta", "local", "motivosaida"));
        // Tabela mais recente (V186): fica por ultimo para nao afetar as demais consultas.
        obitos.addAll(eventos("""
                SELECT id, dataobito, horaobito, medicoassistente, setor, causabasica, causaterminal, numerodo
                FROM sumarioobito
                WHERE bam = CAST(:bam AS text) AND COALESCE(status, 'ATIVO') <> 'CANCELADO'
                """, bam, "OBITO", "Sumario de obito",
                "id", "dataobito", "horaobito", "medicoassistente", "setor", "causabasica", "causaterminal", "numerodo"));
        return obitos;
    }

    private List<Map<String, Object>> listarAnotacoesEnfermagem(int bam) {
        String sql = """
                SELECT id, criado_em, NULL AS hora, criado_por, unidade, anotacao, status
                FROM anotacao_enfermagem
                WHERE idbam = :bam
                ORDER BY criado_em DESC, id DESC
                """;
        return eventos(sql, bam, "ANOTACAO_ENFERMAGEM", "Anotacao de enfermagem", "id", "criado_em", "hora", "criado_por", "unidade", "anotacao", "status");
    }

    /** SAE: um evento por dia e tipo, sempre a versao mais recente (a retificacao substitui a anterior). */
    private List<Map<String, Object>> listarSaeEnfermagem(int bam) {
        List<Map<String, Object>> eventos = new ArrayList<>();
        try {
            List<br.com.iv.entity.SaeEnfermagem> saes = entityManager.createQuery(
                    "from SaeEnfermagem s where s.idbam = :bam order by s.data desc, s.versao desc, s.id desc",
                    br.com.iv.entity.SaeEnfermagem.class).setParameter("bam", bam).getResultList();
            if (saes.isEmpty()) return eventos;
            List<br.com.iv.cdss.entity.RegistroBeiraLeito> execucoes = entityManager.createQuery(
                    "from RegistroBeiraLeito r where r.idbam = :bam and r.tipo = 'CUIDADO' order by r.id",
                    br.com.iv.cdss.entity.RegistroBeiraLeito.class).setParameter("bam", bam).getResultList();
            java.util.Set<String> vistos = new java.util.HashSet<>();
            for (br.com.iv.entity.SaeEnfermagem s : saes) {
                if (!vistos.add(s.getData() + "|" + s.getTipoSae())) continue;
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("tipo", "SAE_ENFERMAGEM");
                event.put("titulo", br.com.iv.service.SaeHistorico.titulo(s));
                event.put("id", s.getId());
                event.put("bam", bam);
                event.put("data", String.valueOf(s.getData()));
                event.put("hora", s.getCriadoEm() == null ? null
                        : s.getCriadoEm().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
                event.put("profissional", s.getCriadoPor());
                event.put("local", s.getUnidade());
                event.put("conteudo", br.com.iv.service.SaeHistorico.conteudo(s, execucoes));
                event.put("status", br.com.iv.service.SaeHistorico.status(s));
                eventos.add(event);
            }
            return eventos;
        } catch (RuntimeException e) {
            LOG.warn("[HISTORICO_SAE] SAE indisponivel no historico do BAM: " + e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * Balanco hidrico: um evento por folha (08h as 07h59), com totais e acumulado desde o inicio do BAM.
     * Tres consultas para todos os BAMs do paciente, em vez de uma por BAM.
     */
    List<Map<String, Object>> listarBalancoHidrico(List<Integer> bams) {
        List<Map<String, Object>> eventos = new ArrayList<>();
        if (bams.isEmpty()) return eventos;
        try {
            List<String> chaves = bams.stream().map(String::valueOf).toList();
            Map<String, List<BalancoHidricoDia.Lancamento>> entradas = lancamentosBalanco("BalancoHidricoEntrada", chaves);
            Map<String, List<BalancoHidricoDia.Lancamento>> saidas = lancamentosBalanco("BalancoHidricoSaida", chaves);
            if (entradas.isEmpty() && saidas.isEmpty()) return eventos;

            Map<String, String> fechadas = new LinkedHashMap<>();
            for (Object[] p : entityManager.createQuery(
                    "select p.bam, p.data, p.profissional from BalancoHidricoPlantao p where p.bam in :bams"
                            + " and (p.statusFechamento is null or p.statusFechamento not in ('DESBLOQUEADO', 'CANCELADO'))"
                            + " order by p.criadoEm", Object[].class)
                    .setParameter("bams", chaves).getResultList()) {
                fechadas.put(p[0] + "|" + p[1], p[2] == null ? "" : String.valueOf(p[2]));
            }

            for (int bam : bams) {
                String chave = String.valueOf(bam);
                double acumulado = 0;
                for (var dia : BalancoHidricoDia.somarPorDia(entradas.getOrDefault(chave, List.of()),
                        saidas.getOrDefault(chave, List.of())).entrySet()) {
                    double[] t = dia.getValue();
                    acumulado += t[0] - t[1];
                    String fechadaPor = fechadas.get(chave + "|" + dia.getKey());
                    Map<String, Object> event = new LinkedHashMap<>();
                    event.put("tipo", "BALANCO_HIDRICO");
                    event.put("titulo", "Balanço hídrico do dia");
                    event.put("id", chave + "-" + dia.getKey());
                    event.put("bam", bam);
                    event.put("data", dia.getKey().toString());
                    event.put("hora", null);
                    event.put("profissional", fechadaPor == null || fechadaPor.isBlank() ? null : fechadaPor);
                    event.put("local", "Das 08h às 07h do dia seguinte");
                    event.put("conteudo", "<p><strong>Saldo do dia:</strong> " + ml(t[0] - t[1], true)
                            + "&nbsp;&nbsp;<strong>Acumulado:</strong> " + ml(acumulado, true) + "</p><p>&bull; Entradas: " + ml(t[0], false)
                            + "&nbsp;&nbsp;&bull; Saídas: " + ml(t[1], false) + "&nbsp;&nbsp;&bull; Diurese: " + ml(t[2], false) + "</p>");
                    event.put("status", fechadaPor == null ? "Folha aberta, valores parciais" : "Folha fechada");
                    eventos.add(event);
                }
            }
            return eventos;
        } catch (RuntimeException e) {
            LOG.warn("[HISTORICO_BALANCO] balanco hidrico indisponivel no historico: " + e.getMessage());
            return new ArrayList<>();
        }
    }

    private Map<String, List<BalancoHidricoDia.Lancamento>> lancamentosBalanco(String entidade, List<String> bams) {
        Map<String, List<BalancoHidricoDia.Lancamento>> porBam = new LinkedHashMap<>();
        for (Object[] l : entityManager.createQuery(
                "select l.bam, l.dataRegistro, l.hora, l.tipo, l.volumeMl from " + entidade + " l where l.bam in :bams", Object[].class)
                .setParameter("bams", bams).getResultList()) {
            porBam.computeIfAbsent(String.valueOf(l[0]), k -> new ArrayList<>()).add(new BalancoHidricoDia.Lancamento(
                    (String) l[1], (String) l[2], (String) l[3], l[4] == null ? 0 : ((Number) l[4]).doubleValue()));
        }
        return porBam;
    }

    private static String ml(double valor, boolean sinal) {
        var formato = java.text.NumberFormat.getInstance(java.util.Locale.forLanguageTag("pt-BR"));
        formato.setMaximumFractionDigits(1);
        return (sinal && valor > 0 ? "+" : "") + formato.format(valor) + " mL";
    }

    /**
     * Cirurgias do paciente.
     *
     * O motivo do cancelamento e da suspensao vive em observacao, que o modulo
     * cirurgico concatena ao cancelar: por isso a coluna entra no conteudo do
     * evento em vez de ficar so no log.
     */
    private List<Map<String, Object>> listarCirurgias(int idpaciente) {
        String sql = "SELECT idcirurgia, data_prevista, NULL AS hora, nomecirurgiao, unidade, numero, status, "
                + "especialidade, carater, cid, diagnostico, observacao FROM cirurgia_agendamento "
                + "WHERE idpaciente = :idpaciente ORDER BY data_prevista DESC";
        return eventosDoPaciente(sql, idpaciente, "CIRURGIA", "Cirurgia",
                "idcirurgia", "data_prevista", "hora", "nomecirurgiao", "unidade",
                "numero", "status", "especialidade", "carater", "cid", "diagnostico", "observacao");
    }

    private List<Map<String, Object>> listarDemandasAssistenciaisCirurgicas(int idpaciente) {
        String sql = "SELECT idevidencia, data_registro, NULL AS hora, responsavel, unidade, modulo, status, tipo, referencia, descricao "
                + "FROM evidencia_assistencial WHERE idpaciente = :idpaciente AND origemmodulo = 'CENTRO_CIRURGICO' "
                + "ORDER BY data_registro DESC";
        return eventosDoPaciente(sql, idpaciente, "APOIO_CIRURGICO", "Apoio cirúrgico",
                "idevidencia", "data_registro", "hora", "responsavel", "unidade",
                "modulo", "status", "tipo", "referencia", "descricao");
    }

    /**
     * Passagens do paciente pela fila cirurgica, com o motivo do cancelamento.
     *
     * Cancelar um item agendado exclui a cirurgia do mapa, entao sem este bloco o
     * cancelamento e o motivo desapareceriam do historico junto com ela.
     */
    private List<Map<String, Object>> listarListaEsperaCirurgica(int idpaciente) {
        String sql = "SELECT idespera, data_inclusao, NULL AS hora, usuario_criador, unidade, status, "
                + "procedimento_descricao, procedimento_codigo, especialidade, prioridade, "
                + "justificativa_prioridade, data_prevista, observacao FROM cirurgia_lista_espera "
                + "WHERE idpaciente = :idpaciente ORDER BY data_inclusao DESC";
        return eventosDoPaciente(sql, idpaciente, "LISTA_ESPERA_CIRURGICA", "Lista de espera cirúrgica",
                "idespera", "data_inclusao", "hora", "usuario_criador", "unidade", "status",
                "procedimento_descricao", "procedimento_codigo", "especialidade", "prioridade",
                "justificativa_prioridade", "data_prevista", "observacao");
    }

    /**
     * Mesma montagem de evento do helper por BAM, chaveada por paciente.
     *
     * O campo bam sai nulo de proposito: o evento existe mesmo sem atendimento
     * aberto, e forcar um BAM ali daria a entender um vinculo que nao existe. Os
     * nomes em fields acompanham a ordem das colunas do SELECT, que e como rows()
     * casa valor e chave.
     */
    private List<Map<String, Object>> eventosDoPaciente(String sql, int idpaciente, String tipo, String titulo,
            String... fields) {
        try {
            Query query = entityManager.createNativeQuery(sql).setParameter("idpaciente", idpaciente);
            List<Map<String, Object>> base = rows(query, fields);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> row : base) {
                if (!"data_prevista".equals(fields[1]) && row.get("data_prevista") != null) {
                    String d = String.valueOf(horaLocal(row.get("data_prevista")));
                    row.put("data_prevista", d.length() < 16 ? d
                            : d.substring(8, 10) + "/" + d.substring(5, 7) + "/" + d.substring(0, 4) + " " + d.substring(11, 16));
                }
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("tipo", tipo);
                event.put("titulo", titulo);
                event.put("id", row.get(fields[0]));
                event.put("bam", null);
                event.put("data", horaLocal(row.get(fields[1])));
                event.put("hora", row.get(fields[2]));
                event.put("profissional", row.get(fields[3]));
                event.put("local", row.get(fields[4]));
                event.put("conteudo", montarConteudo(row, fields, 5));
                event.put("status", montarStatus(row));
                result.add(event);
            }
            return result;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** O JPA grava estas datas em UTC (jdbc.timezone); o SQL nativo as devolve cruas, 3 horas adiantadas. */
    private static Object horaLocal(Object valor) {
        try {
            return java.time.LocalDateTime.parse(String.valueOf(valor).replace(' ', 'T'))
                    .atZone(java.time.ZoneOffset.UTC)
                    .withZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime().toString();
        } catch (Exception e) {
            return valor;
        }
    }

    private List<Map<String, Object>> eventos(String sql, int bam, String tipo, String titulo, String... fields) {
        try {
            List<Map<String, Object>> base = rows(entityManager.createNativeQuery(sql).setParameter("bam", bam), fields);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> row : base) {
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("tipo", tipo);
                event.put("titulo", titulo);
                event.put("id", row.get(fields[0]));
                event.put("bam", bam);
                event.put("data", row.get(fields.length > 1 ? fields[1] : fields[0]));
                event.put("hora", row.get(fields.length > 2 ? fields[2] : fields[0]));
                event.put("profissional", row.get(fields.length > 3 ? fields[3] : fields[0]));
                event.put("local", fields.length > 4 && fields[4] != null ? row.get(fields[4]) : null);
                event.put("conteudo", montarConteudo(row, fields, 5));
                event.put("status", montarStatus(row));
                result.add(event);
            }
            return result;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static final List<String> CAMPOS_SITUACAO = List.of("feito", "inativo", "efetuado", "coletar", "confirmado", "internado", "emergencia", "alta");

    // Campos Sim/Nao vao numa linha so ("• Efetuado: Sim  • Coletado: Sim ..."); um por linha ocupava meia tela.
    private String montarConteudo(Map<String, Object> row, String[] fields, int start) {
        StringBuilder builder = new StringBuilder();
        List<String> situacao = new ArrayList<>();
        for (int i = start; i < fields.length; i++) {
            String field = fields[i];
            if (field == null) continue;
            Object value = row.get(field);
            if (value == null || String.valueOf(value).isBlank()) continue;
            if (CAMPOS_SITUACAO.contains(field)) {
                situacao.add("&bull; " + label(field) + ": " + value);
                continue;
            }
            builder.append("<p><strong>").append(label(field)).append(":</strong> ").append(value).append("</p>");
        }
        if (!situacao.isEmpty()) builder.append("<p class=\"hpc-situacao-linha\">").append(String.join("&nbsp;&nbsp;", situacao)).append("</p>");
        return builder.length() == 0 ? "<p>Sem detalhe registrado.</p>" : builder.toString();
    }

    private String montarStatus(Map<String, Object> row) {
        List<String> status = new ArrayList<>();
        for (String key : CAMPOS_SITUACAO) {
            if (row.containsKey(key)) status.add(label(key) + ": " + row.get(key));
        }
        return String.join(" | ", status);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rows(Query query, String... keys) {
        List<Object[]> records = query.getResultList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : records) {
            Object[] values = keys.length == 1 ? new Object[] { item } : (Object[]) item;
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < keys.length; i++) {
                row.put(keys[i], i < values.length ? normalizarValor(values[i]) : null);
            }
            result.add(row);
        }
        return result;
    }

    private Object normalizarValor(Object value) {
        if (value == null) return null;
        if (value instanceof Number || value instanceof Boolean) return value;
        // Colunas timestamp sem fuso guardam a hora local. Com jdbc.timezone=UTC o valor chega deslocado
        // para o fuso da JVM (3 h a menos, e o dia anterior de madrugada); devolve a hora gravada.
        if (value instanceof java.sql.Timestamp t) {
            return t.toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDateTime().toString();
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.atZone(java.time.ZoneId.systemDefault()).withZoneSameInstant(java.time.ZoneOffset.UTC)
                    .toLocalDateTime().toString();
        }
        return String.valueOf(value);
    }

    private long contarTipo(List<Map<String, Object>> eventos, String tipo) {
        return eventos.stream().filter(item -> tipo.equals(item.get("tipo"))).count();
    }

    private long contarTipos(List<Map<String, Object>> eventos, List<String> tipos) {
        return eventos.stream().filter(item -> tipos.contains(String.valueOf(item.get("tipo")))).count();
    }

    private boolean isTodas(String unidade) {
        return unidade == null || unidade.isBlank() || "TODAS".equalsIgnoreCase(unidade) || "TODOS".equalsIgnoreCase(unidade);
    }

    private String label(String field) {
        return switch (field) {
            case "relato" -> "Relato";
            case "receita" -> "Receita";
            case "prescricao" -> "Prescricao";
            case "medicacao" -> "Medicacao";
            case "medicamento" -> "Medicamento";
            case "dose" -> "Dose";
            case "via" -> "Via";
            case "frequencia" -> "Frequencia";
            case "duracao" -> "Duracao";
            case "status" -> "Status";
            case "numero" -> "Número";
            case "especialidade" -> "Especialidade";
            case "carater" -> "Caráter";
            case "diagnostico" -> "Diagnóstico";
            case "observacao" -> "Observação";
            case "modulo" -> "Setor";
            case "tipo" -> "Tipo";
            case "referencia" -> "Cirurgia";
            case "descricao" -> "Descrição";
            case "procedimento_descricao" -> "Procedimento";
            case "procedimento_codigo" -> "Código SIGTAP";
            case "prioridade" -> "Prioridade";
            case "data_prevista" -> "Data prevista";
            case "justificativa_prioridade" -> "Justificativa da prioridade";
            case "motivo_suspensao" -> "Motivo da suspensao";
            case "solicitacao" -> "Solicitacao";
            case "resposta" -> "Resposta do especialista";
            case "crm_especialista" -> "CRM do especialista";
            case "solicitante" -> "Medico solicitante";
            case "crm_solicitante" -> "CRM do solicitante";
            case "especialidade_origem" -> "Especialidade de origem";
            case "especialidade_destino" -> "Especialidade de destino";
            case "prontuario" -> "Prontuario";
            case "data_solicitacao" -> "Data da solicitacao";
            case "pedido" -> "Pedido";
            case "obs" -> "Observacao";
            case "resposta_execucao" -> "Resposta de quem realizou";
            case "executado_por" -> "Realizado por";
            case "executado_em" -> "Realizado em";
            case "liberouexame" -> "Liberou exame";
            case "efetuado" -> "Efetuado";
            case "coletar" -> "Coletar";
            case "confirmado" -> "Confirmado";
            case "internado" -> "Internado";
            case "emergencia" -> "Emergencia";
            case "grupopedidos" -> "Grupo de pedidos";
            case "arquivo" -> "Arquivo";
            case "cid", "cid2" -> "CID";
            case "datasaida" -> "Data de saida";
            case "motivodaalta" -> "Motivo da alta";
            case "medicodeualta" -> "Medico da alta";
            case "leitoocupado" -> "Leito";
            case "pendencia" -> "Pendencia";
            case "diagfinal" -> "Diagnostico final";
            case "tipo_alta" -> "Tipo de alta";
            case "obs_saida" -> "Observacao da saida";
            case "motivosaida" -> "Motivo da saida";
            case "causabasica" -> "Causa basica";
            case "causaterminal" -> "Causa terminal";
            case "numerodo" -> "Numero da DO";
            default -> field;
        };
    }
}
