package br.com.iv.preferencia;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Preferencias de tela do proprio usuario (tabela usuario_preferencia, V269).
 * So aceita chaves e valores conhecidos: preferencia e' apenas aparencia e nunca concede acesso.
 * SQL nativo de proposito, como em MenuFavoritoService (sem @Entity no validate do Hibernate).
 */
@ApplicationScoped
public class PreferenciaUsuarioService {

    /** Chave -> valores aceitos. Nova preferencia de tela entra aqui. */
    static final Map<String, Set<String>> CHAVES = Map.of(
            "atmedico.modoFila", Set.of("lista", "cards", "tabela"),
            "tela.zoom", Set.of("90", "100", "110", "125"));

    /** Chaves de valor livre (JSON curto, ex.: setor escolhido por unidade). Continuam sendo so filtro de tela. */
    static final Set<String> CHAVES_JSON = Set.of("triagem.setor",
            // contagens do aviso de cadastro/contas silenciado no login (o aviso volta se aumentarem)
            "aviso.pendenciaCadastro");

    @Inject
    EntityManager em;

    static boolean chaveValida(String chave) {
        return chave != null && (CHAVES.containsKey(chave) || CHAVES_JSON.contains(chave));
    }

    static boolean valorValido(String chave, String valor) {
        if (!chaveValida(chave) || valor == null) return false;
        if (CHAVES_JSON.contains(chave)) {
            String v = valor.trim();
            return v.length() <= 500 && v.startsWith("{") && v.endsWith("}");
        }
        return CHAVES.get(chave).contains(valor);
    }

    @SuppressWarnings("unchecked")
    public String ler(String matricula, String chave) {
        List<Object> r = em.createNativeQuery(
                "select valor from usuario_preferencia where matricula = :m and chave = :c")
                .setParameter("m", matricula).setParameter("c", chave).getResultList();
        return r.isEmpty() || r.get(0) == null ? null : String.valueOf(r.get(0));
    }

    @Transactional
    public void gravar(String matricula, String chave, String valor) {
        em.createNativeQuery("insert into usuario_preferencia (matricula, chave, valor, atualizado_em) "
                + "values (:m, :c, :v, localtimestamp) on conflict (matricula, chave) "
                + "do update set valor = excluded.valor, atualizado_em = localtimestamp")
                .setParameter("m", matricula).setParameter("c", chave).setParameter("v", valor)
                .executeUpdate();
    }
}
