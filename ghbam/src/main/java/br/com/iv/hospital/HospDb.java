package br.com.iv.hospital;

import br.com.iv.aps.ApsDb;
import br.com.iv.dto.LogDto;
import br.com.iv.security.AuditPacienteResolver;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Banco e log dos servicos hospitalares. Usa o JDBC do {@link ApsDb}: sem entidade JPA, o schema e so o das
 * migrations e a hora fica local, sem o desvio de 3 h. Nome de tabela e de coluna vem sempre do codigo.
 */
@ApplicationScoped
public class HospDb {

    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");

    @Inject
    ApsDb db;

    @Inject
    LogService logService;

    public static Map<String, Object> p(Object... chaveValor) {
        return ApsDb.p(chaveValor);
    }

    public List<Map<String, Object>> lista(String sql, Object... params) {
        return db.list(sql, p(params));
    }

    public Map<String, Object> um(String sql, Object... params) {
        return db.one(sql, p(params));
    }

    public int executar(String sql, Object... params) {
        return db.exec(sql, p(params));
    }

    public long contar(String sql, Object... params) {
        return db.count(sql, p(params));
    }

    public static ApsDb.Json json(Object valor) {
        return new ApsDb.Json(valor);
    }

    private static String marcador(Map.Entry<String, Object> e) {
        return e.getValue() instanceof ApsDb.Json ? "CAST(:" + e.getKey() + " AS jsonb)" : ":" + e.getKey();
    }

    public Long inserir(String tabela, Map<String, Object> campos) {
        String colunas = String.join(", ", campos.keySet());
        String valores = campos.entrySet().stream().map(HospDb::marcador).collect(Collectors.joining(", "));
        return db.insert("INSERT INTO " + tabela + " (" + colunas + ") VALUES (" + valores + ") RETURNING id", campos);
    }

    public void alterar(String tabela, long id, Map<String, Object> campos) {
        String sets = campos.entrySet().stream().map(e -> e.getKey() + " = " + marcador(e)).collect(Collectors.joining(", "));
        Map<String, Object> params = new LinkedHashMap<>(campos);
        params.put("id_", id);
        if (db.exec("UPDATE " + tabela + " SET " + sets + " WHERE id = :id_", params) != 1) {
            throw HospErro.naoEncontrado("Registro não encontrado.");
        }
    }

    /** Le e trava a linha ate o fim da transacao; registro de outra unidade e tratado como inexistente. */
    public Map<String, Object> travar(String tabela, long id, Ator ator) {
        Map<String, Object> r = um("SELECT * FROM " + tabela + " WHERE id = :id AND unidade = :un FOR UPDATE", "id", id, "un", ator.unidade());
        if (r == null) throw HospErro.naoEncontrado("Registro não encontrado nesta unidade.");
        return r;
    }

    /** Paciente do BAM, somente se o atendimento for da unidade da sessao. */
    public Map<String, Object> paciente(int bam, Ator ator) {
        Map<String, Object> r = um("SELECT b.idbam AS bam, p.idpaciente, p.nome AS paciente, p.nascimento, p.sexo, p.mae, p.cns, "
                + "p.prontuario, p.sangue FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
                + "WHERE b.idbam = :bam AND upper(trim(b.unidade)) = upper(:un)", "bam", bam, "un", ator.unidade());
        if (r == null) throw HospErro.naoEncontrado("BAM " + bam + " não encontrado nesta unidade.");
        return r;
    }

    /** Campos do paciente comuns a todas as tabelas dos servicos. */
    public Map<String, Object> camposPaciente(Entrada e, Ator ator) {
        Map<String, Object> pac = paciente(e.inteiroExigido("bam", "Número do BAM", 1, Integer.MAX_VALUE), ator);
        return p("unidade", ator.unidade(), "bam", pac.get("bam"), "idpaciente", pac.get("idpaciente"), "paciente", pac.get("paciente"));
    }

    /** Log do que aconteceu sem dizer quem foi: "usuario=" ja preenchido impede o LogService de anexar o da sessao. */
    public void logProtegido(String unidade, String modulo, String texto) {
        gravarLog(unidade, modulo + ": " + texto + " | usuario=identidade protegida", null);
    }

    /** Log legivel ("quem fez o que"), na mesma transacao da acao. */
    public void log(Ator ator, String modulo, String texto, Object bam) {
        gravarLog(ator.unidade(), modulo + ": " + texto + " - " + ator.assinatura(), bam);
    }

    private void gravarLog(String unidade, String evento, Object bam) {
        LogDto dto = new LogDto();
        dto.setData(LocalDate.now());
        dto.setHora(LocalTime.now().format(HORA));
        dto.setEvento(evento);
        dto.setUnidade(unidade.length() > 20 ? unidade.substring(0, 20) : unidade);
        if (bam != null) {
            dto.setPacienteTipo(AuditPacienteResolver.TIPO_BAM);
            dto.setPacienteValor(String.valueOf(bam));
        }
        logService.salvarLog(dto);
    }

    public static int inteiro(Object v) {
        return v == null ? 0 : ((Number) v).intValue();
    }

    public static long longo(Object v) {
        return v == null ? 0 : ((Number) v).longValue();
    }

    public static String texto(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static boolean sim(Object v) {
        return Boolean.TRUE.equals(v);
    }
}
