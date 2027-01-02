package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Acompanhamento do que foi pedido fora (SISREG, SER, central estadual). O envio e feito no sistema do regulador,
 * que nao oferece integracao aberta; aqui fica o controle do pedido, do retorno e da data.
 */
@ApplicationScoped
public class RegulacaoExternaService {

    private static final List<String> STATUS = List.of("A_ENVIAR", "ENVIADA", "DEVOLVIDA", "AUTORIZADA", "AGENDADA", "NEGADA", "REALIZADA", "FALTOU", "CANCELADA");
    private static final List<String> FINAIS = List.of("NEGADA", "REALIZADA", "FALTOU", "CANCELADA");

    @Inject
    HospDb h;

    public List<Map<String, Object>> lista(Ator ator) {
        return h.lista("SELECT s.*, CAST(extract(epoch FROM now() - s.criado_em) / 86400 AS int) AS dias, "
                + "s.status IN ('AGENDADA','AUTORIZADA') AND s.agendado_para < now() AS passou_da_data FROM regx_solicitacao s "
                + "WHERE unidade = :un AND (status NOT IN ('NEGADA','REALIZADA','FALTOU','CANCELADA') OR atualizado_em > now() - interval '90 days') "
                + "ORDER BY CASE prioridade WHEN 'VERMELHO' THEN 0 WHEN 'AMARELO' THEN 1 WHEN 'VERDE' THEN 2 ELSE 3 END, criado_em LIMIT 2000", "un", ator.unidade());
    }

    public List<Map<String, Object>> eventos(Ator ator, long id) {
        return h.lista("SELECT e.* FROM regx_evento e JOIN regx_solicitacao s ON s.id = e.idsolicitacao WHERE s.id = :id AND s.unidade = :un ORDER BY e.id", "id", id, "un", ator.unidade());
    }

    private void evento(Ator ator, long id, String status, String texto) {
        h.inserir("regx_evento", p("idsolicitacao", id, "status", status, "texto", texto, "por", ator.assinatura()));
    }

    @Transactional
    public void criar(Ator ator, Entrada e) {
        Map<String, Object> c = h.camposPaciente(e, ator);
        String proc = e.exigido("procedimento", "O que está sendo pedido", 200);
        if (h.contar("SELECT count(*) FROM regx_solicitacao WHERE unidade = :un AND idpaciente = :p AND upper(procedimento) = upper(:proc) "
                + "AND status NOT IN ('NEGADA','REALIZADA','FALTOU','CANCELADA')", "un", ator.unidade(), "p", c.get("idpaciente"), "proc", proc) > 0) {
            e.assumir(List.of("Este paciente já tem um pedido aberto de " + proc + "."));
        }
        c.putAll(p("tipo", e.opcao("tipo", "Tipo", List.of("INTERNACAO", "TRANSFERENCIA", "CONSULTA", "EXAME", "PROCEDIMENTO")), "sistema", e.exigido("sistema", "Sistema regulador", 20).toUpperCase(),
                "procedimento", proc, "sigtap", e.texto("sigtap", "SIGTAP", 10), "cid", e.exigido("cid", "CID", 8).toUpperCase(),
                "prioridade", e.opcao("prioridade", "Prioridade", List.of("VERMELHO", "AMARELO", "VERDE", "AZUL")), "justificativa", e.motivo("quadro", "Quadro clínico", 2000), "criado_por", ator.assinatura()));
        long id = h.inserir("regx_solicitacao", c);
        evento(ator, id, "A_ENVIAR", "Pedido registrado");
        h.log(ator, "REGULACAO EXTERNA", "registrou pedido de " + proc + " para " + c.get("sistema"), c.get("bam"));
    }

