package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import br.com.iv.dto.PedidoResultadoLaboratorioDto;
import br.com.iv.dto.PedidoResultadoLaboratorioItemDto;
import br.com.iv.service.PedidoResultadoLaboratorioService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Resultados que chegam direto do analisador. Nada vai para o prontuario sem a liberacao do laboratorio. */
@ApplicationScoped
public class LabInterfaceService {

    private static final int TAMANHO_MAXIMO = 2_000_000;

    @Inject
    HospDb h;

    @Inject
    PedidoResultadoLaboratorioService resultados;

    static String hash(String texto) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String novaChave() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    // ---- Aparelhos ----

    public List<Map<String, Object>> aparelhos(Ator ator) {
        List<Map<String, Object>> lista = h.lista("SELECT id, nome, fabricante, modelo, protocolo, ativo, ultimo_contato FROM labi_aparelho "
                + "WHERE unidade = :un ORDER BY ativo DESC, nome", "un", ator.unidade());
        lista.forEach(a -> a.put("exames", h.lista("SELECT id, codigo, nome_exame, loinc, unidade_medida, referencia, critico_min, critico_max, fator, casas "
                + "FROM labi_exame WHERE idaparelho = :id ORDER BY nome_exame", "id", longo(a.get("id")))));
        return lista;
    }

    /** A chave so aparece nesta resposta; no banco fica o resumo dela. */
    @Transactional
    public Map<String, Object> salvarAparelho(Ator ator, Entrada e) {
        Map<String, Object> campos = p("nome", e.exigido("nome", "Nome do aparelho", 80), "fabricante", e.texto("fabricante", "Fabricante", 80),
                "modelo", e.texto("modelo", "Modelo", 80), "protocolo", e.opcao("protocolo", "Protocolo", List.of("HL7", "ASTM")));
        if (e.tem("id")) {
            long id = e.id("id", "Aparelho");
            h.travar("labi_aparelho", id, ator);
            campos.put("ativo", e.logico("ativo"));
            h.alterar("labi_aparelho", id, campos);
            h.log(ator, "LABORATORIO", "alterou o aparelho " + campos.get("nome"), null);
            return p("id", id);
        }
        String chave = novaChave();
        campos.putAll(p("unidade", ator.unidade(), "chave_hash", hash(chave), "criado_por", ator.assinatura()));
        Long id = h.inserir("labi_aparelho", campos);
        h.log(ator, "LABORATORIO", "cadastrou o aparelho " + campos.get("nome"), null);
        return p("id", id, "chave", chave);
    }

    @Transactional
    public Map<String, Object> trocarChave(Ator ator, long id) {
        Map<String, Object> a = h.travar("labi_aparelho", id, ator);
        String chave = novaChave();
        h.alterar("labi_aparelho", id, p("chave_hash", hash(chave)));
        h.log(ator, "LABORATORIO", "gerou nova chave para o aparelho " + a.get("nome"), null);
        return p("id", id, "chave", chave);
    }

