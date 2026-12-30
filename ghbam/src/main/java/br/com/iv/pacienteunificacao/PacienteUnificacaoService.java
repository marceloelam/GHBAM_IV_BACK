package br.com.iv.pacienteunificacao;

import br.com.iv.dto.LogDto;
import br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.Cadastro;
import br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.Decisao;
import br.com.iv.service.LogService;
import br.com.iv.service.ObitoPacienteService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unificacao de cadastros duplicados do paciente.
 *
 * Diferente da antiga opcao 5 da Correcao de BAM: os candidatos saem de CPF, CNS ou
 * nome + (mae ou nascimento) normalizados, nunca de pedaco de nome; o operador ve a previa
 * e escolhe qual cadastro fica; TODAS as colunas que guardam o id do paciente sao movidas
 * (descobertas no catalogo do banco, para nao depender de lista fixa); e o cadastro
 * duplicado nao e apagado, fica com pacientes.unificado_em apontando para o que ficou.
 */
@ApplicationScoped
public class PacienteUnificacaoService {

    /** Nomes de coluna usados no sistema para o id do paciente (entidades e SQL legado). */
    private static final List<String> COLUNAS_PACIENTE = List.of(
            "idpaciente", "iddopaciente", "paciente_idpaciente", "pacientes_idpaciente",
            "paciente_id", "idpacientes", "id_paciente");

    /** Trilhas de auditoria e acesso guardam o id que existia na hora: nao sao reescritas. */
    private static final String TABELAS_PRESERVADAS = "(^|_)(log|logs|audit|auditoria|shadow)($|_)|lgpd|unificacao";

    private static final int MAX_PASSADAS = 5;

    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");

    @Inject
    EntityManager em;

    @Inject
    LogService logService;

    @Inject
    ObitoPacienteService obitoService;

    // ---- Candidatos ----

