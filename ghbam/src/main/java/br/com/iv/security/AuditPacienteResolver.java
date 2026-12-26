package br.com.iv.security;

import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

// Traduz a referencia extraida do path auditado (BAM, id do paciente ou prontuario)
// em "NOME (prontuario X)". Roda na thread assincrona do log, nunca na requisicao;
// tem transacao propria para que uma falha aqui nao contamine a gravacao do log.
@ApplicationScoped
public class AuditPacienteResolver {

    public static final String TIPO_BAM = "bam";
    public static final String TIPO_ID_PACIENTE = "idpaciente";
    public static final String TIPO_PRONTUARIO = "prontuario";
    /** Id da tabela registro (ficha de entrada do BAM). */
    public static final String TIPO_ID_REGISTRO = "idregistro";
    /** Id da tabela avaliacao (triagem do BAM). */
    public static final String TIPO_ID_AVALIACAO = "idavaliacao";

    @Inject
    EntityManager em;

    /** Valor = "Entidade#id" (ver AuditRegistroPaciente): o numero da rota era do registro, nao do paciente. */
    public static final String TIPO_REGISTRO = "registro";

    /**
     * Busca o registro pela chave e devolve {tipo, valor} do paciente/BAM dele, ou null.
     * Usado antes do recurso executar (para DELETE, depois nao ha mais o que buscar) e no log assincrono.
     */
    @Transactional
    public String[] referenciaDoRegistro(Class<?> entidade, String id) {
        try {
            if (AuditRegistroPaciente.buscaPorUuid(entidade, id)) {
                var cb = em.getCriteriaBuilder();
                jakarta.persistence.criteria.CriteriaQuery<Object> q = cb.createQuery(Object.class);
                jakarta.persistence.criteria.Root<?> r = q.from(entidade);
                q.select(r).where(cb.equal(r.get("uuid"), id));
                java.util.List<Object> achados = em.createQuery(q).setMaxResults(1).getResultList();
                return achados.isEmpty() ? null : AuditRespostaPaciente.extrair(achados.get(0));
            }
            Class<?> tipoId = em.getMetamodel().entity(entidade).getIdType().getJavaType();
            Object chave = (tipoId == Integer.class || tipoId == int.class) ? Integer.valueOf(id)
                    : (tipoId == Long.class || tipoId == long.class) ? Long.valueOf(id)
                    : id;
            Object registro = em.find(entidade, chave);
            return registro == null ? null : AuditRespostaPaciente.extrair(registro);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final long VALIDADE_ULTIMO_BAM_MS = 60_000;
    private final java.util.concurrent.ConcurrentHashMap<String, long[]> cacheUltimoBam = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * true se o BAM e o mais recente do paciente (ou se nao der para saber: na duvida, registra).
     * A tela de atendimento le o historico de todos os BAMs antigos ao abrir; so a leitura do ultimo BAM
     * vira linha no log. Resultado em cache por 1 minuto, porque o ultimo BAM so muda quando nasce um novo.
     */
    @Transactional
    public boolean ehUltimoBam(String valor) {
        long agora = System.currentTimeMillis();
        long[] guardado = cacheUltimoBam.get(valor);
        if (guardado != null && agora - guardado[0] < VALIDADE_ULTIMO_BAM_MS) return guardado[1] == 1;
        boolean ultimo;
        try {
            @SuppressWarnings("unchecked")
            List<Object> linhas = em.createNativeQuery(
                    "SELECT CASE WHEN b.idbam = (SELECT MAX(b2.idbam) FROM bam b2 WHERE b2.paciente_idpaciente = b.paciente_idpaciente) "
                            + "THEN 1 ELSE 0 END FROM bam b WHERE b.idbam = :v")
                    .setParameter("v", Integer.valueOf(valor)).setMaxResults(1).getResultList();
            ultimo = linhas.isEmpty() || ((Number) linhas.get(0)).intValue() == 1;
        } catch (RuntimeException e) {
            return true;
        }
        if (cacheUltimoBam.size() > 5000) cacheUltimoBam.clear();
        cacheUltimoBam.put(valor, new long[] { agora, ultimo ? 1 : 0 });
        return ultimo;
    }

    @Transactional
    public String descrever(String tipo, String valor) {
        if (TIPO_REGISTRO.equals(tipo)) {
            AuditRegistroPaciente.Alvo alvo = AuditRegistroPaciente.deTexto(valor);
            String[] ref = alvo == null ? null : referenciaDoRegistro(alvo.entidade(), alvo.id());
            if (ref == null) return " | paciente=nao localizado (" + valor + ")";
            return descrever(ref[0], ref[1]);
        }
        String rotulo = tipo + "=" + valor;
        Object[] linha = buscar(tipo, valor);
        if (linha == null) {
            return " | paciente=nao localizado (" + rotulo + ")";
        }
        String nome = linha[0] == null ? "" : String.valueOf(linha[0]).trim();
        String prontuario = linha[1] == null ? "" : String.valueOf(linha[1]).trim();
        // Data do BAM (dd/MM/yyyy): o log diz "leu o BAM N do dia X" sem ninguem precisar abrir o BAM.
        String dataBam = "";
        if (TIPO_BAM.equals(tipo) && linha.length > 2 && linha[2] != null) {
            String d = String.valueOf(linha[2]);
            if (d.matches("\\d{4}-\\d{2}-\\d{2}.*")) dataBam = " | bamdata=" + d.substring(8, 10) + "/" + d.substring(5, 7) + "/" + d.substring(0, 4);
        }
        return " | paciente=" + nome + " (prontuario " + prontuario + ", " + rotulo + ")" + dataBam;
    }

    private Object[] buscar(String tipo, String valor) {
        String sql;
        Object parametro;
        if (TIPO_BAM.equals(tipo)) {
            sql = "SELECT p.nome, p.prontuario, b.data FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente WHERE b.idbam = :v";
            parametro = Integer.valueOf(valor);
        } else if (TIPO_ID_PACIENTE.equals(tipo)) {
            sql = "SELECT p.nome, p.prontuario FROM pacientes p WHERE p.idpaciente = :v";
            parametro = Integer.valueOf(valor);
        } else if (TIPO_ID_REGISTRO.equals(tipo)) {
            // registro = ficha de entrada do BAM (PATCH registro/{id}/setor/...): paciente vem do BAM dela.
            sql = "SELECT p.nome, p.prontuario FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
                    + "WHERE b.registro_idregistro = :v ORDER BY b.idbam DESC";
            parametro = Integer.valueOf(valor);
        } else if (TIPO_ID_AVALIACAO.equals(tipo)) {
            // avaliacao = triagem do BAM (PUT avaliacao/atualizar/{id}): paciente vem do BAM dela.
            sql = "SELECT p.nome, p.prontuario FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
                    + "WHERE b.avaliacao_idavaliacao = :v ORDER BY b.idbam DESC";
            parametro = Integer.valueOf(valor);
        } else if (TIPO_PRONTUARIO.equals(tipo)) {
            sql = "SELECT p.nome, p.prontuario FROM pacientes p WHERE p.prontuario = :v";
            parametro = valor;
        } else {
            return null;
        }
        @SuppressWarnings("unchecked")
        List<Object[]> linhas = em.createNativeQuery(sql).setParameter("v", parametro).setMaxResults(1).getResultList();
        return linhas.isEmpty() ? null : linhas.get(0);
    }
}