    @Transactional
    public void salvarExame(Ator ator, long idaparelho, Entrada e) {
        Map<String, Object> a = h.travar("labi_aparelho", idaparelho, ator);
        String codigo = e.exigido("codigo", "Código no aparelho", 60);
        BigDecimal fator = e.numero("fator", "Fator de conversão", "0.000001", "1000000");
        if (fator != null && fator.compareTo(BigDecimal.ONE) != 0 && !e.tem("unidade_medida")) {
            throw HospErro.invalido("Com fator de conversão, informe a unidade de medida do valor já convertido.");
        }
        h.executar("INSERT INTO labi_exame (idaparelho, codigo, nome_exame, loinc, unidade_medida, referencia, critico_min, critico_max, fator, casas) "
                + "VALUES (:ap, :cod, :nome, :loinc, :um, :refe, :cmin, :cmax, :fator, :casas) ON CONFLICT (idaparelho, codigo) DO UPDATE SET "
                + "nome_exame = EXCLUDED.nome_exame, loinc = EXCLUDED.loinc, unidade_medida = EXCLUDED.unidade_medida, referencia = EXCLUDED.referencia, "
                + "critico_min = EXCLUDED.critico_min, critico_max = EXCLUDED.critico_max, fator = EXCLUDED.fator, casas = EXCLUDED.casas",
                "ap", idaparelho, "cod", codigo, "nome", e.exigido("nome_exame", "Nome do exame", 120), "loinc", e.texto("loinc", "LOINC", 30),
                "um", e.texto("unidade_medida", "Unidade de medida", 50), "refe", e.texto("referencia", "Valor de referência", 120),
                "cmin", e.numero("critico_min", "Crítico mínimo", "-999999", "9999999"), "cmax", e.numero("critico_max", "Crítico máximo", "-999999", "9999999"),
                "fator", fator == null ? BigDecimal.ONE : fator, "casas", e.inteiro("casas", "Casas decimais", 0, 6));
        h.log(ator, "LABORATORIO", "definiu o exame " + codigo + " no aparelho " + a.get("nome"), null);
        // Resultados que estavam parados por falta do cadastro passam a ter nome e limites.
        for (Map<String, Object> r : h.lista("SELECT id, valor_bruto, sinal, unidade_medida, referencia FROM labi_resultado "
                + "WHERE idaparelho = :ap AND codigo_exame = :cod AND status = 'RECEBIDO'", "ap", idaparelho, "cod", codigo)) {
            h.alterar("labi_resultado", longo(r.get("id")), traduzir(idaparelho, codigo, texto(r.get("valor_bruto")), texto(r.get("unidade_medida")), texto(r.get("referencia"))));
        }
    }

    // ---- Amostras ----

    @Transactional
    public Map<String, Object> novaAmostra(Ator ator, Entrada e) {
        Map<String, Object> campos = h.camposPaciente(e, ator);
        campos.putAll(p("material", e.exigido("material", "Material", 60), "setor", e.texto("setor", "Setor", 25),
                "medico", e.texto("medico", "Médico solicitante", 65), "crm", e.texto("crm", "CRM", 25),
                "coletado_em", e.momento("coletado_em", "Hora da coleta"), "coletado_por", ator.assinatura()));
        long id = h.inserir("labi_amostra", campos);
        String codigo = codigoAmostra(id);
        h.alterar("labi_amostra", id, p("codigo", codigo));
        h.log(ator, "LABORATORIO", "registrou a amostra " + codigo + " (" + campos.get("material") + ")", campos.get("bam"));
        campos.putAll(p("id", id, "codigo", codigo));
        return campos;
    }

    /** So numeros, com digito verificador: todo analisador le e erro de digitacao nao cai em outro paciente. */
    static String codigoAmostra(long id) {
        String base = String.format("%09d", id);
        int soma = 0;
        for (int i = 0; i < base.length(); i++) soma += (base.charAt(i) - '0') * (i % 2 == 0 ? 3 : 1);
        return base + (10 - soma % 10) % 10;
    }

    public List<Map<String, Object>> amostras(Ator ator) {
        return h.lista("SELECT a.id, a.codigo, a.bam, a.paciente, a.material, a.setor, a.coletado_em, a.coletado_por, a.recusada_motivo, "
                + "(SELECT count(*) FROM labi_resultado r WHERE r.idamostra = a.id AND r.status <> 'REJEITADO') AS resultados FROM labi_amostra a "
                + "WHERE a.unidade = :un AND a.coletado_em > now() - interval '3 days' ORDER BY a.id DESC LIMIT 300", "un", ator.unidade());
    }

    @Transactional
    public void recusarAmostra(Ator ator, long id, Entrada e) {
        Map<String, Object> a = h.travar("labi_amostra", id, ator);
        String motivo = e.motivo("motivo", "Motivo da recusa", 300);
        h.alterar("labi_amostra", id, p("recusada_motivo", motivo));
        h.log(ator, "LABORATORIO", "recusou a amostra " + a.get("codigo") + ": " + motivo, a.get("bam"));
    }

    // ---- Recebimento (gateway do aparelho, sem sessao) ----

