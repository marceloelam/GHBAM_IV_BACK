package br.com.iv.ccih;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.iv.dto.LogDto;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.service.LogService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * PCIH (V319): composicao da CCIH, plano anual de acoes e reunioes com ata, na unidade da sessao.
 * O relatorio anual e montado na tela com estes dados e os indicadores ja existentes.
 */
@ApplicationScoped
public class CcihPcihService {

    @Inject
    LogService logService;

    // ---------------------------------------------------------------- comuns

    private static String texto(Map<String, Object> p, String chave) {
        Object v = p == null ? null : p.get(chave);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String limitar(String valor, int max) {
        if (valor == null) return null;
        return valor.length() > max ? valor.substring(0, max) : valor;
    }

    private static Integer inteiro(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String nome(AuthenticatedUser u) {
        return u.nome() == null || u.nome().isBlank() ? u.matricula() : u.nome().trim();
    }

    private static LocalDate data(String valor, String rotulo) {
        if (valor == null) throw new IllegalArgumentException("Informe a data " + rotulo + ".");
        try {
            return LocalDate.parse(valor.length() > 10 ? valor.substring(0, 10) : valor);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Data " + rotulo + " inválida; use aaaa-mm-dd.");
        }
    }

    private static LocalDate dataPassada(String valor, String rotulo) {
        LocalDate d = data(valor, rotulo);
        if (d.isAfter(LocalDate.now())) throw new IllegalArgumentException("A data " + rotulo + " está no futuro.");
        if (d.isBefore(LocalDate.now().minusYears(10))) throw new IllegalArgumentException("A data " + rotulo + " é muito antiga.");
        return d;
    }

    private static String textoMinimo(Map<String, Object> p, String chave, int minimo, int maximo, String rotulo) {
        String v = texto(p, chave);
        if (v == null || v.length() < minimo) {
            throw new IllegalArgumentException("Descreva " + rotulo + " (pelo menos " + minimo + " caracteres).");
        }
        return limitar(v, maximo);
    }

    private static String codigo(Map<String, String> catalogo, String valor, String mensagem) {
        String c = CcihRules.normalizar(valor);
        if (!catalogo.containsKey(c)) throw new IllegalArgumentException(mensagem);
        return c;
    }

    private static int anoValido(Integer ano) {
        int atual = LocalDate.now().getYear();
        if (ano == null) return atual;
        if (ano < atual - 10 || ano > atual + 1) throw new IllegalArgumentException("Ano fora do intervalo permitido.");
        return ano;
    }

    private void log(String unidade, String evento) {
        LogDto log = new LogDto();
        log.setData(LocalDate.now());
        log.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(unidade);
        log.setEvento(limitar(evento, 250));
        logService.salvarLogAsync(log);
    }

    private static Map<String, Object> catalogos() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("categorias", CcihPcihRules.CATEGORIAS);
        c.put("funcoes", CcihPcihRules.FUNCOES);
        c.put("papeis", CcihPcihRules.PAPEIS);
        c.put("eixos", CcihPcihRules.EIXOS);
        c.put("situacoes", CcihPcihRules.SITUACOES);
        c.put("tiposReuniao", CcihPcihRules.TIPOS_REUNIAO);
        return c;
    }

    // ---------------------------------------------------------------- painel

    public Map<String, Object> painel(Integer anoPedido, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        int ano = anoValido(anoPedido);
        LocalDate hoje = LocalDate.now();

        List<CcihPcihMembro> membros = CcihPcihMembro.list("unidade = ?1 ORDER BY fim NULLS FIRST, funcao DESC, nome", un);
        List<Map<String, Object>> listaMembros = new ArrayList<>();
        List<CcihPcihRules.Membro> ativos = new ArrayList<>();
        for (CcihPcihMembro m : membros) {
            boolean ativo = m.fim == null;
            if (ativo) ativos.add(new CcihPcihRules.Membro(m.categoria, m.funcao, m.papel));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", m.id);
            r.put("nome", m.nome);
            r.put("matricula", m.matricula);
            r.put("categoria", m.categoria);
            r.put("categoriaRotulo", CcihPcihRules.CATEGORIAS.get(m.categoria));
            r.put("funcao", m.funcao);
            r.put("funcaoRotulo", CcihPcihRules.FUNCOES.get(m.funcao));
            r.put("papel", m.papel);
            r.put("papelRotulo", CcihPcihRules.PAPEIS.get(m.papel));
            r.put("cargaHoraria", m.cargaHoraria);
            r.put("atoNomeacao", m.atoNomeacao);
            r.put("inicio", m.inicio);
            r.put("fim", m.fim);
            r.put("motivoFim", m.motivoFim);
            r.put("ativo", ativo);
            listaMembros.add(r);
        }

        List<CcihPcihAcao> acoes = CcihPcihAcao.list("unidade = ?1 AND ano = ?2 ORDER BY prazo, id", un, ano);
        List<Map<String, Object>> listaAcoes = new ArrayList<>();
        List<CcihPcihRules.Acao> paraResumo = new ArrayList<>();
        for (CcihPcihAcao a : acoes) {
            paraResumo.add(new CcihPcihRules.Acao(a.status, a.prazo));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", a.id);
            r.put("eixo", a.eixo);
            r.put("eixoRotulo", CcihPcihRules.EIXOS.get(a.eixo));
            r.put("titulo", a.titulo);
            r.put("meta", a.meta);
            r.put("responsavel", a.responsavel);
            r.put("prazo", a.prazo);
            r.put("status", a.status);
            r.put("statusRotulo", CcihPcihRules.SITUACOES.get(a.status));
            r.put("atrasada", CcihPcihRules.atrasada(a.status, a.prazo, hoje));
            r.put("resultado", a.resultado);
            r.put("criadoPor", a.criadoPor);
            r.put("atualizadoEm", a.atualizadoEm);
            r.put("atualizadoPor", a.atualizadoPor);
            listaAcoes.add(r);
        }

        List<CcihPcihReuniao> reunioes = CcihPcihReuniao.list(
                "unidade = ?1 AND data >= ?2 AND data <= ?3 ORDER BY data DESC, id DESC",
                un, LocalDate.of(ano, 1, 1), LocalDate.of(ano, 12, 31));
        List<Map<String, Object>> listaReunioes = new ArrayList<>();
        List<LocalDate> ordinarias = new ArrayList<>();
        for (CcihPcihReuniao m : reunioes) {
            if (CcihPcihRules.ORDINARIA.equals(m.tipo)) ordinarias.add(m.data);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", m.id);
            r.put("data", m.data);
            r.put("tipo", m.tipo);
            r.put("tipoRotulo", CcihPcihRules.TIPOS_REUNIAO.get(m.tipo));
            r.put("participantes", m.participantes);
            r.put("pauta", m.pauta);
            r.put("deliberacoes", m.deliberacoes);
            r.put("criadoEm", m.criadoEm);
            r.put("criadoPor", m.criadoPor);
            listaReunioes.add(r);
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidade", un);
        r.put("ano", ano);
        r.put("membros", listaMembros);
        r.put("pendenciasComposicao", CcihPcihRules.pendenciasComposicao(ativos));
        r.put("acoes", listaAcoes);
        r.put("resumo", CcihPcihRules.resumo(paraResumo, hoje));
        r.put("reunioes", listaReunioes);
        r.put("mesesSemReuniao", CcihPcihRules.mesesSemReuniao(ordinarias, ano, hoje));
        r.put("catalogos", catalogos());
        return r;
    }

    // ---------------------------------------------------------------- composicao

    @Transactional
    public Map<String, Object> membro(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihPcihMembro m = new CcihPcihMembro();
        m.unidade = un;
        m.nome = textoMinimo(p, "nome", 3, 160, "o nome do membro");
        m.matricula = limitar(texto(p, "matricula"), 40);
        m.categoria = codigo(CcihPcihRules.CATEGORIAS, texto(p, "categoria"), "Escolha a área que o membro representa.");
        m.funcao = codigo(CcihPcihRules.FUNCOES, texto(p, "funcao"), "Escolha a função: consultor ou executor.");
        String papel = texto(p, "papel");
        m.papel = codigo(CcihPcihRules.PAPEIS, papel == null ? "MEMBRO" : papel, "Papel inválido.");
        Integer carga = inteiro(p == null ? null : p.get("cargaHoraria"));
        if (carga != null && (carga < 1 || carga > 60)) throw new IllegalArgumentException("Carga horária semanal entre 1 e 60 horas.");
        m.cargaHoraria = carga;
        m.atoNomeacao = limitar(texto(p, "atoNomeacao"), 160);
        m.inicio = dataPassada(texto(p, "inicio"), "de início");
        if (!"MEMBRO".equals(m.papel) && CcihPcihMembro.count("unidade = ?1 AND fim IS NULL AND papel = ?2", un, m.papel) > 0) {
            throw new IllegalStateException("Já existe " + CcihPcihRules.PAPEIS.get(m.papel).toLowerCase()
                    + " ativo: registre o desligamento antes.");
        }
        if (CcihPcihMembro.count("unidade = ?1 AND fim IS NULL AND funcao = ?2 AND lower(nome) = ?3",
                un, m.funcao, m.nome.toLowerCase()) > 0) {
            throw new IllegalStateException("Esse membro já está ativo nessa função.");
        }
        m.criadoEm = LocalDateTime.now();
        m.criadoPor = limitar(nome(u), 120);
        m.criadoPorMatricula = u.matricula();
        m.persist();
        log(un, "CCIH PCIH: membro " + m.id + " incluído (" + m.funcao + "/" + m.categoria + ")");
        return Map.of("id", m.id);
    }

    @Transactional
    public Map<String, Object> desligarMembro(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihPcihMembro m = id == null ? null : CcihPcihMembro.findById(id);
        if (m == null || !un.equals(m.unidade)) throw new IllegalArgumentException("Membro não encontrado nesta unidade.");
        if (m.fim != null) throw new IllegalStateException("Membro já desligado.");
        LocalDate fim = dataPassada(texto(p, "fim"), "do desligamento");
        if (fim.isBefore(m.inicio)) throw new IllegalArgumentException("O desligamento não pode ser antes do início.");
        m.motivoFim = textoMinimo(p, "motivo", CcihPcihRules.MIN_TEXTO, 500, "o motivo");
        m.fim = fim;
        log(un, "CCIH PCIH: membro " + m.id + " desligado");
        return Map.of("id", m.id);
    }

    // ---------------------------------------------------------------- plano anual

    @Transactional
    public Map<String, Object> acao(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihPcihAcao a = new CcihPcihAcao();
        a.unidade = un;
        a.ano = anoValido(inteiro(p == null ? null : p.get("ano")));
        a.eixo = codigo(CcihPcihRules.EIXOS, texto(p, "eixo"), "Escolha o eixo da ação.");
        a.titulo = textoMinimo(p, "titulo", 5, 200, "a ação");
        a.meta = limitar(texto(p, "meta"), 500);
        a.responsavel = textoMinimo(p, "responsavel", 3, 160, "o responsável");
        a.prazo = data(texto(p, "prazo"), "do prazo");
        if (a.prazo.getYear() != a.ano) throw new IllegalArgumentException("O prazo precisa estar dentro de " + a.ano + ".");
        a.status = CcihPcihRules.PLANEJADA;
        a.criadoEm = LocalDateTime.now();
        a.criadoPor = limitar(nome(u), 120);
        a.criadoPorMatricula = u.matricula();
        a.persist();
        log(un, "CCIH PCIH: ação " + a.id + " incluída no plano " + a.ano);
        return Map.of("id", a.id);
    }

    @Transactional
    public Map<String, Object> situacaoAcao(Long id, Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihPcihAcao a = id == null ? null : CcihPcihAcao.findById(id);
        if (a == null || !un.equals(a.unidade)) throw new IllegalArgumentException("Ação não encontrada nesta unidade.");
        String novo = CcihRules.normalizar(texto(p, "status"));
        String t = texto(p, "texto");
        CcihPcihRules.validarSituacao(a.status, novo, t);
        a.status = novo;
        if (t != null && (CcihPcihRules.CONCLUIDA.equals(novo) || CcihPcihRules.CANCELADA.equals(novo))) {
            a.resultado = limitar(t, 1000);
        }
        a.atualizadoEm = LocalDateTime.now();
        a.atualizadoPor = limitar(nome(u), 120);
        a.atualizadoPorMatricula = u.matricula();
        log(un, "CCIH PCIH: ação " + a.id + " -> " + novo);
        return Map.of("id", a.id, "status", a.status);
    }

    // ---------------------------------------------------------------- reunioes

    @Transactional
    public Map<String, Object> reuniao(Map<String, Object> p, AuthenticatedUser u) {
        String un = CcihService.unidade(u);
        CcihPcihReuniao m = new CcihPcihReuniao();
        m.unidade = un;
        m.data = dataPassada(texto(p, "data"), "da reunião");
        m.tipo = codigo(CcihPcihRules.TIPOS_REUNIAO, texto(p, "tipo"), "Escolha o tipo da reunião.");
        m.participantes = textoMinimo(p, "participantes", 5, 1000, "os participantes");
        m.pauta = textoMinimo(p, "pauta", CcihPcihRules.MIN_TEXTO, 2000, "a pauta");
        m.deliberacoes = textoMinimo(p, "deliberacoes", 20, 4000, "as deliberações (ata)");
        m.criadoEm = LocalDateTime.now();
        m.criadoPor = limitar(nome(u), 120);
        m.criadoPorMatricula = u.matricula();
        m.persist();
        log(un, "CCIH PCIH: ata da reunião " + m.id + " registrada (" + m.data + ")");
        return Map.of("id", m.id);
    }
}
