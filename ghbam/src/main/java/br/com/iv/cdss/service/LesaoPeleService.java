package br.com.iv.cdss.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import br.com.iv.cdss.dto.LesaoPeleRequest;
import br.com.iv.cdss.entity.LesaoPeleAvaliacao;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/** Feridas e lesao por pressao por internacao, com historico de avaliacoes. */
@ApplicationScoped
public class LesaoPeleService {
    static final Set<String> TIPOS = Set.of("LPP", "FERIDA_OPERATORIA", "ULCERA_VENOSA", "ULCERA_ARTERIAL",
            "PE_DIABETICO", "QUEIMADURA", "LESAO_FRICCAO", "DERMATITE_UMIDADE", "OUTRA");
    /** Classificacao NPIAP, usada somente para lesao por pressao. */
    static final Set<String> ESTAGIOS = Set.of("1", "2", "3", "4", "NAO_CLASSIFICAVEL", "TISSULAR_PROFUNDA");
    private static final BigDecimal MEDIDA_MAXIMA = new BigDecimal("200");

    @Inject
    PlantaoEnfermagemService plantaoService;

    @Transactional
    public Map<String, Object> avaliar(LesaoPeleRequest request, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        if (request == null || request.getIdbam() == null) {
            throw new IllegalArgumentException("Informe o leito (BAM).");
        }
        Integer idpaciente = plantaoService.internadoNaUnidade(request.getIdbam(), usuario.unidade());
        if (idpaciente == null) {
            throw new IllegalArgumentException("Este BAM nao esta internado na sua unidade.");
        }

        LesaoPeleAvaliacao a = new LesaoPeleAvaliacao();
        String lesao = opcional(request.getLesao(), 36, "Ferida");
        if (lesao == null) {
            String tipo = codigo(request.getTipo());
            if (!TIPOS.contains(tipo)) {
                throw new IllegalArgumentException("Tipo de ferida invalido.");
            }
            String local = opcional(request.getLocal(), 80, "Local");
            if (local == null) {
                throw new IllegalArgumentException("Informe o local no corpo.");
            }
            a.setLesao(UUID.randomUUID().toString());
            a.setTipo(tipo);
            a.setLocal(local);
            a.setPresenteAdmissao(request.isPresenteAdmissao());
        } else {
            LesaoPeleAvaliacao anterior = LesaoPeleAvaliacao.find(
                    "lesao = ?1 and idbam = ?2 and unidade = ?3 order by id desc",
                    lesao, request.getIdbam(), usuario.unidade().trim()).firstResult();
            if (anterior == null) {
                throw new IllegalArgumentException("Ferida nao encontrada neste leito.");
            }
            if (anterior.isResolvida()) {
                throw new IllegalArgumentException("Esta ferida ja foi encerrada; registre uma nova.");
            }
            a.setLesao(anterior.getLesao());
            a.setTipo(anterior.getTipo());
            a.setLocal(anterior.getLocal());
            a.setPresenteAdmissao(anterior.isPresenteAdmissao());
        }
        a.setEstagio(estagio(a.getTipo(), request.getEstagio()));
        a.setComprimento(medida(request.getComprimento()));
        a.setLargura(medida(request.getLargura()));
        a.setProfundidade(medida(request.getProfundidade()));
        a.setCobertura(opcional(request.getCobertura(), 120, "Cobertura"));
        a.setObservacao(opcional(request.getObservacao(), 1000, "Observacao"));
        a.setResolvida(request.isResolvida());
        a.setUnidade(usuario.unidade().trim());
        a.setIdbam(request.getIdbam());
        a.setIdpaciente(idpaciente);
        a.setAvaliadoPor(usuario.nome());
        a.setAvaliadoPorMatricula(usuario.matricula());
        a.persist();
        return mapa(a);
    }

    /** Todas as avaliacoes das feridas de uma internacao, da mais recente para a mais antiga. */
    public List<Map<String, Object>> historico(int idbam, AuthenticatedUser usuario) {
        PlantaoEnfermagemService.exigirProfissional(usuario);
        return LesaoPeleAvaliacao.<LesaoPeleAvaliacao>list(
                        "idbam = ?1 and unidade = ?2 order by id desc", idbam, usuario.unidade().trim())
                .stream().map(LesaoPeleService::mapa).toList();
    }

    /** Ultima avaliacao de cada ferida ainda aberta, por BAM, para o painel do plantao. */
    public Map<Integer, List<Map<String, Object>>> ativasPorBam(List<Integer> bams) {
        Map<Integer, List<Map<String, Object>>> porBam = new HashMap<>();
        if (bams == null || bams.isEmpty()) return porBam;
        ultimasAbertas(LesaoPeleAvaliacao.list("idbam in ?1 order by id", bams))
                .forEach(a -> porBam.computeIfAbsent(a.getIdbam(), k -> new ArrayList<>()).add(mapa(a)));
        return porBam;
    }

    /** Recebe as avaliacoes em ordem de registro. */
    static List<LesaoPeleAvaliacao> ultimasAbertas(List<LesaoPeleAvaliacao> emOrdem) {
        Map<String, LesaoPeleAvaliacao> ultimas = new LinkedHashMap<>();
        emOrdem.forEach(a -> ultimas.put(a.getLesao(), a));
        return ultimas.values().stream().filter(a -> !a.isResolvida()).toList();
    }

    static String estagio(String tipo, String valor) {
        if (!"LPP".equals(tipo)) return null;
        String estagio = codigo(valor);
        if (!ESTAGIOS.contains(estagio)) {
            throw new IllegalArgumentException("Informe o estagio da lesao por pressao.");
        }
        return estagio;
    }

    static BigDecimal medida(BigDecimal valor) {
        if (valor == null) return null;
        if (valor.signum() < 0 || valor.compareTo(MEDIDA_MAXIMA) > 0) {
            throw new IllegalArgumentException("Medida da ferida fora da faixa (0 a 200 cm).");
        }
        return valor.setScale(1, RoundingMode.HALF_UP);
    }

    private static String codigo(String valor) {
        return valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
    }

    private static String opcional(String valor, int maximo, String campo) {
        if (valor == null || valor.isBlank()) return null;
        String texto = valor.trim();
        if (texto.length() > maximo) {
            throw new IllegalArgumentException(campo + " excede " + maximo + " caracteres.");
        }
        return texto;
    }

    private static Map<String, Object> mapa(LesaoPeleAvaliacao a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("lesao", a.getLesao());
        m.put("tipo", a.getTipo());
        m.put("local", a.getLocal());
        m.put("presenteAdmissao", a.isPresenteAdmissao());
        m.put("estagio", a.getEstagio());
        m.put("comprimento", a.getComprimento());
        m.put("largura", a.getLargura());
        m.put("profundidade", a.getProfundidade());
        m.put("cobertura", a.getCobertura());
        m.put("observacao", a.getObservacao());
        m.put("resolvida", a.isResolvida());
        m.put("avaliadoPor", a.getAvaliadoPor());
        m.put("avaliadoEm", a.getAvaliadoEm());
        return m;
    }
}
