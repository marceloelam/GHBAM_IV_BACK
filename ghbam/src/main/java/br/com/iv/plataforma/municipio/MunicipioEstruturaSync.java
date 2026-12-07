package br.com.iv.plataforma.municipio;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Banco de cada municipio mantido IGUAL ao principal, sem ninguem aplicar nada a mao, mesmo quando a
 * mudanca foi feita direto no principal (sem migration).
 *
 * <p><b>Estrutura</b> (o principal manda): extensao, schema, funcao/procedure, sequence, tabela, campo
 * (tipo, default, NOT NULL), chave/unique/check/estrangeira, indice, view, view materializada e trigger.
 * O que foi criado ou mudado no principal e' criado/mudado no municipio; o que foi removido no principal e'
 * removido no municipio - EXCETO dado: tabela ou campo removido que ainda tem dado no municipio fica (campo
 * perde o NOT NULL para nao travar gravacao) e vai para o log. Trava: se uma rodada for remover mais que
 * {@code ghbam.municipios.estrutura.max-remocoes}, as remocoes sao suspensas (banco errado, principal vazio).
 *
 * <p><b>Catalogos</b> ({@code ghbam.municipios.catalogos}: SIGTAP, CID, CBO, bulario...): conteudo copiado do
 * principal pelo FDW quando muda. <b>Dados</b> assistenciais de cada municipio continuam so dele.
 *
 * <p>Roda logo depois das migrations na subida e a cada {@code ghbam.municipios.estrutura.intervalo}.
 */
@ApplicationScoped
public class MunicipioEstruturaSync {

    private static final Logger LOG = Logger.getLogger(MunicipioEstruturaSync.class);

    /** Esquema local onde o municipio enxerga as tabelas do principal (FDW) para copiar catalogos. */
    static final String ESPELHO = "ghbam_principal";

    /** Controle/legado de cada banco: nunca espelhar nem remover. */
    static final Set<String> IGNORADAS = Set.of("public.ghbam_schema_history_v2", "public.flyway_schema_history",
            "public.pacientes_local_desativada");

    static final String CATALOGOS_PADRAO = "bulario,ccbo,rxprocedimentos,s_cid,s_pacbo,s_pacid,s_pasrv,s_proced,"
            + "sigtap_procedimento_cid,sigtap_procedimento_ocupacao,faturamento_sigtap_importacao";

    private static final String SCHEMAS = "n.nspname NOT IN ('pg_catalog','information_schema','pg_toast','"
            + ESPELHO + "') AND n.nspname NOT LIKE 'pg\\_%'";
    private static final String SEM_EXTENSAO = "NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = %s "
            + "AND d.deptype = 'e')";
    private static final Pattern NEXTVAL = Pattern.compile("nextval\\('([^']+)'::regclass\\)");

    @Inject
    MunicipioRoteamento roteamento;

    private final Object trava = new Object();
    private final Set<String> avisadas = ConcurrentHashMap.newKeySet();
    /** municipio:tabela -> assinatura de mudanca do catalogo no principal ja copiada. */
    private final Map<String, String> catalogoVisto = new ConcurrentHashMap<>();

    @Scheduled(every = "${ghbam.municipios.estrutura.intervalo:2m}", delayed = "2m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void agendado() {
        sincronizarTodos();
    }