    public Map<String, Object> candidatos(int idpaciente) {
        Object[] p = paciente(idpaciente);
        if (p == null) throw new IllegalArgumentException("Paciente nao encontrado.");
        // CPF/CNS genericos ("0000", "000.000.000-00") existem aos milhares no cadastro:
        // so contam quando tem o tamanho certo, nao sao um digito repetido e nao se repetem demais.
        String cpf = documentoConfiavel("cpf", digitos(p[4]), 11);
        String cns = documentoConfiavel("cns", digitos(p[5]), 15);
        String nome = normalizar(p[1]);
        String mae = normalizar(p[2]);
        String[] nasc = datasPossiveis(p[3]);
        if (nome.isEmpty()) throw new IllegalArgumentException("Paciente sem nome: nao ha como procurar duplicidade.");

        String norm = "upper(regexp_replace(translate(coalesce(%s,''), "
                + "'áàâãäéèêëíìîïóòôõöúùûüçÁÀÂÃÄÉÈÊËÍÌÎÏÓÒÔÕÖÚÙÛÜÇ', "
                + "'aaaaaeeeeiiiiooooouuuucAAAAAEEEEIIIIOOOOOUUUUC'), '[^A-Za-z]', '', 'g'))";
        // Uma busca por criterio (e nao um OR so): cada uma usa o seu indice da V321.
        List<String> buscas = new ArrayList<>();
        Map<String, Object> parametros = new LinkedHashMap<>();
        if (!cpf.isEmpty()) {
            buscas.add("SELECT idpaciente FROM pacientes WHERE regexp_replace(coalesce(cpf,''), '\\D', '', 'g') = :cpf");
            parametros.put("cpf", cpf);
        }
        if (!cns.isEmpty()) {
            buscas.add("SELECT idpaciente FROM pacientes WHERE regexp_replace(coalesce(cns,''), '\\D', '', 'g') = :cns");
            parametros.put("cns", cns);
        }
        List<String> confirmacoes = new ArrayList<>();
        if (!mae.isEmpty()) {
            confirmacoes.add(String.format(norm, "mae") + " = :mae");
            parametros.put("mae", mae);
        }
        if (!nasc[0].isEmpty()) {
            confirmacoes.add("regexp_replace(coalesce(nascimento,''), '\\D', '', 'g') IN (:nasc1, :nasc2)");
            parametros.put("nasc1", nasc[0]);
            parametros.put("nasc2", nasc[1]);
        }
        if (!confirmacoes.isEmpty()) {
            buscas.add("SELECT idpaciente FROM pacientes WHERE " + String.format(norm, "nome") + " = :nome AND ("
                    + String.join(" OR ", confirmacoes) + ")");
            parametros.put("nome", nome);
        }
        List<Object[]> linhas = List.of();
        if (!buscas.isEmpty()) {
            Query q = em.createNativeQuery("SELECT p.idpaciente, p.nome, p.mae, p.nascimento, p.cpf, p.cns, p.prontuario, "
                    + " (SELECT count(*) FROM bam b WHERE b.paciente_idpaciente = p.idpaciente), "
                    + " (SELECT max(b.data) FROM bam b WHERE b.paciente_idpaciente = p.idpaciente) "
                    + "FROM pacientes p WHERE p.idpaciente <> :id AND p.unificado_em IS NULL "
                    + "AND p.idpaciente IN (" + String.join(" UNION ", buscas) + ") ORDER BY p.idpaciente LIMIT 20");
            q.setParameter("id", idpaciente);
            parametros.forEach(q::setParameter);
            @SuppressWarnings("unchecked")
            List<Object[]> encontradas = q.getResultList();
            linhas = encontradas;
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("atual", cadastro(p, contagemBam(idpaciente)));
        List<Map<String, Object>> lista = new ArrayList<>();
        for (Object[] l : linhas) {
            Map<String, Object> c = cadastro(l, new Object[] {l[7], l[8]});
            List<String> motivos = new ArrayList<>();
            if (!cpf.isEmpty() && cpf.equals(digitos(l[4]))) motivos.add("mesmo CPF");
            if (!cns.isEmpty() && cns.equals(digitos(l[5]))) motivos.add("mesmo CNS");
            if (nome.equals(normalizar(l[1]))) motivos.add("mesmo nome");
            if (!mae.isEmpty() && mae.equals(normalizar(l[2]))) motivos.add("mesma mãe");
            String[] n2 = datasPossiveis(l[3]);
            if (!nasc[0].isEmpty() && nasc[0].equals(n2[0])) motivos.add("mesmo nascimento");
            c.put("motivos", motivos);
            lista.add(c);
        }
        r.put("candidatos", lista);
        return r;
    }

    // ---- Previa ----

    public Map<String, Object> previa(int origem, int destino) {
        validarPar(origem, destino);
        List<Map<String, Object>> movidas = new ArrayList<>();
        contarRegistros(colunas(), List.of(origem)).getOrDefault(origem, Map.of()).forEach((col, n) -> {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("tabela", col.substring(0, col.indexOf('.')));
            l.put("coluna", col.substring(col.indexOf('.') + 1));
            l.put("registros", n);
            movidas.add(l);
        });
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("origem", cadastro(paciente(origem), contagemBam(origem)));
        r.put("destino", cadastro(paciente(destino), contagemBam(destino)));
        r.put("tabelas", movidas);
        r.put("total", movidas.stream().mapToLong(m -> (Long) m.get("registros")).sum());
        return r;
    }

    // ---- Unificar ----

    @Transactional
    public Map<String, Object> unificar(int origem, int destino, String motivo, String matricula, String unidade) {
        if (motivo == null || motivo.trim().length() < 10) {
            throw new IllegalArgumentException("Descreva o motivo da unificação (mínimo 10 caracteres).");
        }
        Map<String, Long> movidos = mover(Map.of(origem, motivo.trim()), destino, matricula, unidade);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("origem", origem);
        r.put("destino", destino);
        r.put("movidos", movidos);
        r.put("total", movidos.values().stream().mapToLong(Long::longValue).sum());
        return r;
    }

    /** Passa tudo dos cadastros de origem (id e motivo de cada um) para o destino, numa passada so pelas tabelas. */
    private Map<String, Long> mover(Map<Integer, String> origens, int destino, String matricula, String unidade) {
        List<Integer> ids = new ArrayList<>(origens.keySet());
        List<Integer> todos = new ArrayList<>(ids);
        todos.add(destino);
        // Trava os cadastros: ninguem altera nem unifica no meio da operacao.
        em.createNativeQuery("SELECT idpaciente FROM pacientes WHERE idpaciente IN (:ids) ORDER BY idpaciente FOR UPDATE")
                .setParameter("ids", todos).getResultList();
        for (int origem : ids) validarPar(origem, destino);

        List<String[]> colunas = colunas();
        Map<Integer, Map<String, Long>> porOrigem = contarRegistros(colunas, ids);
        Map<String, Long> movidos = new LinkedHashMap<>();
        for (String[] col : colunas) {
            String chave = col[0] + "." + col[1];
            if (porOrigem.values().stream().noneMatch(m -> m.containsKey(chave))) continue;
            Query q = em.createNativeQuery("UPDATE " + ident(col[0]) + " SET " + ident(col[1]) + " = :destino WHERE "
                    + ident(col[1]) + " IN (:origens)");
            q.setParameter("destino", valor(col[2], destino));
            q.setParameter("origens", ids.stream().map(i -> valor(col[2], i)).toList());
            movidos.put(chave, (long) q.executeUpdate());
        }
        for (int origem : ids) {
            registrarUnificacao(origem, destino, origens.get(origem), porOrigem.getOrDefault(origem, Map.of()), matricula, unidade);
        }
        return movidos;
    }

    private void registrarUnificacao(int origem, int destino, String motivo, Map<String, Long> movidos,
            String matricula, String unidade) {
        // Identificadores que faltam no cadastro que fica sao herdados do duplicado.
        for (String campo : camposHerdados(paciente(origem), paciente(destino))) {
            em.createNativeQuery("UPDATE pacientes d SET " + campo + " = o." + campo
                    + " FROM pacientes o WHERE d.idpaciente = :destino AND o.idpaciente = :origem")
                    .setParameter("destino", destino).setParameter("origem", origem).executeUpdate();
        }
        em.createNativeQuery("UPDATE pacientes SET unificado_em = :destino WHERE idpaciente = :origem")
                .setParameter("destino", destino).setParameter("origem", origem).executeUpdate();

        StringBuilder resumo = new StringBuilder();
        movidos.forEach((k, v) -> resumo.append(resumo.length() == 0 ? "" : "; ").append(k).append("=").append(v));
        String registros = resumo.length() == 0 ? "nenhum registro vinculado" : resumo.toString();
        em.createNativeQuery("INSERT INTO paciente_unificacao (id_origem, id_destino, motivo, unidade, matricula, registros_movidos) "
                        + "VALUES (:o, :d, :m, :u, :mat, :r)")
                .setParameter("o", origem).setParameter("d", destino)
                .setParameter("m", motivo.length() > 500 ? motivo.substring(0, 500) : motivo)
                .setParameter("u", unidade).setParameter("mat", matricula).setParameter("r", registros)
                .executeUpdate();

        long total = movidos.values().stream().mapToLong(Long::longValue).sum();
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(HORA));
        log.setEvento("UNIFICACAO DE CADASTRO: matricula " + matricula + " unificou o paciente " + origem + " no paciente " + destino
                + " (" + total + " registros movidos). Motivo: " + motivo);
        log.setUnidade(unidade == null ? null : unidade.length() > 20 ? unidade.substring(0, 20) : unidade);
        logService.salvarLog(log);
    }

