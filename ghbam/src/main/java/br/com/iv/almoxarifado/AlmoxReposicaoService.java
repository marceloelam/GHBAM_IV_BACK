package br.com.iv.almoxarifado;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Consumo medio e reposicao: quanto cada item gasta, para quantos dias o estoque da e qual
 * minimo e maximo isso pede. So sugere; o cadastro muda quando alguem aplica.
 * Consumo = entregas aos setores menos devolucoes (a mesma conta da curva ABC).
 */
@ApplicationScoped
public class AlmoxReposicaoService {

    @Inject
    AlmoxService almox;

    @Inject
    AlmoxAuditoria auditoria;

    public Map<String, Object> consultar(String unidade) {
        AlmoxReposicaoParametro par = parametros(unidade);
        LocalDate hoje = LocalDate.now();
        Map<Long, BigDecimal> consumo = new HashMap<>();
        almox.consumoDesde(unidade, par.janelaDias).forEach(m -> consumo.merge(m.iditem, m.quantidade.negate(), BigDecimal::add));
        Map<Long, LocalDate> primeira = new HashMap<>();
        AlmoxMovimentacao.getEntityManager().createQuery(
                "select m.iditem, min(m.dataMovimentacao) from AlmoxMovimentacao m where m.unidade = :un group by m.iditem", Object[].class)
                .setParameter("un", unidade).getResultList().forEach(l -> primeira.put((Long) l[0], ((LocalDateTime) l[1]).toLocalDate()));
        int minimoDias = par.prazoDias + par.segurancaDias;
        List<Map<String, Object>> itens = almox.listarItens(unidade, true).stream().map(i -> {
            BigDecimal c = consumo.getOrDefault(i.iditem, BigDecimal.ZERO).max(BigDecimal.ZERO);
            int dias = AlmoxRules.diasDeHistorico(primeira.get(i.iditem), hoje, par.janelaDias);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("iditem", i.iditem);
            r.put("descricao", i.descricao);
            r.put("unidadeMedida", i.unidadeMedida);
            r.put("disponivel", i.disponivel);
            r.put("emPedido", i.emPedido);
            r.put("consumo", c);
            r.put("dias", dias);
            r.put("consumoMes", dias == 0 ? BigDecimal.ZERO : c.multiply(BigDecimal.valueOf(30)).divide(BigDecimal.valueOf(dias), 1, RoundingMode.HALF_UP));
            r.put("diasEstoque", AlmoxRules.diasDeEstoque(i.disponivel, c, dias));
            r.put("minimo", i.estoqueMinimo);
            r.put("maximo", i.estoqueMaximo);
            r.put("minimoSugerido", AlmoxRules.consumoEm(c, dias, minimoDias));
            r.put("maximoSugerido", AlmoxRules.consumoEm(c, dias, minimoDias + par.coberturaDias));
            return r;
        }).toList();
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("parametros", par);
        resposta.put("itens", itens);
        return resposta;
    }

    @Transactional
    public Map<String, Object> salvarParametros(String unidade, Map<String, Object> p, String usuario) {
        AlmoxReposicaoParametro par = AlmoxReposicaoParametro.findById(unidade);
        boolean novo = par == null;
        if (novo) {
            par = new AlmoxReposicaoParametro();
            par.unidade = unidade;
        }
        Integer[] antes = {par.janelaDias, par.prazoDias, par.segurancaDias, par.coberturaDias};
        par.janelaDias = dias(p, "janelaDias", "Periodo do consumo", 30, 365);
        par.prazoDias = dias(p, "prazoDias", "Prazo do fornecedor", 1, 180);
        par.segurancaDias = dias(p, "segurancaDias", "Folga", 0, 180);
        par.coberturaDias = dias(p, "coberturaDias", "Duracao da compra", 1, 365);
        par.atualizadoPor = usuario;
        par.atualizadoEm = LocalDateTime.now();
        if (novo) par.persist();
        AlmoxAuditoria.Diferencas d = new AlmoxAuditoria.Diferencas()
                .campo("periodo do consumo", antes[0], par.janelaDias)
                .campo("prazo do fornecedor", antes[1], par.prazoDias)
                .campo("folga", antes[2], par.segurancaDias)
                .campo("duracao da compra", antes[3], par.coberturaDias);
        if (!d.vazio()) auditoria.registrar(unidade, usuario, "mudou a regra do estoque minimo (em dias): " + d);
        return consultar(unidade);
    }

    /** Grava no cadastro o minimo e o maximo escolhidos. */
    @Transactional
    public Map<String, Object> aplicar(String unidade, Map<String, Object> p, String usuario) {
        Map<Long, Map<String, Object>> linhas = AlmoxRecebimentoService.linhas(p, "iditem");
        if (linhas.isEmpty()) throw new IllegalArgumentException("Escolha ao menos um item.");
        Map<Long, AlmoxItem> itens = almox.travarItens(unidade, new ArrayList<>(linhas.keySet()));
        if (itens.size() != linhas.size()) throw new NotFoundException("Item nao encontrado nesta unidade.");
        int mudou = 0;
        for (Map.Entry<Long, Map<String, Object>> e : linhas.entrySet()) {
            AlmoxItem item = itens.get(e.getKey());
            BigDecimal minimo = AlmoxService.positivo(AlmoxService.decimal(e.getValue(), "minimo"), "Estoque minimo de " + item.descricao);
            BigDecimal maximo = AlmoxService.positivo(AlmoxService.decimal(e.getValue(), "maximo"), "Estoque maximo de " + item.descricao);
            if (maximo.compareTo(minimo) < 0) throw new IllegalArgumentException("Estoque maximo de " + item.descricao + " menor que o minimo.");
            AlmoxAuditoria.Diferencas d = new AlmoxAuditoria.Diferencas()
                    .campo("estoque minimo", item.estoqueMinimo, minimo)
                    .campo("estoque maximo", item.estoqueMaximo, maximo);
            if (d.vazio()) continue;
            item.estoqueMinimo = minimo;
            item.estoqueMaximo = maximo;
            item.dataAtualizacao = LocalDateTime.now();
            item.usuarioAtualizacao = usuario;
            auditoria.registrar(unidade, usuario, "aplicou o consumo medio em " + item.descricao + ": " + d);
            mudou++;
        }
        return Map.of("alterados", mudou);
    }

    private AlmoxReposicaoParametro parametros(String unidade) {
        AlmoxReposicaoParametro par = AlmoxReposicaoParametro.findById(unidade);
        if (par != null) return par;
        par = new AlmoxReposicaoParametro();
        par.unidade = unidade;
        return par;
    }

    private static int dias(Map<String, Object> p, String chave, String nome, int de, int ate) {
        Long v = AlmoxService.longo(p, chave);
        if (v < de || v > ate) throw new IllegalArgumentException(nome + ": informe de " + de + " a " + ate + " dias.");
        return v.intValue();
    }
}
