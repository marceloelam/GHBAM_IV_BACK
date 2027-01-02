package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Ouvidoria com os prazos da Lei 13.460/2017. O relato e a identidade nunca vao para o log geral do sistema. */
@ApplicationScoped
public class OuvidoriaService {

    private static final int PRAZO_DIAS = 30;
    private static final List<String> TIPOS = List.of("RECLAMACAO", "DENUNCIA", "SUGESTAO", "ELOGIO", "SOLICITACAO");
    // Sem letras e numeros que se confundem (0/O, 1/I/L): a pessoa copia a chave a mao.
    private static final String LETRAS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom SORTEIO = new SecureRandom();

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
        h.log(ator, "OUVIDORIA", "consultou a manifestação " + (HospDb.sim(m.get("sigilosa")) ? "sigilosa " : "") + m.get("protocolo"), null);
        m.remove("chave_hash");
        m.remove("matricula");
        return m;
    }

    private void tramite(Ator ator, long id, String texto) {
        h.inserir("ouv_tramite", p("idmanifestacao", id, "texto", texto, "por", ator.assinatura()));
    }

    /** O ouvidor registra o que recebeu do cidadao. */
    @Transactional
    public Map<String, Object> registrar(Ator ator, Entrada e) {
        boolean anonima = e.logico("anonima");
        Map<String, Object> r = gravar(ator.unidade(), e.opcao("canal", "Canal", List.of("PRESENCIAL", "TELEFONE", "EMAIL", "URNA", "OUVSUS")), e, ator.assinatura(),
                anonima ? p() : p("nome", e.exigido("nome", "Nome de quem se manifestou", 160), "contato", e.texto("contato", "Contato", 160), "bam", bam(ator, e)));
        h.log(ator, "OUVIDORIA", "recebeu a manifestação " + r.get("protocolo") + " (" + r.get("tipo") + ")", null);
        return r;
    }

    /**
     * Manifestacao do proprio funcionario, em nome dele ou de um paciente. Anonima: nem a matricula nem a assinatura sao
     * gravadas, e o log diz o que aconteceu sem dizer quem foi. Identificada, a identidade fica so na ouvidoria.
     */
    @Transactional
    public Map<String, Object> registrarFuncionario(Ator ator, Entrada e) {
        boolean anonima = e.logico("anonima");
        boolean outro = e.logico("outra_pessoa");
        Map<String, Object> r = gravar(ator.unidade(), "SISTEMA", e, anonima ? "Anônimo" : ator.assinatura(), anonima ? p()
                : p("nome", outro ? e.exigido("nome", "Nome do paciente ou acompanhante", 160) : ator.assinatura(), "contato", e.texto("contato", "Contato", 160),
                        "bam", outro ? bam(ator, e) : null, "matricula", ator.matricula()));
        h.logProtegido(ator.unidade(), "OUVIDORIA", "manifestação " + r.get("protocolo") + " (" + r.get("tipo") + ") recebida de funcionário" + (anonima ? ", anônima" : ""));
        return r;
    }

    /** Pagina publica, sem login: a unidade vem do QR Code ou da escolha da pessoa e precisa existir. */
    @Transactional
    public Map<String, Object> registrarPublica(Entrada e) {
        String pedida = e.exigido("unidade", "Unidade", 25);
        String unidade = unidades().stream().map(u -> texto(u.get("sigla"))).filter(u -> u.equalsIgnoreCase(pedida)).findFirst()
                .orElseThrow(() -> HospErro.invalido("Escolha a unidade."));
        boolean anonima = e.logico("anonima");
        Map<String, Object> r = gravar(unidade, "PORTAL", e, anonima ? "Anônimo" : "Página pública",
                anonima ? p() : p("nome", e.exigido("nome", "Seu nome", 160), "contato", e.texto("contato", "Contato", 160)));
        h.logProtegido(unidade, "OUVIDORIA", "manifestação " + r.get("protocolo") + " (" + r.get("tipo") + ") recebida pela página pública" + (anonima ? ", anônima" : ""));
        return r;
    }

    private Integer bam(Ator ator, Entrada e) {
        Integer bam = e.inteiro("bam", "BAM", 1, Integer.MAX_VALUE);
        if (bam != null) h.paciente(bam, ator);
        return bam;
    }

    private Map<String, Object> gravar(String unidade, String canal, Entrada e, String por, Map<String, Object> identidade) {
        String tipo = e.opcao("tipo", "Tipo", TIPOS);
        String chave = novaChave();
        LocalDate prazo = LocalDate.now().plusDays(PRAZO_DIAS);
        Map<String, Object> campos = p("unidade", unidade, "tipo", tipo, "canal", canal, "anonima", e.logico("anonima"), "sigilosa", e.logico("sigilosa") || "DENUNCIA".equals(tipo),
                "setor", e.texto("setor", "Setor", 80), "assunto", e.exigido("assunto", "Assunto", 160), "relato", e.motivo("relato", "Relato", 10000), "prazo", prazo,
                "recebida_por", por, "chave_hash", resumo(chave));
        campos.putAll(identidade);
        long id = h.inserir("ouv_manifestacao", campos);
        String protocolo = LocalDate.now().getYear() + "-" + String.format("%06d", id);
        h.alterar("ouv_manifestacao", id, p("protocolo", protocolo));
        h.inserir("ouv_tramite", p("idmanifestacao", id, "texto", "Manifestação recebida", "por", por));
        return p("id", id, "protocolo", protocolo, "chave", chave, "prazo", prazo.toString(), "tipo", tipo.toLowerCase(Locale.ROOT));
    }

    static String novaChave() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 12; i++) s.append(i > 0 && i % 4 == 0 ? "-" : "").append(LETRAS.charAt(SORTEIO.nextInt(LETRAS.length())));
        return s.toString();
    }

    /** So o resumo da chave vai ao banco; aceita a chave digitada sem tracos, com espaco ou minuscula. */
    static String resumo(String chave) {
        try {
            byte[] limpa = chave.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "").getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(limpa));
        } catch (NoSuchAlgorithmException impossivel) {
            throw new IllegalStateException(impossivel);
        }
    }

    public List<Map<String, Object>> unidades() {
        return h.lista("SELECT upper(trim(sigla)) AS sigla, max(hospital) AS nome FROM configurarunidade WHERE trim(coalesce(sigla, '')) <> '' GROUP BY 1 ORDER BY 2");
    }

    /** O que quem se manifestou pode ver: situacao, prazo e resposta. O tramite interno e a area nunca saem daqui. */
    private static final String PARA_O_AUTOR = "SELECT protocolo, tipo, assunto, status, prazo, prorrogada_motivo IS NOT NULL AS prorrogada, resposta, recebida_em, respondida_em FROM ouv_manifestacao ";

    @Transactional
    public Map<String, Object> acompanhar(Entrada e) {
        String protocolo = e.exigido("protocolo", "Protocolo", 20);
        Map<String, Object> dono = h.um("SELECT id, unidade, chave_hash FROM ouv_manifestacao WHERE protocolo = :p", "p", protocolo);
        String esperada = dono == null ? "" : texto(dono.get("chave_hash"));
        boolean confere = MessageDigest.isEqual(esperada.getBytes(StandardCharsets.UTF_8), resumo(e.exigido("chave", "Chave", 40)).getBytes(StandardCharsets.UTF_8));
        // Mesma resposta para protocolo inexistente e chave errada.
        if (!confere) throw HospErro.naoEncontrado("Protocolo ou chave não conferem.");
        h.logProtegido(texto(dono.get("unidade")), "OUVIDORIA", "acompanhamento da manifestação " + protocolo + " com a chave");
        return h.um(PARA_O_AUTOR + "WHERE id = :id", "id", dono.get("id"));
    }

    public List<Map<String, Object>> minhas(Ator ator) {
        return h.lista(PARA_O_AUTOR + "WHERE matricula = :m ORDER BY id DESC LIMIT 200", "m", ator.matricula());
    }

    /**
     * O que pede acao na ouvidoria da unidade. Nova e prazo perto somem com a ciencia de cada pessoa; vencida volta no dia
     * seguinte enquanto nao for resolvida. Sem assunto nem setor: quem so e notificado nao ve o conteudo.
     */
    public List<Map<String, Object>> alertas(Ator ator) {
        return h.lista("SELECT x.* FROM (SELECT id, protocolo, tipo, sigilosa, recebida_em, prazo, prazo - current_date AS dias, CASE WHEN prazo < current_date THEN 'VENCIDA' "
                + "WHEN status = 'ENCAMINHADA' AND prazo_area < current_date THEN 'AREA' WHEN prazo <= current_date + 5 THEN 'PRAZO' WHEN status = 'RECEBIDA' AND recebida_por <> :eu THEN 'NOVA' END AS motivo "
                + "FROM ouv_manifestacao WHERE unidade = :un AND status IN ('RECEBIDA','ENCAMINHADA')) x WHERE x.motivo IS NOT NULL AND NOT EXISTS (SELECT 1 FROM ouv_ciencia c WHERE c.idmanifestacao = x.id "
                + "AND c.matricula = :m AND c.motivo = x.motivo AND (x.motivo IN ('NOVA','PRAZO') OR c.em >= current_date)) ORDER BY x.prazo LIMIT 100", "un", ator.unidade(), "m", ator.matricula(), "eu", ator.assinatura());
    }

    @Transactional
    public void ciencia(Ator ator, long id, Entrada e) {
        String motivo = e.opcao("motivo", "Motivo", List.of("NOVA", "PRAZO", "AREA", "VENCIDA"));
        Map<String, Object> m = h.travar("ouv_manifestacao", id, ator);
        h.inserir("ouv_ciencia", p("idmanifestacao", id, "matricula", ator.matricula(), "motivo", motivo));
        h.log(ator, "OUVIDORIA", "deu ciência do alerta (" + motivo.toLowerCase(Locale.ROOT) + ") da manifestação " + m.get("protocolo"), null);
    }

    @Transactional
    public void imprimirLista(Ator ator, Entrada e) {
        h.log(ator, "OUVIDORIA", "imprimiu a relação de manifestações " + ("encerradas".equals(e.texto("aba", "Lista", 20)) ? "encerradas" : "em andamento")
                + " (" + e.inteiroExigido("total", "Total", 0, 100000) + ")", null);
    }

    @Transactional
    public Map<String, Object> agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> m = h.travar("ouv_manifestacao", id, ator);
        String status = texto(m.get("status"));
        if ("imprimir".equals(acao)) {
            h.log(ator, "OUVIDORIA", "imprimiu a manifestação " + m.get("protocolo"), null);
            return p("ok", true);
        }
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
        m.remove("chave_hash");
        m.remove("matricula");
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
