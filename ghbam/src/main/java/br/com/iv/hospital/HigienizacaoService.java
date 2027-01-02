package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Higienizacao de leito: a saida do paciente (alta, obito ou troca de leito, por qualquer tela) abre a limpeza sozinha.
 * Compara o censo atual com o retrato anterior (hig_ocupacao), entao nao depende de quem deu a alta nem de como.
 */
@ApplicationScoped
public class HigienizacaoService {

    private static final String ABERTAS = "('PENDENTE','EM_LIMPEZA','VISTORIA')";
    /** Precaucao ativa da CCIH no BAM, para a equipe saber qual desinfeccao e EPI usar. */
    private static final String PRECAUCAO = "(SELECT string_agg(DISTINCT i.tipo || coalesce(' - ' || i.microrganismo, ''), '; ') "
            + "FROM ccih_isolamento i WHERE i.idbam = :bam AND (i.encerrado_em IS NULL OR i.encerrado_em > now() - interval '24 hours'))";

    @Inject
    HospDb h;

    public Map<String, Object> config(String unidade) {
        Map<String, Object> c = h.um("SELECT ativo, meta_minutos, exige_vistoria FROM hig_config WHERE unidade = :un", "un", unidade);
        return c != null ? c : p("ativo", false, "meta_minutos", 60, "exige_vistoria", true);
    }

    @Transactional
    public Map<String, Object> configurar(Ator ator, Entrada e) {
        boolean ativo = e.logico("ativo");
        int meta = e.inteiroExigido("meta_minutos", "Meta em minutos", 10, 720);
        h.executar("INSERT INTO hig_config (unidade, ativo, meta_minutos, exige_vistoria, atualizado_em, atualizado_por) "
                + "VALUES (:un, :at, :meta, :vis, now(), :por) ON CONFLICT (unidade) DO UPDATE SET ativo = EXCLUDED.ativo, "
                + "meta_minutos = EXCLUDED.meta_minutos, exige_vistoria = EXCLUDED.exige_vistoria, atualizado_em = now(), atualizado_por = EXCLUDED.atualizado_por",
                "un", ator.unidade(), "at", ativo, "meta", meta, "vis", e.logico("exige_vistoria"), "por", ator.assinatura());
        // Desligado, o retrato envelhece: ao religar, parte do censo do momento e nao abre limpezas antigas.
        if (!ativo) h.executar("DELETE FROM hig_ocupacao WHERE unidade = :un", "un", ator.unidade());
        h.log(ator, "HIGIENIZACAO", (ativo ? "ligou" : "desligou") + " o controle de limpeza de leitos (meta " + meta + " min)", null);
        sincronizar(ator.unidade());
        return config(ator.unidade());
    }

    public List<String> unidadesAtivas() {
        return h.lista("SELECT unidade FROM hig_config WHERE ativo").stream().map(r -> texto(r.get("unidade"))).toList();
    }

    @Transactional
    public void sincronizar(String unidade) {
        if (!Boolean.TRUE.equals(config(unidade).get("ativo"))) return;
        // Uma sincronizacao por vez em cada unidade (tela e tarefa agendada rodam juntas).
        h.lista("SELECT 1 AS ok FROM (SELECT pg_advisory_xact_lock(hashtext(:chave))) t", "chave", "hig:" + unidade);
        for (Map<String, Object> s : h.lista("SELECT o.idninternado, o.idleito, o.bam, trim(c.local) AS leito, trim(s.setor) AS setor, "
                + "n.alta, n.motivosaida, c.excluido FROM hig_ocupacao o JOIN localcenso c ON c.idsetorlocalcenso = o.idleito "
                + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso LEFT JOIN novointernado n ON n.idninternado = o.idninternado "
                + "WHERE o.unidade = :un AND (n.idninternado IS NULL OR n.alta OR n.local_idsetorlocalcenso <> o.idleito)", "un", unidade)) {
            h.executar("DELETE FROM hig_ocupacao WHERE idninternado = :id", "id", longo(s.get("idninternado")));
            if (Boolean.TRUE.equals(s.get("excluido"))) continue;
            boolean alta = Boolean.TRUE.equals(s.get("alta"));
            String origem = !alta ? "TROCA_LEITO" : texto(s.get("motivosaida")).toUpperCase().contains("BITO") ? "OBITO" : "ALTA";
            abrir(unidade, longo(s.get("idleito")), texto(s.get("leito")), texto(s.get("setor")), "TERMINAL", origem, s.get("bam"), false, null);
        }
        h.executar("INSERT INTO hig_ocupacao (idninternado, idleito, unidade, bam) SELECT n.idninternado, n.local_idsetorlocalcenso, :un, n.nbam "
                + "FROM novointernado n JOIN localcenso c ON c.idsetorlocalcenso = n.local_idsetorlocalcenso "
                + "WHERE n.alta = false AND upper(trim(c.unidade)) = upper(:un) ON CONFLICT (idninternado) DO NOTHING", "un", unidade);
        // Paciente entrou antes da liberacao: encerra com a marca, que vira indicador.
        h.executar("UPDATE hig_limpeza l SET status = 'OCUPADO_ANTES', liberado_em = now() WHERE l.unidade = :un AND l.tipo = 'TERMINAL' "
                + "AND l.status IN " + ABERTAS + " AND EXISTS (SELECT 1 FROM novointernado n WHERE n.alta = false "
                + "AND n.local_idsetorlocalcenso = l.idleito AND n.nbam IS DISTINCT FROM l.bam)", "un", unidade);
    }

