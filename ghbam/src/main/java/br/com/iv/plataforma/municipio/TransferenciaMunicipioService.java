package br.com.iv.plataforma.municipio;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.jboss.logging.Logger;

import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Transferencia de paciente para unidade de municipio com BANCO PROPRIO (decisao Marcelo 30/12).
 *
 * <p>O BAM de origem nao e' movido: um BAM novo nasce na fila do destino e so entao o de origem e'
 * encerrado como transferido. Os dois bancos nao dividem transacao; por isso as gravacoes da origem
 * ficam prontas (sem commit) antes do commit do destino. Se a origem falhar no commit, repetir o
 * pedido acha o BAM ja criado (bam.controle) e so conclui a origem.
 *
 * <p>O paciente e' o mesmo idpaciente nos dois bancos (cadastro unico). Exame e medicacao pendentes
 * nao viram pedido no destino: seguem escritos na anamnese.
 */
@ApplicationScoped
public class TransferenciaMunicipioService {

    private static final Logger LOG = Logger.getLogger(TransferenciaMunicipioService.class);
    private static final String MATRICULA_TECNICA = "TRANSF-MUNIC";
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    @Inject
    MunicipioRoteamento roteamento;

    /** Recusa com o status HTTP e a mensagem para a tela. */
    public static class Recusa extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        Recusa(int status, String mensagem) {
            super(mensagem);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public record Pedido(String destino, String setor, String anamnese, String forma) {
    }

    /** Municipio da unidade de destino, desde que fique em outro banco. */
    private String municipioDestino(String sigla) {
        if (sigla == null || sigla.isBlank()) {
            throw new Recusa(400, "Escolha a unidade de destino.");
        }
        String cod = roteamento.municipioDaUnidade(sigla);
        if (cod == null) {
            throw new Recusa(404, "Unidade de destino não encontrada.");
        }
        if (!roteamento.ativa() || cod.equals(roteamento.atual())) {
            throw new Recusa(400, "A unidade de destino é deste município: use a transferência comum.");
        }
        return cod;
    }

