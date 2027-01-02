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
import java.util.List;
import java.util.Map;

/** Ouvidoria com os prazos da Lei 13.460/2017. O relato e a identidade nunca vao para o log geral do sistema. */
@ApplicationScoped
public class OuvidoriaService {

    private static final int PRAZO_DIAS = 30;

    @Inject
    HospDb h;

    public List<Map<String, Object>> lista(Ator ator) {
        return h.lista("SELECT id, protocolo, tipo, canal, anonima, sigilosa, setor, assunto, status, prazo, prazo_area, encaminhada_para, prorrogada_motivo, procedente, satisfacao, recebida_em, respondida_em, "
                + "status IN ('RECEBIDA','ENCAMINHADA') AND prazo < current_date AS vencida, prazo - current_date AS dias_restantes FROM ouv_manifestacao WHERE unidade = :un "
                + "AND (status IN ('RECEBIDA','ENCAMINHADA') OR recebida_em > now() - interval '365 days') ORDER BY CASE WHEN status IN ('RECEBIDA','ENCAMINHADA') THEN 0 ELSE 1 END, prazo LIMIT 2000", "un", ator.unidade());
    }

    @Transactional
    public Map<String, Object> detalhe(Ator ator, long id) {
        Map<String, Object> m = h.travar("ouv_manifestacao", id, ator);
        m.put("tramites", h.lista("SELECT * FROM ouv_tramite WHERE idmanifestacao = :id ORDER BY id", "id", id));
        // Quem abriu uma manifestacao sigilosa fica registrado (sem o conteudo).
        if (HospDb.sim(m.get("sigilosa"))) h.log(ator, "OUVIDORIA", "consultou a manifestação sigilosa " + m.get("protocolo"), null);
        return m;
    }

    private void tramite(Ator ator, long id, String texto) {
        h.inserir("ouv_tramite", p("idmanifestacao", id, "texto", texto, "por", ator.assinatura()));
    }

    @Transactional
    public Map<String, Object> registrar(Ator ator, Entrada e) {
        boolean anonima = e.logico("anonima");
        String tipo = e.opcao("tipo", "Tipo", List.of("RECLAMACAO", "DENUNCIA", "SUGESTAO", "ELOGIO", "SOLICITACAO"));
        Integer bam = anonima ? null : e.inteiro("bam", "BAM", 1, Integer.MAX_VALUE);
        if (bam != null) h.paciente(bam, ator);
        long id = h.inserir("ouv_manifestacao", p("unidade", ator.unidade(), "tipo", tipo, "canal", e.opcao("canal", "Canal", List.of("PRESENCIAL", "TELEFONE", "EMAIL", "URNA", "OUVSUS")),
                "anonima", anonima, "sigilosa", e.logico("sigilosa") || "DENUNCIA".equals(tipo), "nome", anonima ? null : e.exigido("nome", "Nome de quem se manifestou", 160),
                "contato", anonima ? null : e.texto("contato", "Contato", 160), "bam", bam, "setor", e.texto("setor", "Setor", 80), "assunto", e.exigido("assunto", "Assunto", 160),
                "relato", e.motivo("relato", "Relato", 10000), "prazo", LocalDate.now().plusDays(PRAZO_DIAS), "recebida_por", ator.assinatura()));
        String protocolo = LocalDate.now().getYear() + "-" + String.format("%06d", id);
        h.alterar("ouv_manifestacao", id, p("protocolo", protocolo));
        tramite(ator, id, "Manifestação recebida");
        h.log(ator, "OUVIDORIA", "recebeu a manifestação " + protocolo + " (" + tipo.toLowerCase() + ")", null);
        return p("id", id, "protocolo", protocolo, "prazo", LocalDate.now().plusDays(PRAZO_DIAS).toString());
    }