    public Map<String, Object> autenticar(String chave) {
        if (chave == null || chave.length() < 20) return null;
        return h.um("SELECT id, unidade, nome, protocolo FROM labi_aparelho WHERE chave_hash = :c AND ativo", "c", hash(chave.trim()));
    }

    @Transactional
    public int receber(Map<String, Object> aparelho, String bruto) {
        if (bruto == null || bruto.isBlank()) throw HospErro.invalido("Mensagem vazia.");
        if (bruto.length() > TAMANHO_MAXIMO) throw HospErro.invalido("Mensagem maior que o permitido.");
        long ap = longo(aparelho.get("id"));
        List<LabMensagem.Resultado> lidos;
        try {
            lidos = LabMensagem.ler(texto(aparelho.get("protocolo")), bruto);
        } catch (IllegalArgumentException e) {
            throw HospErro.invalido(e.getMessage());
        }
        h.executar("UPDATE labi_aparelho SET ultimo_contato = now() WHERE id = :id", "id", ap);
        // O aparelho reenvia quando perde a confirmacao: a mesma mensagem entra uma vez so.
        Map<String, Object> msg = h.um("INSERT INTO labi_mensagem (idaparelho, hash, bruto, resultados) VALUES (:ap, :hash, :bruto, :n) "
                + "ON CONFLICT (idaparelho, hash) DO NOTHING RETURNING id", "ap", ap, "hash", hash(bruto), "bruto", bruto.replace("\u0000", ""), "n", lidos.size());
        if (msg == null) return 0;
        String unidade = texto(aparelho.get("unidade"));
        for (LabMensagem.Resultado r : lidos) {
            Map<String, Object> amostra = h.um("SELECT id FROM labi_amostra WHERE unidade = :un AND codigo = :c AND recusada_motivo IS NULL", "un", unidade, "c", r.amostra());
            Map<String, Object> campos = p("unidade", unidade, "idmensagem", longo(msg.get("id")), "idaparelho", ap,
                    "idamostra", amostra == null ? null : longo(amostra.get("id")), "codigo_amostra", cortar(r.amostra(), 60),
                    "codigo_exame", cortar(r.exame(), 60), "valor_bruto", cortar(r.valor(), 120), "sinal", cortar(r.sinal(), 20));
            campos.putAll(traduzir(ap, cortar(r.exame(), 60), cortar(r.valor(), 120), r.unidade(), r.referencia()));
            h.inserir("labi_resultado", campos);
        }
        return lidos.size();
    }

    private Map<String, Object> traduzir(long aparelho, String codigo, String bruto, String unidade, String referencia) {
        Map<String, Object> ex = h.um("SELECT * FROM labi_exame WHERE idaparelho = :ap AND codigo = :c", "ap", aparelho, "c", codigo);
        if (ex == null) {
            return p("nome_exame", null, "loinc", null, "valor", cortar(bruto, 60), "unidade_medida", cortar(unidade, 50), "referencia", cortar(referencia, 120), "critico", false);
        }
        BigDecimal numero = numero(bruto);
        String valor = bruto;
        boolean critico = false;
        // Valor convertido nao pode sair com a unidade nem com a referencia originais do aparelho.
        boolean convertido = ((BigDecimal) ex.get("fator")).compareTo(BigDecimal.ONE) != 0;
        if (numero != null) {
            numero = numero.multiply((BigDecimal) ex.get("fator"));
            if (ex.get("casas") != null) numero = numero.setScale(inteiro(ex.get("casas")), RoundingMode.HALF_UP);
            else numero = numero.stripTrailingZeros();
            valor = numero.toPlainString();
            critico = ex.get("critico_min") != null && numero.compareTo((BigDecimal) ex.get("critico_min")) < 0
                    || ex.get("critico_max") != null && numero.compareTo((BigDecimal) ex.get("critico_max")) > 0;
        }
        return p("nome_exame", ex.get("nome_exame"), "loinc", ex.get("loinc"), "valor", cortar(valor, 60),
                "unidade_medida", ex.get("unidade_medida") != null ? ex.get("unidade_medida") : convertido ? null : cortar(unidade, 50),
                "referencia", ex.get("referencia") != null ? ex.get("referencia") : convertido ? null : cortar(referencia, 120), "critico", critico);
    }