    /** Setores da unidade de destino (deste ou de outro municipio), com o padrao dela marcado. */
    public List<Map<String, Object>> setores(String sigla) {
        if (sigla == null || sigla.isBlank()) {
            throw new Recusa(400, "Escolha a unidade de destino.");
        }
        String achado = roteamento.ativa() ? roteamento.municipioDaUnidade(sigla) : null;
        String cod = achado == null ? roteamento.atual() : achado;
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = roteamento.dataSource(cod).getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT trim(setor), bool_or(coalesce(triar, false)), "
                        + "upper(trim(setor)) = (SELECT upper(trim(u.setorpadrao)) FROM configurarunidade u "
                        + "WHERE upper(trim(u.sigla)) = upper(?) LIMIT 1) "
                        + "FROM setoresunidade WHERE upper(trim(siglaunidade)) = upper(?) "
                        + "AND coalesce(trim(setor), '') <> '' GROUP BY 1 ORDER BY 1")) {
            ps.setString(1, sigla.trim());
            ps.setString(2, sigla.trim());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(Map.of("setor", rs.getString(1), "triar", rs.getBoolean(2), "padrao", rs.getBoolean(3)));
                }
            }
        } catch (SQLException | IllegalStateException e) {
            throw indisponivel(cod, e);
        }
        return out;
    }

    public Map<String, Object> transferir(int idbam, String unidadeSessao, AuthenticatedUser medico, Pedido p) {
        if (p == null || p.anamnese() == null || p.anamnese().replaceAll("[.\\s]", "").isEmpty()) {
            throw new Recusa(400, "Escreva a anamnese para o médico de destino.");
        }
        if (p.setor() == null || p.setor().isBlank()) {
            throw new Recusa(400, "Escolha o setor de destino.");
        }
        String codDestino = municipioDestino(p.destino());
        String codOrigem = roteamento.atual();
        String nomeOrigem = roteamento.nomeMunicipio(codOrigem);
        String nomeDestino = roteamento.nomeMunicipio(codDestino);
        boolean destinoGravado = false;
        try (Connection origem = roteamento.dataSource(codOrigem).getConnection();
                Connection destino = roteamento.dataSource(codDestino).getConnection()) {
            boolean acOrigem = origem.getAutoCommit();
            boolean acDestino = destino.getAutoCommit();
            origem.setAutoCommit(false);
            destino.setAutoCommit(false);
            try {
                Map<String, Object> bam = linha(origem, "SELECT b.*, p.nome AS paciente_nome, p.pacienteespecial "
                        + "FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
                        + "WHERE b.idbam = ? FOR UPDATE OF b", idbam);
                if (bam == null) {
                    throw new Recusa(404, "BAM não encontrado.");
                }
                String unidadeOrigem = texto(bam.get("unidade"));
                if (!unidadeOrigem.equalsIgnoreCase(texto(unidadeSessao))) {
                    throw new Recusa(403, "Este BAM não é da sua unidade atual.");
                }
                if ("OBITO".equalsIgnoreCase(texto(bam.get("pacienteespecial")))) {
                    throw new Recusa(409, "Paciente com óbito registrado não pode ser transferido.");
                }
                int idpaciente = inteiro(bam.get("paciente_idpaciente"));
                Map<String, Object> tratamento = linha(origem, "SELECT * FROM tratamento WHERE idtratamento = ? FOR UPDATE",
                        bam.get("tratamento_idtratamento"));
                String controle = TransferenciaMunicipioRules.controle(codOrigem, idbam);
                Map<String, Object> existente = linha(destino, "SELECT idbam, unidade FROM bam "
                        + "WHERE paciente_idpaciente = ? AND controle = ?", idpaciente, controle);
                boolean encerrado = tratamento == null || inteiro(tratamento.get("tratado")) != 0;
                if (encerrado && existente == null) {
                    throw new Recusa(409, "Este atendimento já foi encerrado e não pode ser transferido.");
                }
                if (existente != null && !texto(existente.get("unidade")).equalsIgnoreCase(p.destino().trim())) {
                    throw new Recusa(409, "Este paciente já foi transferido para " + existente.get("unidade") + ".");
                }

                LocalDateTime agora = LocalDateTime.now();
                String nomeMedico = texto(medico.nome()).isEmpty() ? medico.matricula() : medico.nome().trim();
                String unidadeDestino = p.destino().trim();
                int novo;
                boolean vaiParaTriagem = false;
                if (existente != null) {
                    novo = inteiro(existente.get("idbam"));
                } else {
                    Map<String, Object> setor = linha(destino, "SELECT trim(setor) AS setor, "
                            + "coalesce(triar, false) AS triar FROM setoresunidade WHERE upper(trim(siglaunidade)) = upper(?) "
                            + "AND upper(trim(setor)) = upper(?) ORDER BY triar DESC LIMIT 1", unidadeDestino, p.setor().trim());
                    if (setor == null) {
                        throw new Recusa(400, "O setor " + p.setor() + " não existe em " + unidadeDestino + ".");
                    }
                    // Mesmo id com outro nome seria outra pessoa: nunca abrir BAM no paciente errado.
                    if (linha(destino, "SELECT idpaciente FROM pacientes WHERE idpaciente = ? "
                            + "AND upper(trim(nome)) = upper(trim(?))", idpaciente, bam.get("paciente_nome")) == null) {
                        throw new Recusa(409, "O cadastro deste paciente não foi localizado no município de destino.");
                    }
                    Object[] criado = criarNoDestino(origem, destino, bam, setor, controle, unidadeDestino,
                            cabecalho(idbam, unidadeOrigem, nomeOrigem, nomeMedico, medico, p, agora),
                            p.anamnese(), nomeMedico, p.forma(), agora);
                    novo = (Integer) criado[0];
                    vaiParaTriagem = (Boolean) criado[1];
                    log(destino, unidadeDestino, agora, "recebeu por transferência de " + unidadeOrigem + " (" + nomeOrigem
                            + ") o(a) paciente " + bam.get("paciente_nome") + ", BAM " + novo + ", BAM de origem " + idbam
                            + autor(nomeMedico, medico));
                }

                if (!encerrado) {
                    encerrarOrigem(origem, bam, unidadeOrigem, unidadeDestino, nomeDestino, novo, p, nomeMedico, medico, agora);
                    log(origem, unidadeOrigem, agora, "transferiu o(a) paciente " + bam.get("paciente_nome") + ", BAM " + idbam
                            + ", para " + unidadeDestino + " (" + nomeDestino + "), BAM de destino " + novo
                            + autor(nomeMedico, medico));
                }
                destino.commit();
                destinoGravado = true;
                origem.commit();

                Map<String, Object> out = new LinkedHashMap<>();
                out.put("idbamOrigem", idbam);
                out.put("idbamDestino", novo);
                out.put("unidade", unidadeDestino);
                out.put("municipio", nomeDestino);
                out.put("triagem", vaiParaTriagem);
                return out;
            } finally {
                desfazer(origem, acOrigem);
                desfazer(destino, acDestino);
            }
        } catch (SQLException | IllegalStateException e) {
            LOG.error("[TRANSF_MUNICIPIO] BAM " + idbam + " de " + codOrigem + " para " + codDestino
                    + " falhou (destino gravado=" + destinoGravado + ")", e);
            throw new Recusa(503, destinoGravado
                    ? "O paciente já entrou na fila de destino, mas o BAM daqui não foi encerrado. Clique em Prosseguir de novo para concluir; não será criado outro BAM."
                    : "Não foi possível gravar no município de destino. Nada foi alterado e o paciente continua na sua fila.");
        }
    }

    /** Copia ficha de entrada e avaliacao (sinais vitais, risco, alergia) e abre o BAM. [idbam, vaiParaTriagem] */
    private Object[] criarNoDestino(Connection origem, Connection destino, Map<String, Object> bam,
            Map<String, Object> setor, String controle, String unidade, String cabecalho, String anamnese,
            String nomeMedico, String forma, LocalDateTime agora) throws SQLException {
        String hora = agora.format(HORA);
        String hoje = agora.toLocalDate().toString();
        boolean triar = Boolean.TRUE.equals(setor.get("triar"));

        Map<String, Object> registro = linha(origem, "SELECT * FROM registro WHERE idregistro = ?", bam.get("registro_idregistro"));
        Map<String, Object> avaliacao = linha(origem, "SELECT * FROM avaliacao WHERE idavaliacao = ?", bam.get("avaliacao_idavaliacao"));
        if (registro == null || avaliacao == null) {
            throw new Recusa(409, "O BAM de origem está sem ficha de entrada ou avaliação.");
        }
        registro.remove("idregistro");
        registro.put("controle", controle);
        registro.put("setor", setor.get("setor"));
        registro.put("atendidopor", "-");
        registro.put("matriculaatendidopor", "");
        registro.put("eletivo", false);
        registro.put("eletivointernado", false);
        registro.put("resultadoexamec19", 0);
        // Pedidos nao vao: os selos de exame/medicacao comecam apagados.
        for (String selo : List.of("resultadolabo", "resultadoexame", "resultadorx", "resultadotomo", "resultadomed",
                "resultadoenfe", "temlabo", "temrx", "temtomo", "temmed", "temenfe")) {
            registro.put(selo, false);
        }
        int idregistro = inserir(destino, "registro", "idregistro", registro);

        int avaliado = TransferenciaMunicipioRules.avaliadoNoDestino(triar, inteiro(avaliacao.get("avaliado")));
        boolean vaiParaTriagem = triar && avaliado == 0;
        avaliacao.remove("idavaliacao");
        avaliacao.put("controle", controle);
        avaliacao.put("unidade", TransferenciaMunicipioRules.limitar(unidade, 20));
        avaliacao.put("avaliado", avaliado);
        avaliacao.put("esperando", 0);
        avaliacao.put("anamnese", TransferenciaMunicipioRules.anamneseDestino(cabecalho, anamnese,
                pendentes(origem, inteiro(bam.get("idbam")))));
        if (vaiParaTriagem) {
            // A fila da triagem so lista avaliacao do dia; ja triado mantem a hora em que os sinais foram medidos.
            avaliacao.put("data", hoje);
            avaliacao.put("hora", hora);
        }
        int idavaliacao = inserir(destino, "avaliacao", "idavaliacao", avaliacao);

        Map<String, Object> tratamento = new LinkedHashMap<>();
        for (String campo : List.of("exames_solicitados", "diagnostico_provisorio", "prescricao_inicial",
                "evolucao_prescricao", "destino", "encaminhamento", "obs_saida", "parecer_especialista",
                "obs_enfermagem", "medicoecrm")) {
            tratamento.put(campo, "");
        }
        tratamento.put("data", hoje);
        tratamento.put("hora", hora);
        tratamento.put("tipo_alta", "-");
        tratamento.put("tratado", 0);
        tratamento.put("controle", controle);
        int idtratamento = inserir(destino, "tratamento", "idtratamento", tratamento);

        Map<String, Object> pront = bam.get("prontuario_idprontuario") == null ? null
                : linha(origem, "SELECT prontuario FROM prontuario WHERE idprontuario = ?", bam.get("prontuario_idprontuario"));
        Map<String, Object> prontuario = new LinkedHashMap<>();
        prontuario.put("prontuario", pront == null || pront.get("prontuario") == null ? "0" : pront.get("prontuario"));
        prontuario.put("controle", controle);
        int idprontuario = inserir(destino, "prontuario", "idprontuario", prontuario);

        Map<String, Object> novo = new LinkedHashMap<>();
        novo.put("controle", controle);
        novo.put("cor", bam.get("cor"));
        novo.put("prioridade", bam.get("prioridade"));
        novo.put("daralta", false);
        novo.put("data", agora.toLocalDate());
        novo.put("hora", hora);
        novo.put("ematendimento", false);
        novo.put("internar", false);
        novo.put("natendente", TransferenciaMunicipioRules.limitar(nomeMedico, 55));
        novo.put("printtriagem", 0);
        novo.put("receita", "");
        novo.put("unidade", unidade);
        novo.put("transferido", true);
        novo.put("transorigem", TransferenciaMunicipioRules.limitar(texto(bam.get("unidade")), 35));
        novo.put("comentariotranferencia", br.com.iv.repository.BamRepository.textoForma(forma));
        novo.put("registro_idregistro", idregistro);
        novo.put("avaliacao_idavaliacao", idavaliacao);
        novo.put("tratamento_idtratamento", idtratamento);
        novo.put("prontuario_idprontuario", idprontuario);
        novo.put("paciente_idpaciente", bam.get("paciente_idpaciente"));
        novo.put("servidor_idservidor", servidorTecnico(destino));
        int idbam = inserir(destino, "bam", "idbam", novo);

        // Sem a escala o BAM nao entra na fila; sem o atendimento o PDF do BAM sai em branco.
        Map<String, Object> escala = new LinkedHashMap<>();
        escala.put("agbam", idbam);
        escala.put("agenda", false);
        escala.put("atendido", false);
        escala.put("chegou", false);
        escala.put("statusevento", false);
        escala.put("iddomedico", 0);
        escala.put("paciente_idpaciente", bam.get("paciente_idpaciente"));
        escala.put("setor", setor.get("setor"));
        escala.put("unidade", TransferenciaMunicipioRules.limitar(unidade, 30));
        escala.put("medico", "");
        escala.put("cadastrou", nomeMedico);
        escala.put("inicioagenda", agora.toLocalDate());
        escala.put("fimagenda", agora.toLocalDate());
        escala.put("modalidade", "PRESENCIAL");
        inserir(destino, "escalapaciente", "idescalapaciente", escala);

        Map<String, Object> atendimento = new LinkedHashMap<>();
        atendimento.put("bam", idbam);
        atendimento.put("idpaciente", bam.get("paciente_idpaciente"));
        atendimento.put("data", agora.toLocalDate().atStartOfDay());
        atendimento.put("hora", hora);
        atendimento.put("nomedomedico", "");
        atendimento.put("receita", "");
        atendimento.put("relato", "");
        inserir(destino, "atendimento", "idatendimento", atendimento);
        return new Object[] { idbam, vaiParaTriagem };
    }

    private void encerrarOrigem(Connection origem, Map<String, Object> bam, String unidadeOrigem, String unidadeDestino,
            String nomeDestino, int novo, Pedido p, String nomeMedico, AuthenticatedUser medico, LocalDateTime agora)
            throws SQLException {
        String resumo = "Transferido para " + unidadeDestino + " (" + nomeDestino + ") em " + agora.format(DATA_HORA)
                + ", BAM de destino " + novo + ", " + forma(p) + ", por " + nomeMedico;
        executar(origem, "UPDATE tratamento SET tratado = 1, tipo_alta = 'transferencia', obs_saida = ?, medicoecrm = ?, "
                + "finalizado_em = COALESCE(finalizado_em, ?) WHERE idtratamento = ?",
                TransferenciaMunicipioRules.limitar(resumo, 650),
                TransferenciaMunicipioRules.limitar(nomeMedico + " " + texto(medico.crm()), 100),
                // Coluna em UTC, como o Hibernate grava nas outras altas; aqui e JDBC puro, sem conversao.
                agora.atZone(java.time.ZoneId.systemDefault()).withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime(),
                bam.get("tratamento_idtratamento"));
        // transferido fica como estava: a marca verdadeira faria a recepcao DAQUI reaproveitar o BAM encerrado.
        executar(origem, "UPDATE bam SET ematendimento = false, comentariotranferencia = ? WHERE idbam = ?",
                TransferenciaMunicipioRules.limitar(resumo, 800), bam.get("idbam"));
        executar(origem, "UPDATE avaliacao SET anamnese = ? WHERE idavaliacao = ?",
                TransferenciaMunicipioRules.limitar(" - por transf. de " + unidadeOrigem + " para " + unidadeDestino + " : "
                        + TransferenciaMunicipioRules.limitar(p.anamnese(), TransferenciaMunicipioRules.LIMITE_TEXTO)
                        + " ( Dr(a) " + nomeMedico + " - " + texto(medico.crm()) + " )", TransferenciaMunicipioRules.LIMITE_ANAMNESE),
                bam.get("avaliacao_idavaliacao"));
    }

    private static String forma(Pedido p) {
        return "ambulancia".equals(p.forma()) ? "ambulância" : "meios próprios";
    }

    private static String cabecalho(int idbam, String unidade, String municipio, String nome, AuthenticatedUser medico,
            Pedido p, LocalDateTime agora) {
        return "TRANSFERIDO DE " + unidade + " (" + municipio + ") - BAM DE ORIGEM " + idbam + " - "
                + agora.format(DATA_HORA) + " - " + forma(p) + "\nMédico(a): " + nome
                + (texto(medico.crm()).isEmpty() ? "" : " - CRM " + texto(medico.crm()));
    }

    private static String autor(String nome, AuthenticatedUser u) {
        return " | usuario=" + nome + " | matricula=" + u.matricula();
    }

    private static List<String> pendentes(Connection c, int idbam) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT trim(coalesce(setor, '')), trim(pedido) FROM pedidomedico2 "
                + "WHERE bam = ? AND efetuado = false AND coalesce(trim(pedido), '') <> '' ORDER BY idpedidomedico")) {
            ps.setInt(1, idbam);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add((rs.getString(1).isEmpty() ? "" : rs.getString(1) + ": ") + rs.getString(2));
                }
            }
        }
        return out;
    }

    /**
     * bam.servidor e' obrigatorio, mas o idservidor nao vale entre bancos e a mesma matricula pode ser outra
     * pessoa no destino. O BAM fica com uma conta tecnica inativa; o medico real vai em nAtendente, anamnese e log.
     */
    private static int servidorTecnico(Connection c) throws SQLException {
        executarConsulta(c, "SELECT pg_advisory_xact_lock(hashtext('" + MATRICULA_TECNICA + "'))");
        Map<String, Object> s = linha(c, "SELECT idservidor FROM servidor WHERE matricula = ?", MATRICULA_TECNICA);
        if (s != null) {
            return inteiro(s.get("idservidor"));
        }
        Map<String, Object> novo = new LinkedHashMap<>();
        novo.put("matricula", MATRICULA_TECNICA);
        novo.put("nome", "TRANSFERENCIA ENTRE MUNICIPIOS");
        novo.put("pwd", "!");
        novo.put("unidade", "");
        novo.put("cargo", "SISTEMA");
        novo.put("ativo", false);
        for (String permissao : List.of("recepcao", "triagem", "administracao", "medico", "danfe", "rx", "laboratorio",
                "farmacia", "faturamento", "remedios", "farmhmsfx", "farmcentral", "medicacao", "enfermagem",
                "tcenfermagem", "assistencia", "criaragenda", "agendarpaciente")) {
            novo.put(permissao, false);
        }
        return inserir(c, "servidor", "idservidor", novo);
    }

    private static void log(Connection c, String unidade, LocalDateTime agora, String evento) throws SQLException {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("data", agora.toLocalDate());
        l.put("hora", agora.format(HORA));
        l.put("unidade", TransferenciaMunicipioRules.limitar(unidade, 20));
        l.put("evento", evento);
        inserir(c, "logs", "idlog", l);
    }

    // ---------------------------------------------------------------- JDBC

    private static int inserir(Connection c, String tabela, String pk, Map<String, Object> campos) throws SQLException {
        String sql = "INSERT INTO " + tabela + " (" + String.join(", ", campos.keySet()) + ") VALUES ("
                + String.join(", ", java.util.Collections.nCopies(campos.size(), "?")) + ") RETURNING " + pk;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            preencher(ps, campos.values().toArray());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static Map<String, Object> linha(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            preencher(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                ResultSetMetaData md = rs.getMetaData();
                Map<String, Object> out = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    out.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), rs.getObject(i));
                }
                return out;
            }
        }
    }

    private static void executar(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            preencher(ps, params);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("Atualizacao da origem nao encontrou a linha esperada");
            }
        }
    }

    private static void executarConsulta(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
        }
    }

    private static void preencher(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    /** Depois do commit nao ha o que desfazer; antes dele, garante que nada fica pela metade. */
    private static void desfazer(Connection c, boolean autoCommit) {
        try {
            c.rollback();
            c.setAutoCommit(autoCommit);
        } catch (SQLException e) {
            LOG.warn("[TRANSF_MUNICIPIO] falha ao devolver a conexao: " + e.getMessage());
        }
    }

    private static Recusa indisponivel(String cod, Exception e) {
        LOG.warn("[TRANSF_MUNICIPIO] municipio " + cod + " indisponivel: " + e.getMessage());
        return new Recusa(503, "O município de destino está indisponível no momento. Tente novamente.");
    }

    private static String texto(Object v) {
        return v == null ? "" : v.toString().trim();
    }

    private static int inteiro(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}