    @Transactional
    public void atualizar(Ator ator, long id, Entrada e) {
        Map<String, Object> s = h.travar("regx_solicitacao", id, ator);
        if (FINAIS.contains(texto(s.get("status")))) throw HospErro.conflito("Pedido já encerrado.");
        String status = e.opcao("status", "Situação", STATUS);
        String codigo = e.texto("codigo_externo", "Código no regulador", 40);
        Map<String, Object> c = p("status", status, "atualizado_em", LocalDateTime.now().withNano(0));
        if (codigo != null) {
            if (h.contar("SELECT count(*) FROM regx_solicitacao WHERE unidade = :un AND sistema = :s AND codigo_externo = :c AND id <> :id",
                    "un", ator.unidade(), "s", s.get("sistema"), "c", codigo, "id", id) > 0) throw HospErro.conflito("O código " + codigo + " já está em outro pedido.");
            c.put("codigo_externo", codigo);
        } else if ("ENVIADA".equals(status) && s.get("codigo_externo") == null) {
            throw HospErro.invalido("Informe o código que o regulador gerou.");
        }
        LocalDateTime ag = e.dataHora("agendado_para", "Data agendada");
        if ("AGENDADA".equals(status) && ag == null) throw HospErro.invalido("Informe: Data agendada.");
        if (ag != null) c.put("agendado_para", ag);
        if (e.tem("local_execucao")) c.put("local_execucao", e.texto("local_execucao", "Local", 160));
        if (e.tem("chave")) c.put("chave", e.texto("chave", "Chave de autorização", 40));
        String texto = List.of("DEVOLVIDA", "NEGADA", "CANCELADA").contains(status) ? e.motivo("texto", "Motivo", 1000) : e.texto("texto", "Observação", 1000);
        h.alterar("regx_solicitacao", id, c);
        evento(ator, id, status, texto);
        h.log(ator, "REGULACAO EXTERNA", "mudou o pedido " + id + " para " + status, s.get("bam"));
    }

    /** Planilha exportada do regulador, ja lida pela tela: casa pelo codigo e devolve o que nao encontrou. */
    @Transactional
    public Map<String, Object> importar(Ator ator, Entrada e) {
        String sistema = e.exigido("sistema", "Sistema regulador", 20).toUpperCase();
        List<Entrada> linhas = e.lista("linhas");
        if (linhas.isEmpty() || linhas.size() > 5000) throw HospErro.invalido("A planilha precisa ter de 1 a 5.000 linhas.");
        int mudou = 0;
        int iguais = 0;
        List<String> fora = new ArrayList<>();
        for (Entrada l : linhas) {
            String codigo = l.exigido("codigo", "Código", 40);
            String status = l.opcao("status", "Situação do código " + codigo, STATUS);
            Map<String, Object> s = h.um("SELECT * FROM regx_solicitacao WHERE unidade = :un AND sistema = :s AND codigo_externo = :c FOR UPDATE", "un", ator.unidade(), "s", sistema, "c", codigo);
            if (s == null) {
                fora.add(codigo);
                continue;
            }
            LocalDateTime ag = l.dataHora("agendado_para", "Data do código " + codigo);
            boolean mesmaData = ag == null || s.get("agendado_para") != null && ag.equals(LocalDateTime.parse(texto(s.get("agendado_para"))));
            if (status.equals(s.get("status")) && mesmaData || FINAIS.contains(texto(s.get("status")))) {
                iguais++;
                continue;
            }
            Map<String, Object> c = p("status", status, "atualizado_em", LocalDateTime.now().withNano(0));
            if (ag != null) c.put("agendado_para", ag);
            if (l.tem("local")) c.put("local_execucao", l.texto("local", "Local", 160));
            h.alterar("regx_solicitacao", longo(s.get("id")), c);
            evento(ator, longo(s.get("id")), status, "Planilha do regulador");
            mudou++;
        }
        h.log(ator, "REGULACAO EXTERNA", "importou a planilha do " + sistema + ": " + mudou + " pedido(s) atualizados", null);
        return p("atualizados", mudou, "iguais", iguais, "nao_encontrados", fora);
    }
}
