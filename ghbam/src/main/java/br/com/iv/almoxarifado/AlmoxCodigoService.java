package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Codigos de barras: cadastro por item e leitura (embalagem do fornecedor ou etiqueta nossa). */
@ApplicationScoped
public class AlmoxCodigoService {

    /** Etiqueta impressa pelo sistema: ALMI = item, ALML = lote. */
    private static final Pattern ETIQUETA = Pattern.compile("ALM([IL])(\\d{1,15})");

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxAuditoria auditoria;

    public List<AlmoxItemCodigo> listar(String unidade, Long iditem) {
        return AlmoxItemCodigo.<AlmoxItemCodigo>find("unidade = ?1 and iditem = ?2 order by idcodigo", unidade, iditem).list();
    }

    @Transactional
    public AlmoxItemCodigo incluir(String unidade, Long iditem, Map<String, Object> p, String usuario) {
        AlmoxItem item = almox.itemTravado(unidade, iditem);
        String lido = AlmoxService.textoOuNulo(p, "codigo");
        if (lido == null) throw new IllegalArgumentException("Leia ou digite o codigo de barras.");
        String codigo = AlmoxRules.lerCodigo(lido).codigo();
        if (codigo.length() > 60) throw new IllegalArgumentException("Codigo de barras muito longo.");
        if (ETIQUETA.matcher(codigo).matches()) throw new IllegalArgumentException("Essa e uma etiqueta do proprio sistema: ela ja e reconhecida.");
        if (codigo.matches("\\d{13,14}") && !AlmoxRules.gtinValido(codigo)) {
            throw new IllegalArgumentException("O digito verificador do codigo nao confere. Leia de novo.");
        }
        AlmoxItemCodigo existente = buscar(unidade, codigo);
        if (existente != null) {
            throw new IllegalStateException("Esse codigo ja e de " + AlmoxItem.<AlmoxItem>findById(existente.iditem).descricao + ".");
        }
        BigDecimal fator = AlmoxService.decimal(p, "fator");
        AlmoxItemCodigo c = gravar(item, codigo, fator == null ? BigDecimal.ONE : AlmoxService.positivo(fator, "Quantidade por embalagem"), usuario);
        auditoria.registrar(unidade, usuario, "incluiu o codigo de barras " + codigo + " no item " + item.descricao
                + " (cada leitura = " + c.fator.stripTrailingZeros().toPlainString() + " " + item.unidadeMedida + ")");
        return c;
    }

    @Transactional
    public Map<String, Object> remover(String unidade, Long idcodigo, String usuario) {
        AlmoxItemCodigo c = AlmoxItemCodigo.<AlmoxItemCodigo>find("idcodigo = ?1 and unidade = ?2", idcodigo, unidade).firstResult();
        if (c == null) throw new NotFoundException("Codigo nao encontrado nesta unidade.");
        c.delete();
        auditoria.registrar(unidade, usuario, "removeu o codigo de barras " + c.codigo + " do item " + AlmoxItem.<AlmoxItem>findById(c.iditem).descricao);
        return Map.of("removido", c.codigo);
    }

    /** O que e o codigo lido. Sem item = codigo ainda nao cadastrado nesta unidade. */
    public Map<String, Object> ler(String unidade, String lido) {
        if (lido == null || lido.isBlank()) throw new IllegalArgumentException("Leia ou digite o codigo de barras.");
        AlmoxRules.Leitura l = AlmoxRules.lerCodigo(lido);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("codigo", l.codigo());
        r.put("lote", l.lote());
        r.put("validade", l.validade());
        AlmoxItem item = null;
        AlmoxLote lote = null;
        BigDecimal fator = BigDecimal.ONE;
        Matcher nossa = ETIQUETA.matcher(l.codigo());
        if (nossa.matches()) {
            long id = Long.parseLong(nossa.group(2));
            if ("L".equals(nossa.group(1))) {
                lote = AlmoxLote.<AlmoxLote>find("idlote = ?1 and unidade = ?2", id, unidade).firstResult();
                if (lote != null) {
                    r.put("lote", lote.lote);
                    r.put("validade", lote.validade);
                }
            }
            Long iditem = lote != null ? lote.iditem : "I".equals(nossa.group(1)) ? (Long) id : null;
            if (iditem != null) item = AlmoxItem.<AlmoxItem>find("iditem = ?1 and unidade = ?2", iditem, unidade).firstResult();
        } else {
            AlmoxItemCodigo c = buscar(unidade, l.codigo());
            if (c != null) {
                item = AlmoxItem.findById(c.iditem);
                fator = c.fator;
            } else {
                // Codigo interno digitado no cadastro do item; repetido em dois itens, nao da para adivinhar.
                List<AlmoxItem> iguais = AlmoxItem.<AlmoxItem>find("unidade = ?1 and ativo = true and codigo in ?2", unidade,
                        List.of(l.codigo(), AlmoxRules.normalizar(lido))).list();
                if (iguais.size() == 1) item = iguais.get(0);
            }
        }
        if (item == null) return r;
        if (!Boolean.TRUE.equals(item.ativo)) throw new IllegalStateException(item.descricao + " esta excluido do estoque.");
        if (lote == null && l.lote() != null) {
            lote = AlmoxLote.<AlmoxLote>find("iditem = ?1 and lote = ?2 and saldo > 0 order by validade asc nulls last", item.iditem, l.lote()).list().stream()
                    .filter(x -> l.validade() == null || l.validade().equals(x.validade)).findFirst().orElse(null);
        }
        r.put("iditem", item.iditem);
        r.put("descricao", item.descricao);
        r.put("unidadeMedida", item.unidadeMedida);
        r.put("fator", fator);
        r.put("idlote", lote == null ? null : lote.idlote);
        return r;
    }

    AlmoxItemCodigo buscar(String unidade, String codigo) {
        return AlmoxItemCodigo.<AlmoxItemCodigo>find("unidade = ?1 and codigo = ?2", unidade, codigo).firstResult();
    }

    AlmoxItemCodigo gravar(AlmoxItem item, String codigo, BigDecimal fator, String usuario) {
        AlmoxItemCodigo c = new AlmoxItemCodigo();
        c.unidade = item.unidade;
        c.iditem = item.iditem;
        c.codigo = codigo;
        c.fator = fator;
        c.usuarioRegistro = usuario;
        c.persist();
        return c;
    }
}