    /** Confere todos os municipios com banco proprio. Falha num municipio so registra e segue. */
    public void sincronizarTodos() {
        Config cfg = ConfigProvider.getConfig();
        if (!roteamento.ativa()
                || !cfg.getOptionalValue("ghbam.municipios.estrutura.sincronizar", Boolean.class).orElse(true)) {
            return;
        }
        int maxRemocoes = cfg.getOptionalValue("ghbam.municipios.estrutura.max-remocoes", Integer.class).orElse(30);
        List<String> catalogos = Arrays.stream(cfg.getOptionalValue("ghbam.municipios.catalogos", String.class)
                .orElse(CATALOGOS_PADRAO).split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        String servidorFdw = cfg.getOptionalValue("ghbam.municipios.fdw.servidor", String.class)
                .orElse("ghbam_plataforma");
        synchronized (trava) {
            for (String cod : roteamento.municipios()) {
                if (roteamento.ehPadrao(cod) || !roteamento.bancoExiste(cod)) {
                    continue;
                }
                try (Connection p = roteamento.dataSource(roteamento.padrao()).getConnection();
                        Connection m = roteamento.dataSource(cod).getConnection()) {
                    Resultado r = sincronizar(p, m, roteamento.faixa(cod), true, maxRemocoes);
                    sincronizarCatalogos(p, m, cod, catalogos, servidorFdw, r, catalogoVisto);
                    registrar(cod, r);
                } catch (SQLException | RuntimeException e) {
                    LOG.warn("[MUNICIPIO] nao conferiu a estrutura do municipio " + cod + ": " + e.getMessage());
                }
            }
        }
    }

    private void registrar(String cod, Resultado r) {
        if (!r.aplicados.isEmpty()) {
            LOG.info("[MUNICIPIO] municipio " + cod + " igualado ao principal: " + r.aplicados.size()
                    + " alteracao(oes)");
            r.aplicados.forEach(s -> LOG.info("[MUNICIPIO] " + cod + " <- " + resumo(s)));
        }
        r.falhas.stream().filter(s -> avisadas.add(cod + ":F:" + s))
                .forEach(s -> LOG.warn("[MUNICIPIO] " + cod + " falhou: " + resumo(s)));
        r.divergencias.stream().filter(s -> avisadas.add(cod + ":D:" + s))
                .forEach(s -> LOG.warn("[MUNICIPIO] " + cod + " mantido (tem dado ou exige decisao): " + s));
    }

    private static String resumo(String s) {
        return s.length() > 400 ? s.substring(0, 400) + "..." : s;
    }

    public static final class Resultado {
        public final List<String> aplicados = new ArrayList<>();
        public final List<String> falhas = new ArrayList<>();
        public final List<String> divergencias = new ArrayList<>();
    }

    record Coluna(String nome, String tipo, boolean notNull, String padrao, String identidade, String gerada) {
    }

    /** Constraint: tipo (p/u/c/f), definicao e tabela referenciada (so 'f'). */
    record Restricao(String tabela, String nome, char tipo, String def, String referencia) {
    }

    /** Indice, trigger, view ou funcao: tabela dona (quando houver), definicao completa e extra. */
    record Objeto(String tabela, String def, String extra) {
    }

    record Catalogo(Map<String, Character> rel, Map<String, Map<String, Coluna>> col, Map<String, Restricao> res,
            Map<String, Objeto> idx, Map<String, Objeto> trg, Map<String, Objeto> views, Map<String, Objeto> funcs,
            Set<String> seqs, Set<String> seqsSoltas, Set<String> extensoes, Set<String> schemas) {
    }

    // ------------------------------------------------------------------------------------------------
    // Estrutura
    // ------------------------------------------------------------------------------------------------

    public static Resultado sincronizar(Connection principal, Connection municipio, long faixa, boolean aplicar)
            throws SQLException {
        return sincronizar(principal, municipio, faixa, aplicar, 30);
    }

    /**
     * Iguala a estrutura do municipio ao principal. Com {@code aplicar=false} so lista o que faria. Cada
     * comando roda isolado (autocommit): o que falhar nao impede os demais e e' tentado de novo na proxima.
     */
    public static Resultado sincronizar(Connection principal, Connection municipio, long faixa, boolean aplicar,
            int maxRemocoes) throws SQLException {
        Resultado r = new Resultado();
        Catalogo p = ler(principal);
        Catalogo m = ler(municipio);
        Set<String> novas = new HashSet<>();

        // 1. extensoes e schemas
        for (String e : p.extensoes()) {
            if (!m.extensoes().contains(e)) {
                executar(municipio, "CREATE EXTENSION IF NOT EXISTS " + q(e), aplicar, r);
            }
        }
        for (String s : p.schemas()) {
            if (!m.schemas().contains(s)) {
                executar(municipio, "CREATE SCHEMA IF NOT EXISTS " + q(s), aplicar, r);
            }
        }

        // 2. o que sumiu do principal (remocoes) ou mudou de definicao (recriar)
        List<String> remocoes = new ArrayList<>();
        List<String> recriar = new ArrayList<>();
        for (Map.Entry<String, Objeto> e : m.trg().entrySet()) {
            Objeto pt = p.trg().get(e.getKey());
            if (!comum(m, e.getValue().tabela()) || !p.rel().containsKey(e.getValue().tabela())
                    || (pt != null && pt.def().equals(e.getValue().def()))) {
                continue;
            }
            (pt == null ? remocoes : recriar).add("DROP TRIGGER IF EXISTS " + q(e.getValue().extra()) + " ON "
                    + qn(e.getValue().tabela()));
        }
        for (char tipo : new char[] { 'f', 'c', 'u', 'p' }) {
            for (Restricao rm : m.res().values()) {
                if (rm.tipo() != tipo || !comum(m, rm.tabela()) || !p.rel().containsKey(rm.tabela())) {
                    continue;
                }
                Restricao rp = p.res().get(rm.tabela() + "." + rm.nome());
                if (rp != null && rp.def().equals(rm.def())) {
                    continue;
                }
                (rp == null ? remocoes : recriar).add("ALTER TABLE " + qn(rm.tabela()) + " DROP CONSTRAINT IF EXISTS "
                        + q(rm.nome()));
            }
        }
        for (Map.Entry<String, Objeto> e : m.idx().entrySet()) {
            Objeto pi = p.idx().get(e.getKey());
            if (!comum(m, e.getValue().tabela()) || !p.rel().containsKey(e.getValue().tabela())
                    || (pi != null && pi.def().equals(e.getValue().def()))) {
                continue;
            }
            (pi == null ? remocoes : recriar).add("DROP INDEX IF EXISTS " + qn(e.getKey()));
        }
        for (Map.Entry<String, Objeto> e : m.views().entrySet()) {
            if (!p.views().containsKey(e.getKey()) && !IGNORADAS.contains(e.getKey())) {
                remocoes.add("DROP " + ("m".equals(e.getValue().extra()) ? "MATERIALIZED " : "") + "VIEW IF EXISTS "
                        + qn(e.getKey()) + " CASCADE");
            }
        }
        List<String> remocoesFuncoes = new ArrayList<>();
        for (String f : m.funcs().keySet()) {
            if (!p.funcs().containsKey(f)) {
                remocoesFuncoes.add("DROP ROUTINE IF EXISTS " + f);
            }
        }
        // tabela/campo que sumiu do principal: so sai do municipio se nao tiver dado (conferido no fim)
        List<String[]> remocoesComDado = new ArrayList<>();
        for (Map.Entry<String, Map<String, Coluna>> e : m.col().entrySet()) {
            String tab = e.getKey();
            Character tm = m.rel().get(tab);
            if (IGNORADAS.contains(tab) || tm == null || tm != 'r') {
                continue;
            }
            if (!p.rel().containsKey(tab)) {
                remocoesComDado.add(new String[] { tab, null });
                continue;
            }
            Map<String, Coluna> cp = p.col().getOrDefault(tab, Map.of());
            for (String c : e.getValue().keySet()) {
                if (!cp.containsKey(c)) {
                    remocoesComDado.add(new String[] { tab, c });
                }
            }
        }
        int total = remocoes.size() + remocoesFuncoes.size() + remocoesComDado.size();
        boolean podeRemover = total <= maxRemocoes;
        if (!podeRemover) {
            r.falhas.add("remocoes SUSPENSAS: " + total + " objetos sairiam do municipio (limite "
                    + "ghbam.municipios.estrutura.max-remocoes=" + maxRemocoes + "). Confira o banco principal.");
        }
        recriar.forEach(sql -> executar(municipio, sql, aplicar, r));
        if (podeRemover) {
            remocoes.forEach(sql -> executar(municipio, sql, aplicar, r));
        }

        // 3. funcoes (1a tentativa; as que dependem de tabela/view nova voltam nas rodadas)
        Map<String, String> funcPendentes = new LinkedHashMap<>();
        for (Map.Entry<String, Objeto> e : p.funcs().entrySet()) {
            Objeto fm = m.funcs().get(e.getKey());
            if (fm == null || !fm.def().equals(e.getValue().def())) {
                funcPendentes.put(e.getKey(), e.getValue().def());
            }
        }
        rodadaFuncoes(municipio, funcPendentes, m.funcs().keySet(), aplicar, r, false);

        // 4. sequences soltas (as de coluna vem junto com a coluna)
        for (String s : p.seqsSoltas()) {
            criarSequence(municipio, s, m.seqs(), faixa, aplicar, r);
        }

        // 5. tabelas e campos
        for (Map.Entry<String, Character> e : p.rel().entrySet()) {
            String tab = e.getKey();
            if (e.getValue() != 'r' || IGNORADAS.contains(tab)) {
                continue;
            }
            Map<String, Coluna> cp = p.col().getOrDefault(tab, Map.of());
            Character tipoM = m.rel().get(tab);
            if (tipoM == null) {
                criarTabela(municipio, tab, cp, m.seqs(), faixa, aplicar, r, novas);
                continue;
            }
            if (tipoM != 'r' && tipoM != 'f' && tipoM != 'p') {
                r.divergencias.add(tab + " e' tabela no principal e outro tipo (" + tipoM + ") no municipio");
                continue;
            }
            igualarColunas(municipio, tab, tipoM == 'f', cp, m.col().getOrDefault(tab, Map.of()), m.seqs(), faixa,
                    aplicar, r);
        }

        // 6. constraints (estrangeiras por ultimo; so entre tabelas comuns: pacientes e' FDW no municipio)
        for (char tipo : new char[] { 'p', 'u', 'c', 'f' }) {
            for (Restricao rp : p.res().values()) {
                if (rp.tipo() != tipo || !(comum(m, rp.tabela()) || novas.contains(rp.tabela()))) {
                    continue;
                }
                if (rp.referencia() != null && !(comum(m, rp.referencia()) || novas.contains(rp.referencia()))) {
                    continue;
                }
                Restricao rm = m.res().get(rp.tabela() + "." + rp.nome());
                if (rm != null && rm.def().equals(rp.def())) {
                    continue;
                }
                executar(municipio, "ALTER TABLE " + qn(rp.tabela()) + " ADD CONSTRAINT " + q(rp.nome()) + " "
                        + rp.def(), aplicar, r);
            }
        }

        // 7. indices
        for (Map.Entry<String, Objeto> e : p.idx().entrySet()) {
            String tab = e.getValue().tabela();
            if (!(comum(m, tab) || novas.contains(tab))) {
                continue;
            }
            Objeto im = m.idx().get(e.getKey());
            if (im != null && im.def().equals(e.getValue().def())) {
                continue;
            }
            executar(municipio, e.getValue().def().replaceFirst("^CREATE (UNIQUE )?INDEX ",
                    "CREATE $1INDEX IF NOT EXISTS "), aplicar, r);
        }

        // 8. views e funcoes em rodadas (uma pode depender da outra)
        Map<String, Objeto> viewsPendentes = new LinkedHashMap<>();
        for (Map.Entry<String, Objeto> e : p.views().entrySet()) {
            Objeto vm = m.views().get(e.getKey());
            if (vm == null || !vm.def().equals(e.getValue().def())) {
                viewsPendentes.put(e.getKey(), e.getValue());
            }
        }
        for (int rodada = 0; rodada < 6 && (!viewsPendentes.isEmpty() || !funcPendentes.isEmpty()); rodada++) {
            int antes = viewsPendentes.size() + funcPendentes.size();
            List<String> feitas = new ArrayList<>();
            for (Map.Entry<String, Objeto> v : viewsPendentes.entrySet()) {
                if (criarView(municipio, v.getKey(), v.getValue(), m.views().containsKey(v.getKey()), aplicar, r)) {
                    feitas.add(v.getKey());
                }
            }
            feitas.forEach(viewsPendentes::remove);
            rodadaFuncoes(municipio, funcPendentes, m.funcs().keySet(), aplicar, r, false);
            if (!aplicar || viewsPendentes.size() + funcPendentes.size() == antes) {
                break;
            }
        }
        viewsPendentes.keySet().forEach(v -> r.falhas.add("view " + v + " (depende de algo que falta no municipio)"));
        rodadaFuncoes(municipio, funcPendentes, m.funcs().keySet(), aplicar, r, true);

        // 9. triggers
        for (Map.Entry<String, Objeto> e : p.trg().entrySet()) {
            String tab = e.getValue().tabela();
            if (!(comum(m, tab) || novas.contains(tab))) {
                continue;
            }
            Objeto tm = m.trg().get(e.getKey());
            if (tm != null && tm.def().equals(e.getValue().def())) {
                continue;
            }
            executar(municipio, e.getValue().def(), aplicar, r);
        }

        // 10. tabela/campo que sumiu do principal (dado preservado) e funcoes que sumiram
        if (podeRemover) {
            for (String[] x : remocoesComDado) {
                if (x[1] == null) {
                    if (!aplicar || vazia(municipio, x[0])) {
                        executar(municipio, "DROP TABLE IF EXISTS " + qn(x[0]), aplicar, r);
                    } else {
                        r.divergencias.add("tabela " + x[0] + " nao existe mais no principal, mas tem dado aqui");
                    }
                    continue;
                }
                if (!aplicar || semValor(municipio, x[0], x[1])) {
                    executar(municipio, "ALTER TABLE " + qn(x[0]) + " DROP COLUMN IF EXISTS " + q(x[1]), aplicar, r);
                } else {
                    if (m.col().get(x[0]).get(x[1]).notNull()) {
                        executar(municipio, "ALTER TABLE " + qn(x[0]) + " ALTER COLUMN " + q(x[1]) + " DROP NOT NULL",
                                aplicar, r);
                    }
                    r.divergencias.add("campo " + x[0] + "." + x[1] + " nao existe mais no principal, mas tem dado aqui");
                }
            }
            remocoesFuncoes.forEach(sql -> executar(municipio, sql, aplicar, r));
        }
        return r;
    }

    private static boolean comum(Catalogo m, String tab) {
        Character t = tab == null ? null : m.rel().get(tab);
        return t != null && (t == 'r' || t == 'p') && !IGNORADAS.contains(tab);
    }

    private static void criarTabela(Connection m, String tab, Map<String, Coluna> cp, Set<String> seqM, long faixa,
            boolean aplicar, Resultado r, Set<String> novas) {
        Map<String, String> seqNovas = new LinkedHashMap<>();
        List<String> defs = new ArrayList<>();
        for (Coluna c : cp.values()) {
            String seq = sequenceDoPadrao(c.padrao());
            if (seq != null && criarSequence(m, seq, seqM, faixa, aplicar, r)) {
                seqNovas.put(c.nome(), seq);
            }
            defs.add(definicao(c, true));
        }
        if (!executar(m, "CREATE TABLE IF NOT EXISTS " + qn(tab) + " (" + String.join(", ", defs) + ")", aplicar, r)) {
            return;
        }
        novas.add(tab);
        seqNovas.forEach((col, seq) -> executar(m, "ALTER SEQUENCE " + qn(seq) + " OWNED BY " + qn(tab) + "."
                + q(col), aplicar, r));
        for (Coluna c : cp.values()) {
            if (c.identidade() != null && faixa > 0) {
                executar(m, "ALTER TABLE " + qn(tab) + " ALTER COLUMN " + q(c.nome()) + " RESTART WITH "
                        + (faixa + 1), aplicar, r);
            }
        }
    }

    private static void igualarColunas(Connection m, String tab, boolean estrangeira, Map<String, Coluna> cp,
            Map<String, Coluna> cm, Set<String> seqM, long faixa, boolean aplicar, Resultado r) {
        String alter = (estrangeira ? "ALTER FOREIGN TABLE " : "ALTER TABLE ") + qn(tab);
        for (Coluna c : cp.values()) {
            Coluna atual = cm.get(c.nome());
            if (atual == null) {
                if (estrangeira) {
                    // pacientes (cadastro unico via FDW): so o tipo; o dado mora no principal
                    executar(m, alter + " ADD COLUMN IF NOT EXISTS " + q(c.nome()) + " " + c.tipo(), aplicar, r);
                    continue;
                }
                String seq = sequenceDoPadrao(c.padrao());
                boolean seqNova = seq != null && criarSequence(m, seq, seqM, faixa, aplicar, r);
                boolean podeNotNull = c.padrao() != null || c.identidade() != null || c.gerada() != null;
                if (executar(m, alter + " ADD COLUMN IF NOT EXISTS " + definicao(c, podeNotNull), aplicar, r)) {
                    if (seqNova) {
                        executar(m, "ALTER SEQUENCE " + qn(seq) + " OWNED BY " + qn(tab) + "." + q(c.nome()), aplicar, r);
                    }
                    if (c.notNull() && !podeNotNull) {
                        // tabela com linhas fica aceitando nulo; vazia ja vira NOT NULL
                        executarSilencioso(m, alter + " ALTER COLUMN " + q(c.nome()) + " SET NOT NULL", aplicar, r);
                    }
                }
                continue;
            }
            String col = alter + " ALTER COLUMN " + q(c.nome());
            if (!atual.tipo().equals(c.tipo())) {
                executar(m, col + " TYPE " + c.tipo() + (estrangeira ? "" : " USING " + q(c.nome()) + "::" + c.tipo()),
                        aplicar, r);
            }
            if (!Objects.equals(c.identidade(), atual.identidade()) || !Objects.equals(c.gerada(), atual.gerada())) {
                r.divergencias.add(tab + "." + c.nome() + " identidade/coluna gerada diferente do principal");
                continue;
            }
            if (estrangeira || c.gerada() != null || c.identidade() != null) {
                continue;
            }
            if (!Objects.equals(c.padrao(), atual.padrao())) {
                if (c.padrao() == null) {
                    executar(m, col + " DROP DEFAULT", aplicar, r);
                } else {
                    String seq = sequenceDoPadrao(c.padrao());
                    if (seq != null) {
                        criarSequence(m, seq, seqM, faixa, aplicar, r);
                    }
                    executar(m, col + " SET DEFAULT " + c.padrao(), aplicar, r);
                }
            }
            if (c.notNull() && !atual.notNull()) {
                executar(m, col + " SET NOT NULL", aplicar, r);
            } else if (!c.notNull() && atual.notNull()) {
                executar(m, col + " DROP NOT NULL", aplicar, r);
            }
        }
    }

    private static boolean criarView(Connection m, String nome, Objeto v, boolean existe, boolean aplicar,
            Resultado r) {
        boolean mat = "m".equals(v.extra());
        String criar = (mat ? "CREATE MATERIALIZED VIEW IF NOT EXISTS " : "CREATE OR REPLACE VIEW ") + qn(nome) + " AS "
                + v.def();
        if (!aplicar) {
            r.aplicados.add(criar);
            return true;
        }
        if (!(mat && existe) && tentar(m, criar)) {
            r.aplicados.add(criar);
            return true;
        }
        // mudou colunas (ou materializada mudou): recria; dependentes voltam nas rodadas seguintes
        if (existe) {
            String drop = "DROP " + (mat ? "MATERIALIZED " : "") + "VIEW IF EXISTS " + qn(nome) + " CASCADE";
            if (tentar(m, drop) && tentar(m, criar)) {
                r.aplicados.add(drop);
                r.aplicados.add(criar);
                return true;
            }
        }
        return false;
    }

    /** Cria/atualiza funcoes pendentes; com {@code ultima} registra as que ainda falham. */
    private static void rodadaFuncoes(Connection m, Map<String, String> pendentes, Set<String> existentes,
            boolean aplicar, Resultado r, boolean ultima) {
        List<String> feitas = new ArrayList<>();
        for (Map.Entry<String, String> f : pendentes.entrySet()) {
            if (!aplicar) {
                r.aplicados.add(f.getValue());
                feitas.add(f.getKey());
                continue;
            }
            if (tentar(m, f.getValue())) {
                r.aplicados.add(f.getValue());
                feitas.add(f.getKey());
            } else if (existentes.contains(f.getKey()) && tentar(m, "DROP ROUTINE IF EXISTS " + f.getKey())
                    && tentar(m, f.getValue())) {
                // mudou o tipo de retorno: CREATE OR REPLACE nao basta
                r.aplicados.add("DROP ROUTINE " + f.getKey());
                r.aplicados.add(f.getValue());
                feitas.add(f.getKey());
            } else if (ultima) {
                r.falhas.add("funcao " + f.getKey() + " (depende de algo que falta no municipio)");
            }
        }
        feitas.forEach(pendentes::remove);
    }

    private static String sequenceDoPadrao(String padrao) {
        if (padrao == null) {
            return null;
        }
        Matcher mt = NEXTVAL.matcher(padrao);
        if (!mt.find()) {
            return null;
        }
        String seq = mt.group(1).replace("\"", "");
        return seq.contains(".") ? seq : "public." + seq;
    }

    /** Cria a sequence que falta, ja na faixa do municipio; true se criou agora. */
    private static boolean criarSequence(Connection m, String seq, Set<String> seqM, long faixa, boolean aplicar,
            Resultado r) {
        if (seqM.contains(seq)) {
            return false;
        }
        if (!executar(m, "CREATE SEQUENCE IF NOT EXISTS " + qn(seq), aplicar, r)) {
            return false;
        }
        seqM.add(seq);
        if (faixa > 0) {
            // mesma regra da ativacao: proximo numero = faixa + 1
            executar(m, "SELECT setval('" + qn(seq).replace("'", "''") + "', " + faixa + ", true)", aplicar, r);
        }
        return true;
    }

    private static String definicao(Coluna c, boolean comNotNull) {
        StringBuilder sb = new StringBuilder(q(c.nome())).append(' ').append(c.tipo());
        if (c.gerada() != null) {
            sb.append(" GENERATED ALWAYS AS (").append(c.gerada()).append(") STORED");
        } else if (c.identidade() != null) {
            sb.append(" GENERATED ").append(c.identidade()).append(" AS IDENTITY");
        } else if (c.padrao() != null) {
            sb.append(" DEFAULT ").append(c.padrao());
        }
        if (comNotNull && c.notNull() && c.identidade() == null) {
            sb.append(" NOT NULL");
        }
        return sb.toString();
    }

    private static boolean vazia(Connection c, String tab) {
        return existe(c, "SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM " + qn(tab) + ")");
    }

    private static boolean semValor(Connection c, String tab, String col) {
        return existe(c, "SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM " + qn(tab) + " WHERE " + q(col) + " IS NOT NULL)");
    }

    // ------------------------------------------------------------------------------------------------
    // Catalogos (conteudo)
    // ------------------------------------------------------------------------------------------------

    /**
     * Copia o conteudo dos catalogos do principal quando ele mudou: assinatura barata do pg_stat a cada
     * rodada; so quando muda (ou na 1a vez) compara contagem + hash e copia pelo FDW do municipio.
     */
    static void sincronizarCatalogos(Connection p, Connection m, String cod, List<String> catalogos,
            String servidorFdw, Resultado r, Map<String, String> vistos) {
        if (catalogos.isEmpty()) {
            return;
        }
        if (!existe(m, "SELECT 1 FROM pg_foreign_server WHERE srvname = '" + servidorFdw.replace("'", "''") + "'")) {
            r.falhas.add("catalogos nao copiados: servidor FDW " + servidorFdw + " nao existe no municipio");
            return;
        }
        for (String nome : catalogos) {
            String tab = nome.contains(".") ? nome : "public." + nome;
            String chave = cod + ":" + tab;
            try {
                String assinatura = assinaturaMudanca(p, tab);
                if (assinatura == null || assinatura.equals(vistos.get(chave))) {
                    continue;
                }
                List<String> cols = colunasComuns(p, m, tab);
                if (cols.isEmpty()) {
                    continue; // estrutura ainda nao chegou; proxima rodada
                }
                if (!impressao(p, tab, cols).equals(impressao(m, tab, cols))) {
                    long t = System.currentTimeMillis();
                    copiarCatalogo(m, tab, cols, chavePrimaria(p, tab), servidorFdw);
                    r.aplicados.add("catalogo " + tab + " copiado do principal (" + (System.currentTimeMillis() - t)
                            + " ms)");
                }
                vistos.put(chave, assinatura);
            } catch (SQLException e) {
                r.falhas.add("catalogo " + tab + ": " + e.getMessage());
            }
        }
    }

    private static String assinaturaMudanca(Connection c, String tab) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT coalesce(s.n_tup_ins, 0) || '/' || "
                + "coalesce(s.n_tup_upd, 0) || '/' || coalesce(s.n_tup_del, 0) || '/' || k.relfilenode "
                + "FROM pg_class k JOIN pg_namespace n ON n.oid = k.relnamespace "
                + "LEFT JOIN pg_stat_user_tables s ON s.relid = k.oid WHERE n.nspname || '.' || k.relname = ? "
                + "AND k.relkind = 'r'")) {
            ps.setString(1, tab);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** contagem + soma de hash por linha (independe da ordem; sem ordenar milhoes de linhas). */
    static String impressao(Connection c, String tab, List<String> cols) throws SQLException {
        String linha = "ROW(" + String.join(", ", cols.stream().map(MunicipioEstruturaSync::q).toList()) + ")::text";
        return emTransacaoLonga(c, st -> {
            try (ResultSet rs = st.executeQuery("SELECT count(*) || '/' || coalesce(sum(hashtextextended(" + linha
                    + ", 0)::numeric), 0) FROM " + qn(tab))) {
                return rs.next() ? rs.getString(1) : "";
            }
        });
    }

    private static void copiarCatalogo(Connection m, String tab, List<String> cols, List<String> pk, String servidor)
            throws SQLException {
        String nomeLocal = tab.substring(tab.indexOf('.') + 1);
        String esquemaOrigem = tab.substring(0, tab.indexOf('.'));
        String lista = String.join(", ", cols.stream().map(MunicipioEstruturaSync::q).toList());
        String tmp = q("ghbam_cat_" + nomeLocal);
        emTransacaoLonga(m, st -> {
            st.execute("CREATE SCHEMA IF NOT EXISTS " + q(ESPELHO));
            st.execute("DROP FOREIGN TABLE IF EXISTS " + q(ESPELHO) + "." + q(nomeLocal));
            st.execute("IMPORT FOREIGN SCHEMA " + q(esquemaOrigem) + " LIMIT TO (" + q(nomeLocal) + ") FROM SERVER "
                    + q(servidor) + " INTO " + q(ESPELHO));
            st.execute("CREATE TEMP TABLE " + tmp + " ON COMMIT DROP AS SELECT " + lista + " FROM " + q(ESPELHO) + "."
                    + q(nomeLocal));
            if (pk.isEmpty()) {
                st.execute("DELETE FROM " + qn(tab));
                st.execute("INSERT INTO " + qn(tab) + " (" + lista + ") OVERRIDING SYSTEM VALUE SELECT " + lista + " FROM " + tmp);
            } else {
                String chave = String.join(", ", pk.stream().map(MunicipioEstruturaSync::q).toList());
                String igual = String.join(" AND ", pk.stream().map(c -> "t." + q(c) + " = l." + q(c)).toList());
                st.execute("DELETE FROM " + qn(tab) + " l WHERE NOT EXISTS (SELECT 1 FROM " + tmp + " t WHERE " + igual
                        + ")");
                List<String> resto = cols.stream().filter(c -> !pk.contains(c)).toList();
                String conflito = resto.isEmpty() ? " DO NOTHING"
                        : " DO UPDATE SET " + String.join(", ", resto.stream().map(c -> q(c) + " = EXCLUDED." + q(c)).toList())
                                + " WHERE (" + String.join(", ", resto.stream().map(c -> "l." + q(c)).toList())
                                + ") IS DISTINCT FROM (" + String.join(", ", resto.stream().map(c -> "EXCLUDED." + q(c)).toList())
                                + ")";
                st.execute("INSERT INTO " + qn(tab) + " AS l (" + lista + ") OVERRIDING SYSTEM VALUE SELECT " + lista + " FROM " + tmp
                        + " ON CONFLICT (" + chave + ")" + conflito);
            }
            return null;
        });
    }

    interface ComStatement<T> {
        T executar(Statement st) throws SQLException;
    }

    /** Transacao sem o statement_timeout de 60s do pool (catalogo grande: bulario, s_pacbo). */
    private static <T> T emTransacaoLonga(Connection c, ComStatement<T> corpo) throws SQLException {
        boolean auto = c.getAutoCommit();
        c.setAutoCommit(false);
        try (Statement st = c.createStatement()) {
            st.execute("SET LOCAL statement_timeout = 0");
            T out = corpo.executar(st);
            c.commit();
            return out;
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(auto);
        }
    }

    private static List<String> colunasComuns(Connection p, Connection m, String tab) throws SQLException {
        List<String> cp = colunasDe(p, tab);
        Set<String> cm = new HashSet<>(colunasDe(m, tab));
        return cp.stream().filter(cm::contains).toList();
    }

    private static List<String> colunasDe(Connection c, String tab) throws SQLException {
        return listaCom(c, "SELECT a.attname FROM pg_attribute a JOIN pg_class k ON k.oid = a.attrelid "
                + "JOIN pg_namespace n ON n.oid = k.relnamespace WHERE n.nspname || '.' || k.relname = ? "
                + "AND k.relkind = 'r' AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = '' "
                + "ORDER BY a.attnum", tab);
    }

    private static List<String> chavePrimaria(Connection c, String tab) throws SQLException {
        return listaCom(c, "SELECT a.attname FROM pg_index i JOIN pg_class k ON k.oid = i.indrelid "
                + "JOIN pg_namespace n ON n.oid = k.relnamespace JOIN pg_attribute a ON a.attrelid = k.oid "
                + "AND a.attnum = ANY(i.indkey) WHERE i.indisprimary AND n.nspname || '.' || k.relname = ? "
                + "ORDER BY array_position(i.indkey::int2[], a.attnum)", tab);
    }

    // ------------------------------------------------------------------------------------------------
    // Leitura do catalogo do PostgreSQL
    // ------------------------------------------------------------------------------------------------

    static Catalogo ler(Connection c) throws SQLException {
        Map<String, Character> rel = new LinkedHashMap<>();
        Map<String, Objeto> views = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || k.relname, k.relkind, "
                        + "CASE WHEN k.relkind IN ('v','m') THEN pg_get_viewdef(k.oid) END FROM pg_class k "
                        + "JOIN pg_namespace n ON n.oid = k.relnamespace WHERE k.relkind IN ('r','p','f','v','m') "
                        + "AND NOT k.relispartition AND " + SCHEMAS + " AND " + String.format(SEM_EXTENSAO, "k.oid")
                        + " ORDER BY 1")) {
            while (rs.next()) {
                char tipo = rs.getString(2).charAt(0);
                rel.put(rs.getString(1), tipo);
                if (tipo == 'v' || tipo == 'm') {
                    views.put(rs.getString(1), new Objeto(null, rs.getString(3), String.valueOf(tipo)));
                }
            }
        }

        Map<String, Map<String, Coluna>> col = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || t.relname, a.attname, "
                        + "format_type(a.atttypid, a.atttypmod), a.attnotnull, "
                        + "CASE WHEN a.attgenerated = '' THEN pg_get_expr(d.adbin, d.adrelid) END, "
                        + "CASE a.attidentity WHEN 'a' THEN 'ALWAYS' WHEN 'd' THEN 'BY DEFAULT' END, "
                        + "CASE WHEN a.attgenerated <> '' THEN pg_get_expr(d.adbin, d.adrelid) END "
                        + "FROM pg_attribute a JOIN pg_class t ON t.oid = a.attrelid "
                        + "JOIN pg_namespace n ON n.oid = t.relnamespace "
                        + "LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum "
                        + "WHERE a.attnum > 0 AND NOT a.attisdropped AND t.relkind IN ('r','p','f') "
                        + "AND NOT t.relispartition AND " + SCHEMAS + " ORDER BY 1, a.attnum")) {
            while (rs.next()) {
                col.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>()).put(rs.getString(2),
                        new Coluna(rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5),
                                rs.getString(6), rs.getString(7)));
            }
        }

        Map<String, Restricao> res = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || t.relname, k.conname, k.contype, "
                        + "pg_get_constraintdef(k.oid), (SELECT rn.nspname || '.' || rt.relname FROM pg_class rt "
                        + "JOIN pg_namespace rn ON rn.oid = rt.relnamespace WHERE rt.oid = k.confrelid) "
                        + "FROM pg_constraint k JOIN pg_class t ON t.oid = k.conrelid "
                        + "JOIN pg_namespace n ON n.oid = t.relnamespace WHERE t.relkind IN ('r','p') "
                        + "AND k.contype IN ('p','u','c','f') AND k.conislocal AND " + SCHEMAS + " ORDER BY 1, 2")) {
            while (rs.next()) {
                res.put(rs.getString(1) + "." + rs.getString(2), new Restricao(rs.getString(1), rs.getString(2),
                        rs.getString(3).charAt(0), rs.getString(4), rs.getString(5)));
            }
        }

        Map<String, Objeto> idx = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || x.relname, tn.nspname || '.' || t.relname, "
                        + "pg_get_indexdef(x.oid) FROM pg_index i JOIN pg_class x ON x.oid = i.indexrelid "
                        + "JOIN pg_class t ON t.oid = i.indrelid JOIN pg_namespace n ON n.oid = x.relnamespace "
                        + "JOIN pg_namespace tn ON tn.oid = t.relnamespace "
                        + "WHERE t.relkind IN ('r','p') AND NOT EXISTS (SELECT 1 FROM pg_constraint k "
                        + "WHERE k.conindid = x.oid) AND " + SCHEMAS + " ORDER BY 1")) {
            while (rs.next()) {
                idx.put(rs.getString(1), new Objeto(rs.getString(2), rs.getString(3), null));
            }
        }

        Map<String, Objeto> trg = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || t.relname, g.tgname, pg_get_triggerdef(g.oid) "
                        + "FROM pg_trigger g JOIN pg_class t ON t.oid = g.tgrelid "
                        + "JOIN pg_namespace n ON n.oid = t.relnamespace WHERE NOT g.tgisinternal "
                        + "AND t.relkind IN ('r','p') AND " + SCHEMAS + " ORDER BY 1, 2")) {
            while (rs.next()) {
                trg.put(rs.getString(1) + "." + rs.getString(2), new Objeto(rs.getString(1), rs.getString(3),
                        rs.getString(2)));
            }
        }

        Map<String, Objeto> funcs = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT quote_ident(n.nspname) || '.' || quote_ident(f.proname) || '(' "
                        + "|| pg_get_function_identity_arguments(f.oid) || ')', pg_get_functiondef(f.oid) "
                        + "FROM pg_proc f JOIN pg_namespace n ON n.oid = f.pronamespace WHERE f.prokind IN ('f','p') "
                        + "AND " + SCHEMAS + " AND " + String.format(SEM_EXTENSAO, "f.oid") + " ORDER BY 1")) {
            while (rs.next()) {
                funcs.put(rs.getString(1), new Objeto(null, rs.getString(2), null));
            }
        }

        Set<String> seqs = new HashSet<>();
        Set<String> soltas = new LinkedHashSet<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT n.nspname || '.' || k.relname, NOT EXISTS (SELECT 1 FROM pg_depend d "
                        + "WHERE d.objid = k.oid AND d.deptype IN ('a','i','e')) FROM pg_class k "
                        + "JOIN pg_namespace n ON n.oid = k.relnamespace WHERE k.relkind = 'S' AND " + SCHEMAS)) {
            while (rs.next()) {
                seqs.add(rs.getString(1));
                if (rs.getBoolean(2)) {
                    soltas.add(rs.getString(1));
                }
            }
        }

        Set<String> ext = new LinkedHashSet<>(lista(c, "SELECT extname FROM pg_extension WHERE extname <> 'plpgsql'"));
        Set<String> schemas = new LinkedHashSet<>(lista(c, "SELECT n.nspname FROM pg_namespace n WHERE " + SCHEMAS
                + " AND " + String.format(SEM_EXTENSAO, "n.oid")));
        return new Catalogo(rel, col, res, idx, trg, views, funcs, seqs, soltas, ext, schemas);
    }

    // ------------------------------------------------------------------------------------------------
    // Utilitarios
    // ------------------------------------------------------------------------------------------------

    private static boolean executar(Connection c, String sql, boolean aplicar, Resultado r) {
        if (!aplicar) {
            r.aplicados.add(sql);
            return true;
        }
        try (Statement st = c.createStatement()) {
            st.execute(sql);
            r.aplicados.add(sql);
            return true;
        } catch (SQLException e) {
            r.falhas.add(sql + " -> " + e.getMessage());
            return false;
        }
    }

    private static void executarSilencioso(Connection c, String sql, boolean aplicar, Resultado r) {
        if (!aplicar || tentar(c, sql)) {
            r.aplicados.add(sql);
        }
    }

    private static boolean tentar(Connection c, String sql) {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private static boolean existe(Connection c, String sql) {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    private static List<String> lista(Connection c, String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static List<String> listaCom(Connection c, String sql, String parametro) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, parametro);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    static String q(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    /** schema.nome -> "schema"."nome" */
    static String qn(String completo) {
        int i = completo.indexOf('.');
        return q(completo.substring(0, i)) + "." + q(completo.substring(i + 1));
    }
}