    @Transactional
    public Map<String, Object> agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> m = h.travar("ouv_manifestacao", id, ator);
        String status = texto(m.get("status"));
        boolean aberta = List.of("RECEBIDA", "ENCAMINHADA").contains(status);
        if (!aberta && !"satisfacao".equals(acao)) throw HospErro.conflito("Manifestação já encerrada.");
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        switch (acao) {
            case "encaminhar" -> {
                String area = e.exigido("encaminhada_para", "Área responsável", 160);
                h.alterar("ouv_manifestacao", id, p("status", "ENCAMINHADA", "encaminhada_para", area, "prazo_area", LocalDate.now().plusDays(20)));
                tramite(ator, id, "Encaminhada para " + area + (e.tem("texto") ? ": " + e.texto("texto", "Observação", 2000) : ""));
            }
            case "tramitar" -> tramite(ator, id, e.motivo("texto", "Andamento", 5000));
            case "prorrogar" -> {
                if (m.get("prorrogada_motivo") != null) throw HospErro.conflito("O prazo só pode ser prorrogado uma vez.");
                String motivo = e.motivo("motivo", "Justificativa da prorrogação", 500);
                h.alterar("ouv_manifestacao", id, p("prazo", LocalDate.parse(texto(m.get("prazo"))).plusDays(PRAZO_DIAS), "prorrogada_motivo", motivo));
                tramite(ator, id, "Prazo prorrogado por 30 dias: " + motivo);
            }
            case "responder" -> {
                h.alterar("ouv_manifestacao", id, p("status", "RESPONDIDA", "resposta", e.motivo("resposta", "Resposta", 10000), "procedente", e.logicoLivre("procedente"),
                        "respondida_em", agora, "respondida_por", ator.assinatura()));
                tramite(ator, id, "Resposta final registrada");
            }
            case "arquivar" -> {
                String motivo = e.motivo("motivo", "Motivo do arquivamento", 500);
                h.alterar("ouv_manifestacao", id, p("status", "ARQUIVADA", "resposta", motivo, "respondida_em", agora, "respondida_por", ator.assinatura()));
                tramite(ator, id, "Arquivada: " + motivo);
            }
            case "satisfacao" -> {
                if (!"RESPONDIDA".equals(status)) throw HospErro.conflito("A avaliação é feita depois da resposta.");
                h.alterar("ouv_manifestacao", id, p("satisfacao", e.inteiroExigido("satisfacao", "Satisfação", 1, 5)));
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        h.log(ator, "OUVIDORIA", acao + " a manifestação " + m.get("protocolo"), null);
        m = h.travar("ouv_manifestacao", id, ator);
        m.put("tramites", h.lista("SELECT * FROM ouv_tramite WHERE idmanifestacao = :id ORDER BY id", "id", id));
        return m;
    }

    @Transactional
    public void pesquisar(Ator ator, Entrada e) {
        h.inserir("ouv_pesquisa", p("unidade", ator.unidade(), "nota", e.inteiroExigido("nota", "Nota", 0, 10), "setor", e.texto("setor", "Setor", 80),
                "comentario", e.texto("comentario", "Comentário", 500), "por", ator.assinatura()));
        h.log(ator, "OUVIDORIA", "registrou uma pesquisa de satisfação", null);
    }

    public Map<String, Object> indicadores(Ator ator, LocalDate de, LocalDate ate) {
        Object[] x = { "un", ator.unidade(), "de", de.atStartOfDay(), "ate", ate.plusDays(1).atStartOfDay() };
        String filtro = " FROM ouv_manifestacao WHERE unidade = :un AND recebida_em >= :de AND recebida_em < :ate ";
        Map<String, Object> nps = h.um("SELECT count(*) AS respostas, count(*) FILTER (WHERE nota >= 9) AS promotores, count(*) FILTER (WHERE nota <= 6) AS detratores "
                + "FROM ouv_pesquisa WHERE unidade = :un AND em >= :de AND em < :ate", x);
        int total = inteiro(nps.get("respostas"));
        nps.put("nps", total == 0 ? null : Math.round((inteiro(nps.get("promotores")) - inteiro(nps.get("detratores"))) * 100.0 / total));
        return p("geral", h.um("SELECT count(*) AS total, count(*) FILTER (WHERE status = 'RESPONDIDA') AS respondidas, count(*) FILTER (WHERE status = 'RESPONDIDA' AND CAST(respondida_em AS date) <= prazo) AS no_prazo, "
                + "round(CAST(avg(extract(epoch FROM respondida_em - recebida_em) / 86400) FILTER (WHERE status = 'RESPONDIDA') AS numeric), 1) AS dias_resposta, round(avg(satisfacao), 1) AS satisfacao" + filtro, x),
                "tipos", h.lista("SELECT tipo, count(*) AS total" + filtro + "GROUP BY 1 ORDER BY 2 DESC", x),
                "setores", h.lista("SELECT coalesce(setor, 'Não informado') AS setor, count(*) AS total, count(*) FILTER (WHERE tipo IN ('RECLAMACAO','DENUNCIA')) AS reclamacoes" + filtro + "GROUP BY 1 ORDER BY 3 DESC, 2 DESC LIMIT 20", x),
                "nps", nps);
    }
}