    /** Numero puro; "<0,5", ">1000" e texto ficam como vieram. */
    private static BigDecimal numero(String v) {
        try {
            return new BigDecimal(v.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String cortar(String v, int maximo) {
        if (v == null || v.isBlank()) return null;
        String t = v.trim();
        return t.length() > maximo ? t.substring(0, maximo) : t;
    }

    // ---- Conferencia ----

    public List<Map<String, Object>> fila(Ator ator) {
        return h.lista("SELECT r.id, r.idamostra, r.codigo_amostra, r.codigo_exame, r.nome_exame, r.valor, r.valor_bruto, r.unidade_medida, r.referencia, "
                + "r.sinal, r.critico, r.recebido_em, ap.nome AS aparelho, r.idaparelho, a.bam, a.paciente, a.material, a.setor, "
                + "(SELECT x.valor || ' em ' || to_char(x.decidido_em, 'DD-MM-YYYY') FROM labi_resultado x JOIN labi_amostra xa ON xa.id = x.idamostra "
                + "WHERE xa.idpaciente = a.idpaciente AND x.nome_exame = r.nome_exame AND x.status = 'LIBERADO' ORDER BY x.decidido_em DESC LIMIT 1) AS anterior "
                + "FROM labi_resultado r JOIN labi_aparelho ap ON ap.id = r.idaparelho LEFT JOIN labi_amostra a ON a.id = r.idamostra "
                + "WHERE r.unidade = :un AND r.status = 'RECEBIDO' ORDER BY r.critico DESC, r.recebido_em, r.id LIMIT 1000", "un", ator.unidade());
    }

    /** Resultado que chegou sem etiqueta reconhecida: o laboratorio diz de qual amostra e. */
    @Transactional
    public void vincular(Ator ator, Entrada e) {
        String codigoAtual = e.exigido("codigo_amostra", "Código recebido", 60);
        String codigo = e.exigido("codigo", "Código da amostra", 20);
        Map<String, Object> a = h.um("SELECT id, bam FROM labi_amostra WHERE unidade = :un AND codigo = :c AND recusada_motivo IS NULL", "un", ator.unidade(), "c", codigo);
        if (a == null) throw HospErro.naoEncontrado("Amostra " + codigo + " não encontrada ou recusada.");
        int n = h.executar("UPDATE labi_resultado SET idamostra = :id WHERE unidade = :un AND codigo_amostra = :atual AND idamostra IS NULL AND status = 'RECEBIDO'",
                "id", longo(a.get("id")), "un", ator.unidade(), "atual", codigoAtual);
        if (n == 0) throw HospErro.conflito("Não há resultado pendente com esse código.");
        h.log(ator, "LABORATORIO", "vinculou " + n + " resultado(s) do código " + codigoAtual + " à amostra " + codigo, a.get("bam"));
    }

    @Transactional
    public void rejeitar(Ator ator, Entrada e) {
        String motivo = e.motivo("motivo", "Motivo", 300);
        int n = 0;
        for (String id : e.textos("ids")) {
            Map<String, Object> r = h.travar("labi_resultado", Long.parseLong(id), ator);
            if (!"RECEBIDO".equals(r.get("status"))) throw HospErro.conflito("Um dos resultados já foi decidido. Atualize a tela.");
            h.alterar("labi_resultado", longo(r.get("id")), p("status", "REJEITADO", "motivo", motivo, "decidido_em", java.time.LocalDateTime.now().withNano(0), "decidido_por", ator.assinatura()));
            n++;
        }
        if (n == 0) throw HospErro.invalido("Escolha os resultados.");
        h.log(ator, "LABORATORIO", "rejeitou " + n + " resultado(s) do aparelho: " + motivo, null);
    }

    /** Libera o laudo da amostra pelo mesmo caminho do laudo em PDF (prontuario, resultado critico, vigilancia e RNDS). */
    @Transactional
    public Map<String, Object> liberar(Ator ator, long idamostra, Entrada e) {
        Map<String, Object> a = h.travar("labi_amostra", idamostra, ator);
        if (a.get("recusada_motivo") != null) throw HospErro.conflito("Amostra recusada: " + a.get("recusada_motivo"));
        List<String> ids = e.textos("ids");
        if (ids.isEmpty()) throw HospErro.invalido("Escolha os resultados a liberar.");
        List<Map<String, Object>> itens = new ArrayList<>();
        List<String> avisos = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> r = h.travar("labi_resultado", Long.parseLong(id), ator);
            if (!"RECEBIDO".equals(r.get("status")) || longo(r.get("idamostra")) != idamostra) {
                throw HospErro.conflito("Um dos resultados já foi decidido ou é de outra amostra. Atualize a tela.");
            }
            if (r.get("nome_exame") == null) throw HospErro.conflito("O exame " + r.get("codigo_exame") + " ainda não tem nome no cadastro do aparelho.");
            if (itens.stream().anyMatch(i -> i.get("nome_exame").equals(r.get("nome_exame")))) {
                throw HospErro.conflito("Há dois resultados de " + r.get("nome_exame") + ": escolha um e rejeite o outro.");
            }
            if (HospDb.sim(r.get("critico"))) {
                avisos.add("Valor crítico: " + r.get("nome_exame") + " " + r.get("valor") + ". Comunique o médico e registre com quem falou.");
            }
            itens.add(r);
        }
        String justificativa = e.assumir(avisos);
        PedidoResultadoLaboratorioDto dto = new PedidoResultadoLaboratorioDto();
        dto.setMedico(a.get("medico") == null ? "" : texto(a.get("medico")));
        dto.setCrm(a.get("crm") == null ? "" : texto(a.get("crm")));
        dto.setSetor(texto(a.get("setor")));
        dto.setLocal("");
        dto.setBam(inteiro(a.get("bam")));
        dto.setUnidade(ator.unidade());
        dto.setDescricao("LABORATORIO");
        dto.setAmostraBiologica(texto(a.get("material")));
        dto.setDataColeta(texto(a.get("coletado_em")).substring(0, 10));
        dto.setGrupopedidos(itens.stream().map(i -> texto(i.get("nome_exame"))).reduce((x, y) -> x + ", " + y).orElse(""));
        dto.setItens(itens.stream().map(LabInterfaceService::item).toList());
        dto.setArquivo(Base64.getEncoder().encodeToString(LaudoPdf.gerar(ator, a, itens)));
        int laudo = resultados.salvarPedidoResultadoLaboratorio(dto).getIdPedidoResultado();
        for (Map<String, Object> i : itens) {
            h.alterar("labi_resultado", longo(i.get("id")), p("status", "LIBERADO", "decidido_em", java.time.LocalDateTime.now().withNano(0),
                    "decidido_por", ator.assinatura(), "motivo", justificativa == null ? null : cortar(justificativa, 300), "idpedidoresultado", laudo));
        }
        h.log(ator, "LABORATORIO", "liberou o laudo " + laudo + " da amostra " + a.get("codigo") + " (" + itens.size() + " exame(s))"
                + (justificativa == null ? "" : ". " + justificativa), a.get("bam"));
        return p("laudo", laudo);
    }

    private static PedidoResultadoLaboratorioItemDto item(Map<String, Object> r) {
        PedidoResultadoLaboratorioItemDto i = new PedidoResultadoLaboratorioItemDto();
        i.setNomeExame(texto(r.get("nome_exame")));
        i.setCodigoLoinc(r.get("loinc") == null ? null : texto(r.get("loinc")));
        i.setValor(texto(r.get("valor")));
        i.setUnidadeMedida(r.get("unidade_medida") == null ? null : texto(r.get("unidade_medida")));
        i.setReferenciaValor(r.get("referencia") == null ? null : texto(r.get("referencia")));
        return i;
    }

    static String dataHoraBr(Object iso) {
        String v = texto(iso);
        if (v.length() < 16) return v;
        return LocalDate.parse(v.substring(0, 10)).format(DateTimeFormatter.ofPattern("dd-MM-yyyy")) + " " + LocalTime.parse(v.substring(11)).format(DateTimeFormatter.ofPattern("HH:mm"));
    }
}