    private void abrir(String unidade, long idleito, String leito, String setor, String tipo, String origem, Object bam, boolean prioridade, String por) {
        Map<String, Object> prec = bam == null ? null : h.um("SELECT " + PRECAUCAO + " AS t", "bam", inteiro(bam));
        String precaucao = prec == null || prec.get("t") == null ? null : texto(prec.get("t"));
        h.executar("INSERT INTO hig_limpeza (unidade, idleito, leito, setor, tipo, origem, bam, precaucao, prioridade, solicitado_por) "
                + "VALUES (:un, :idl, :leito, :setor, :tipo, :origem, :bam, :prec, :pri, :por) "
                + "ON CONFLICT (idleito) WHERE status IN ('PENDENTE','EM_LIMPEZA','VISTORIA') DO NOTHING",
                "un", unidade, "idl", idleito, "leito", leito, "setor", setor, "tipo", tipo, "origem", origem, "bam", bam,
                "prec", precaucao != null && precaucao.length() > 200 ? precaucao.substring(0, 200) : precaucao, "pri", prioridade, "por", por);
    }

    public Map<String, Object> painel(Ator ator) {
        return p("config", config(ator.unidade()),
                "limpezas", h.lista("SELECT l.*, CAST(extract(epoch FROM now() - l.solicitado_em) / 60 AS int) AS minutos FROM hig_limpeza l "
                        + "WHERE l.unidade = :un AND (l.status IN " + ABERTAS + " OR l.liberado_em > now() - interval '12 hours') "
                        + "ORDER BY l.prioridade DESC, l.solicitado_em", "un", ator.unidade()),
                "leitos", h.lista("SELECT c.idsetorlocalcenso AS id, trim(c.local) AS leito, trim(s.setor) AS setor FROM localcenso c "
                        + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso WHERE upper(trim(c.unidade)) = upper(:un) "
                        + "AND NOT c.excluido ORDER BY s.setor, c.local", "un", ator.unidade()));
    }

    /** Leitos ainda nao liberados, para o NIR e quem interna (sem dado de paciente). */
    public List<Map<String, Object>> situacao(String unidade) {
        return h.lista("SELECT idleito, status, CAST(extract(epoch FROM now() - solicitado_em) / 60 AS int) AS minutos FROM hig_limpeza "
                + "WHERE unidade = :un AND tipo = 'TERMINAL' AND status IN " + ABERTAS, "un", unidade);
    }

    @Transactional
    public Map<String, Object> solicitar(Ator ator, Entrada e) {
        long id = e.id("idleito", "Leito");
        String tipo = e.opcao("tipo", "Tipo de limpeza", List.of("TERMINAL", "CONCORRENTE"));
        Map<String, Object> l = h.um("SELECT trim(c.local) AS leito, trim(s.setor) AS setor, (SELECT max(n.nbam) FROM novointernado n "
                + "WHERE n.alta = false AND n.local_idsetorlocalcenso = c.idsetorlocalcenso) AS bam FROM localcenso c "
                + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso WHERE c.idsetorlocalcenso = :id AND upper(trim(c.unidade)) = upper(:un)",
                "id", id, "un", ator.unidade());
        if (l == null) throw HospErro.naoEncontrado("Leito não encontrado nesta unidade.");
        if (h.contar("SELECT count(*) FROM hig_limpeza WHERE idleito = :id AND status IN " + ABERTAS, "id", id) > 0) {
            throw HospErro.conflito("Este leito já tem uma limpeza em aberto.");
        }
        if ("TERMINAL".equals(tipo) && l.get("bam") != null) throw HospErro.conflito("Leito ocupado: peça a limpeza concorrente.");
        abrir(ator.unidade(), id, texto(l.get("leito")), texto(l.get("setor")), tipo, "MANUAL", l.get("bam"), e.logico("prioridade"), ator.assinatura());
        h.log(ator, "HIGIENIZACAO", "pediu limpeza " + tipo.toLowerCase() + " do leito " + l.get("leito"), null);
        return painel(ator);
    }