    // ---- Recepcao ----

    /**
     * Junta sem perguntar os cadastros que sao com certeza da mesma pessoa. Devolve o
     * cadastro a usar (idpaciente) e as duvidas, para a tela perguntar ao atendente.
     */
    @Transactional
    public Map<String, Object> resolverNaRecepcao(int idpaciente, String matricula, String unidade) {
        int atual = cadastroAtivo(idpaciente);
        int unidos = 0;
        List<Map<String, Object>> duvidas = new ArrayList<>();
        // Quem fica pode herdar CPF/CNS e revelar outro repetido: confere de novo ate nao sobrar certeza.
        for (int passada = 0; passada < MAX_PASSADAS; passada++) {
            duvidas.clear();
            Cadastro a = paraRegra(atual);
            Map<Integer, String> certos = new LinkedHashMap<>();
            for (Map<String, Object> c : lista(candidatos(atual))) {
                List<String> motivos = motivos(c);
                Cadastro b = paraRegra(idDe(c));
                Decisao decisao = DuplicidadeRecepcaoRules.decidir(a, b, motivos);
                if (decisao == Decisao.CERTEZA) {
                    String motivo = "Automática na recepção: " + String.join(", ", motivos);
                    Cadastro juntos = DuplicidadeRecepcaoRules.combinar(a, b);
                    certos.put(juntos.id() == a.id() ? b.id() : a.id(), motivo);
                    a = juntos;
                } else if (decisao == Decisao.PERGUNTAR || motivos.contains("mesmo CPF")) {
                    c.put("podeJuntar", decisao == Decisao.PERGUNTAR);
                    duvidas.add(c);
                }
            }
            if (certos.isEmpty()) break;
            mover(certos, a.id(), matricula, unidade);
            atual = a.id();
            unidos += certos.size();
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("idpaciente", atual);
        r.put("unidos", unidos);
        r.put("atual", cadastro(paciente(atual), contagemBam(atual)));
        r.put("duvidas", duvidas);
        return r;
    }

    /** A regra e conferida de novo aqui: a tela nao decide o que pode ser unido. */
    @Transactional
    public Map<String, Object> confirmarNaRecepcao(int idpaciente, int outro, String matricula, String unidade) {
        List<String> motivos = lista(candidatos(idpaciente)).stream()
                .filter(c -> idDe(c) == outro).findFirst().map(PacienteUnificacaoService::motivos)
                .orElseThrow(() -> new IllegalStateException("Este cadastro mudou. Procure o paciente de novo."));
        Cadastro a = paraRegra(idpaciente);
        Cadastro b = paraRegra(outro);
        if (DuplicidadeRecepcaoRules.decidir(a, b, motivos) == Decisao.NAO_JUNTAR) {
            throw new IllegalStateException("Estes cadastros precisam ser conferidos pela Correção de BAM.");
        }
        int fica = juntar(a, b, "Confirmada na recepção com o paciente: " + String.join(", ", motivos), matricula, unidade);
        return Map.of("idpaciente", fica);
    }

    private int juntar(Cadastro a, Cadastro b, String motivo, String matricula, String unidade) {
        int fica = DuplicidadeRecepcaoRules.qualFica(a, b).id();
        mover(Map.of(fica == a.id() ? b.id() : a.id(), motivo), fica, matricula, unidade);
        return fica;
    }

    /** Segue unificacoes anteriores ate o cadastro que esta valendo. */
    private int cadastroAtivo(int id) {
        for (int i = 0; i < 10; i++) {
            Object[] p = paciente(id);
            if (p == null) throw new IllegalArgumentException("Paciente não encontrado.");
            if (p[7] == null) return id;
            id = ((Number) p[7]).intValue();
        }
        throw new IllegalStateException("Cadastro unificado em sequência inválida.");
    }

    private Cadastro paraRegra(int id) {
        Object[] p = paciente(id);
        if (p == null) throw new IllegalStateException("Cadastro não encontrado.");
        Object ultimo = contagemBam(id)[1];
        String ultimoBam = ultimo == null ? null : String.valueOf(ultimo).substring(0, 10);
        boolean ocupado = ultimoBam != null && ultimoBam.compareTo(LocalDate.now().minusDays(1).toString()) >= 0;
        if (!ocupado) {
            ocupado = ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM novointernado WHERE pacientes_idpaciente = :id AND COALESCE(alta, false) = false AND nbam > 0")
                    .setParameter("id", id).getSingleResult()).longValue() > 0;
        }
        return new Cadastro(id, texto(p[1]), texto(p[4]), texto(p[6]), ultimoBam, obitoService.registrado(id) != null, ocupado);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> lista(Map<String, Object> busca) {
        return (List<Map<String, Object>>) busca.get("candidatos");
    }

    @SuppressWarnings("unchecked")
    private static List<String> motivos(Map<String, Object> candidato) {
        return (List<String>) candidato.get("motivos");
    }

    private static int idDe(Map<String, Object> candidato) {
        return ((Number) candidato.get("idpaciente")).intValue();
    }

    private static String texto(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    // ---- Apoio ----

    /** Identificadores que o cadastro que fica nao tem e o duplicado tem. */
    static List<String> camposHerdados(Object[] origem, Object[] destino) {
        List<String> campos = new ArrayList<>();
        if (!prontuarioInformado(destino[6]) && prontuarioInformado(origem[6])) campos.add("prontuario");
        if (!DuplicidadeRecepcaoRules.documentoInformado(destino[4], 11)
                && DuplicidadeRecepcaoRules.documentoInformado(origem[4], 11)) campos.add("cpf");
        if (!DuplicidadeRecepcaoRules.documentoInformado(destino[5], 15)
                && DuplicidadeRecepcaoRules.documentoInformado(origem[5], 15)) campos.add("cns");
        return campos;
    }

    private static boolean prontuarioInformado(Object v) {
        return v != null && !String.valueOf(v).trim().isEmpty() && !"0".equals(String.valueOf(v).trim());
    }

    private void validarPar(int origem, int destino) {
        if (origem == destino) throw new IllegalArgumentException("Escolha dois cadastros diferentes.");
        Object[] o = paciente(origem);
        Object[] d = paciente(destino);
        if (o == null || d == null) throw new IllegalArgumentException("Cadastro não encontrado.");
        if (o[7] != null) throw new IllegalStateException("O cadastro " + origem + " já foi unificado no " + o[7] + ".");
        if (d[7] != null) throw new IllegalStateException("O cadastro que vai ficar (" + destino + ") já foi unificado no " + d[7] + ".");
    }

    /** [idpaciente, nome, mae, nascimento, cpf, cns, prontuario, unificado_em] */
    private Object[] paciente(int id) {
        @SuppressWarnings("unchecked")
        List<Object[]> l = em.createNativeQuery(
                "SELECT idpaciente, nome, mae, nascimento, cpf, cns, prontuario, unificado_em FROM pacientes WHERE idpaciente = :id")
                .setParameter("id", id).getResultList();
        return l.isEmpty() ? null : l.get(0);
    }

    private Object[] contagemBam(int id) {
        return (Object[]) em.createNativeQuery(
                "SELECT count(*), max(data) FROM bam WHERE paciente_idpaciente = :id").setParameter("id", id).getSingleResult();
    }

    private static Map<String, Object> cadastro(Object[] p, Object[] bam) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("idpaciente", p[0]);
        c.put("nome", p[1]);
        c.put("mae", p[2]);
        c.put("nascimento", p[3]);
        c.put("cpf", p[4]);
        c.put("cns", p[5]);
        c.put("prontuario", p[6]);
        c.put("bams", bam[0] == null ? 0 : ((Number) bam[0]).longValue());
        String ultimo = bam[1] == null ? null : String.valueOf(bam[1]);
        c.put("ultimoBam", ultimo == null ? null : ultimo.substring(0, Math.min(10, ultimo.length())));
        return c;
    }

    /**
     * Colunas que guardam o id do paciente: pelo nome (inteiro ou texto) ou por chave
     * estrangeira para pacientes. [tabela, coluna, tipo]
     */
    private List<String[]> colunas() {
        // pg_catalog direto: a mesma consulta pelo information_schema levava segundos.
        String sql = "SELECT c.relname, a.attname, format_type(a.atttypid, NULL) FROM pg_attribute a "
                + "JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname = current_schema() AND c.relkind IN ('r', 'p') AND c.relname <> 'pacientes' "
                + "AND a.attnum > 0 AND NOT a.attisdropped "
                + "AND format_type(a.atttypid, NULL) IN ('integer', 'bigint', 'smallint', 'character varying', 'text') "
                + "AND c.relname !~* :preservadas "
                + "AND (lower(a.attname) IN (:nomes) OR EXISTS (SELECT 1 FROM pg_constraint k WHERE k.contype = 'f' "
                + "   AND k.conrelid = c.oid AND k.confrelid = to_regclass('pacientes') AND a.attnum = ANY (k.conkey))) "
                + "ORDER BY c.relname, a.attname";
        @SuppressWarnings("unchecked")
        List<Object[]> l = em.createNativeQuery(sql)
                .setParameter("preservadas", TABELAS_PRESERVADAS)
                .setParameter("nomes", COLUNAS_PACIENTE)
                .getResultList();
        List<String[]> r = new ArrayList<>();
        for (Object[] o : l) r.add(new String[] {String.valueOf(o[0]), String.valueOf(o[1]), String.valueOf(o[2])});
        return r;
    }

    /** Quantos registros cada paciente tem por "tabela.coluna", numa consulta so. */
    private Map<Integer, Map<String, Long>> contarRegistros(List<String[]> colunas, List<Integer> ids) {
        Map<Integer, Map<String, Long>> r = new LinkedHashMap<>();
        if (colunas.isEmpty()) return r;
        StringBuilder sql = new StringBuilder();
        for (int i = 0; i < colunas.size(); i++) {
            String[] col = colunas.get(i);
            sql.append(i == 0 ? "" : " UNION ALL ").append("SELECT ").append(i).append(" AS i, CAST(").append(ident(col[1]))
                    .append(" AS text) AS pid, count(*) AS n FROM ").append(ident(col[0])).append(" WHERE ").append(ident(col[1]))
                    .append(" IN (").append(ehTexto(col[2]) ? ":textos" : ":numeros").append(") GROUP BY 2");
        }
        Query q = em.createNativeQuery(sql.toString());
        if (colunas.stream().anyMatch(c -> ehTexto(c[2]))) q.setParameter("textos", ids.stream().map(String::valueOf).toList());
        if (colunas.stream().anyMatch(c -> !ehTexto(c[2]))) q.setParameter("numeros", ids);
        @SuppressWarnings("unchecked")
        List<Object[]> linhas = q.getResultList();
        for (Object[] l : linhas) {
            String[] col = colunas.get(((Number) l[0]).intValue());
            r.computeIfAbsent(Integer.valueOf(String.valueOf(l[1])), k -> new LinkedHashMap<>())
                    .put(col[0] + "." + col[1], ((Number) l[2]).longValue());
        }
        return r;
    }

    private static boolean ehTexto(String tipo) {
        return tipo.startsWith("character") || tipo.equals("text");
    }

    private static Object valor(String tipo, int id) {
        if (ehTexto(tipo)) return String.valueOf(id);
        return tipo.equals("bigint") ? (Object) (long) id : (Object) id;
    }

    /** Nome vindo do catalogo do banco, entre aspas (nunca de entrada do usuario). */
    private static String ident(String nome) {
        return "\"" + nome.replace("\"", "\"\"") + "\"";
    }

    /** Mais nomes diferentes que isso com o mesmo numero: e numero generico, nao identifica ninguem. */
    private static final int MAX_NOMES_DOCUMENTO = 5;

    /** A mesma pessoa repetida muitas vezes nao torna o documento generico; por isso conta nomes, nao cadastros. */
    private String documentoConfiavel(String coluna, String numero, int tamanho) {
        if (!DuplicidadeRecepcaoRules.documentoInformado(numero, tamanho)) return "";
        long nomes = ((Number) em.createNativeQuery(
                "SELECT count(DISTINCT upper(regexp_replace(coalesce(nome,''), '\\s', '', 'g'))) FROM pacientes "
                        + "WHERE regexp_replace(coalesce(" + coluna + ",''), '\\D', '', 'g') = :n AND unificado_em IS NULL")
                .setParameter("n", numero).getSingleResult()).longValue();
        return nomes > MAX_NOMES_DOCUMENTO ? "" : numero;
    }

    private static String digitos(Object v) {
        return v == null ? "" : String.valueOf(v).replaceAll("\\D", "");
    }

    private static String normalizar(Object v) {
        if (v == null) return "";
        String s = Normalizer.normalize(String.valueOf(v), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return s.replaceAll("[^A-Za-z]", "").toUpperCase();
    }

    /** Nascimento gravado como aaaa/MM/dd ou dd/MM/aaaa: devolve as duas leituras em digitos. */
    private static String[] datasPossiveis(Object v) {
        String d = digitos(v);
        if (d.length() != 8) return new String[] {"", ""};
        boolean anoPrimeiro = Integer.parseInt(d.substring(0, 4)) > 1800;
        String aaaammdd = anoPrimeiro ? d : d.substring(4) + d.substring(2, 4) + d.substring(0, 2);
        String ddmmaaaa = aaaammdd.substring(6) + aaaammdd.substring(4, 6) + aaaammdd.substring(0, 4);
        return new String[] {aaaammdd, ddmmaaaa};
    }
}
