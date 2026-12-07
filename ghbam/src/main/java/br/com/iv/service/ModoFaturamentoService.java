package br.com.iv.service;

import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * Quem paga o atendimento: SUS, CONVENIO ou PARTICULAR.
 *
 * A regra vem de dois lugares:
 * - configurarunidade.modo_faturamento (cadastro da unidade): SUS (padrao), CONVENIO ou AMBOS;
 * - registro.convenio do BAM, escolhido na recepcao quando a unidade fatura convenio:
 *   'TISS:<ANS>' = convenio, 'PARTICULAR' = particular, vazio = SUS.
 *
 * Unidade SUS ignora o registro de proposito: o campo era texto livre ("Unimed") e
 * reinterpretar o historico tiraria do BPA producao que sempre foi do SUS.
 */
@ApplicationScoped
public class ModoFaturamentoService {

    public static final String SUS = "SUS";
    public static final String CONVENIO = "CONVENIO";
    public static final String PARTICULAR = "PARTICULAR";
    public static final String AMBOS = "AMBOS";
    public static final String PREFIXO_TISS = "TISS:";

    @Inject
    EntityManager entityManager;

    /** Modo da unidade pela sigla; desconhecida ou vazia = SUS. */
    public String modoDaUnidade(String sigla) {
        if (sigla == null || sigla.isBlank()) {
            return SUS;
        }
        List<?> r = entityManager.createNativeQuery(
                "SELECT modo_faturamento FROM configurarunidade WHERE upper(trim(sigla)) = :s")
                .setParameter("s", sigla.trim().toUpperCase())
                .setMaxResults(1)
                .getResultList();
        return r.isEmpty() || r.get(0) == null ? SUS : normalizarModo(String.valueOf(r.get(0)));
    }

    /** Pagador do BAM; BAM inexistente ou sem registro = SUS (nunca tira producao do SUS por falta de dado). */
    public String pagadorDoBam(Integer idbam) {
        if (idbam == null || idbam <= 0) {
            return SUS;
        }
        List<?> r = entityManager.createNativeQuery(
                "SELECT b.unidade, r.convenio FROM bam b"
                        + " LEFT JOIN registro r ON r.idregistro = b.registro_idregistro"
                        + " WHERE b.idbam = :id")
                .setParameter("id", idbam)
                .setMaxResults(1)
                .getResultList();
        if (r.isEmpty()) {
            return SUS;
        }
        Object[] linha = (Object[]) r.get(0);
        return pagador(modoDaUnidade(linha[0] == null ? null : String.valueOf(linha[0])),
                linha[1] == null ? null : String.valueOf(linha[1]));
    }

    /** Regra pura (testavel): modo da unidade + valor de registro.convenio. */
    public static String pagador(String modoUnidade, String convenioRegistro) {
        String modo = normalizarModo(modoUnidade);
        if (SUS.equals(modo)) {
            return SUS;
        }
        String c = convenioRegistro == null ? "" : convenioRegistro.trim().toUpperCase();
        if (PARTICULAR.equals(c)) {
            return PARTICULAR;
        }
        if (c.startsWith(PREFIXO_TISS)) {
            return CONVENIO;
        }
        // Unidade so de convenio: sem escolha na recepcao ainda e convenio, nao SUS.
        return CONVENIO.equals(modo) ? CONVENIO : SUS;
    }

    /** Registro ANS gravado no BAM ('TISS:123456' -> '123456'), ou null. */
    public static String registroAnsDoConvenio(String convenioRegistro) {
        String c = convenioRegistro == null ? "" : convenioRegistro.trim().toUpperCase();
        return c.startsWith(PREFIXO_TISS) && c.length() > PREFIXO_TISS.length()
                ? c.substring(PREFIXO_TISS.length()).trim()
                : null;
    }

    static String normalizarModo(String modo) {
        String m = modo == null ? "" : modo.trim().toUpperCase();
        return CONVENIO.equals(m) || AMBOS.equals(m) ? m : SUS;
    }
}