    @Transactional
    public Map<String, Object> agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> l = h.travar("hig_limpeza", id, ator);
        String status = texto(l.get("status"));
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        boolean gestao = ator.tem("phigienizacaogestao", "kenfermagem", "kadm");
        Map<String, Object> muda = new LinkedHashMap<>();
        switch (acao) {
            case "iniciar" -> {
                exigirStatus(status, "PENDENTE");
                muda.putAll(p("status", "EM_LIMPEZA", "iniciado_em", agora, "iniciado_por", ator.assinatura()));
            }
            case "concluir" -> {
                exigirStatus(status, "EM_LIMPEZA");
                List<String> feitos = e.textos("checklist");
                if (feitos.isEmpty()) throw HospErro.invalido("Marque no checklist o que foi limpo.");
                boolean vistoria = Boolean.TRUE.equals(config(ator.unidade()).get("exige_vistoria")) && "TERMINAL".equals(l.get("tipo"));
                muda.putAll(p("status", vistoria ? "VISTORIA" : "LIBERADO", "concluido_em", agora, "concluido_por", ator.assinatura(),
                        "checklist", HospDb.json(feitos), "observacao", e.texto("observacao", "Observação", 500)));
                if (!vistoria) muda.putAll(p("liberado_em", agora, "liberado_por", ator.assinatura()));
            }
            case "liberar" -> {
                if (!gestao) throw HospErro.proibido("A vistoria é da enfermagem ou da gestão da higienização.");
                exigirStatus(status, "VISTORIA");
                muda.putAll(p("status", "LIBERADO", "liberado_em", agora, "liberado_por", ator.assinatura()));
            }
            case "refazer" -> {
                if (!gestao) throw HospErro.proibido("A vistoria é da enfermagem ou da gestão da higienização.");
                exigirStatus(status, "VISTORIA");
                muda.putAll(p("status", "PENDENTE", "iniciado_em", null, "iniciado_por", null, "concluido_em", null, "concluido_por", null,
                        "observacao", "Refazer: " + e.motivo("motivo", "Motivo", 400)));
            }
            case "prioridade" -> {
                if (!gestao && !ator.tem("pnir")) throw HospErro.proibido("A prioridade é do NIR, da enfermagem ou da gestão.");
                muda.put("prioridade", !Boolean.TRUE.equals(l.get("prioridade")));
            }
            case "cancelar" -> {
                if (!gestao) throw HospErro.proibido("Só a enfermagem ou a gestão cancela a limpeza.");
                exigirStatus(status, "PENDENTE", "EM_LIMPEZA", "VISTORIA");
                muda.putAll(p("status", "CANCELADO", "observacao", "Cancelada: " + e.motivo("motivo", "Motivo", 400), "liberado_em", agora, "liberado_por", ator.assinatura()));
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        h.alterar("hig_limpeza", id, muda);
        h.log(ator, "HIGIENIZACAO", acao + " limpeza do leito " + l.get("leito") + " (" + l.get("setor") + ")", null);
        return painel(ator);
    }

    private static void exigirStatus(String atual, String... aceitos) {
        if (!List.of(aceitos).contains(atual)) throw HospErro.conflito("Esta limpeza mudou de situação. Atualize a tela.");
    }

    public Map<String, Object> indicadores(Ator ator, LocalDate de, LocalDate ate) {
        String base = " FROM hig_limpeza WHERE unidade = :un AND solicitado_em >= :de AND solicitado_em < :ate AND tipo = 'TERMINAL' AND status <> 'CANCELADO' ";
        Object[] params = { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay(), "meta", inteiro(config(ator.unidade()).get("meta_minutos")) };
        String campos = "count(*) AS total, count(*) FILTER (WHERE status = 'LIBERADO') AS liberadas, "
                + "CAST(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM iniciado_em - solicitado_em) / 60) AS int) AS espera, "
                + "CAST(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM concluido_em - iniciado_em) / 60) AS int) AS limpeza, "
                + "CAST(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM liberado_em - solicitado_em) / 60) FILTER (WHERE status = 'LIBERADO') AS int) AS giro, "
                + "count(*) FILTER (WHERE status = 'LIBERADO' AND liberado_em - solicitado_em <= :meta * interval '1 minute') AS na_meta, "
                + "count(*) FILTER (WHERE status = 'OCUPADO_ANTES') AS ocupado_antes";
        return p("geral", h.um("SELECT " + campos + base, params),
                "setores", h.lista("SELECT coalesce(setor, '-') AS setor, " + campos + base + "GROUP BY 1 ORDER BY 2 DESC", params));
    }
}
