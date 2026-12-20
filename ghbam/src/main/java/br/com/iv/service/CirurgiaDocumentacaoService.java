package br.com.iv.service;

import java.time.LocalDateTime;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import jakarta.inject.Inject;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaDescricao;
import br.com.iv.entity.CirurgiaFichaAnestesica;
import br.com.iv.entity.ListaAnestesica;
import br.com.iv.security.AuthenticatedUser;

@ApplicationScoped
public class CirurgiaDocumentacaoService {

    @Inject
    FluxoCirurgicoAssistencial fluxoCirurgicoAssistencial;

    @Inject
    CirurgiaRastroService rastro;

    private String texto(String valor) {
        return valor == null ? "" : valor.trim();
    }

    private CirurgiaAgendamento garantirCirurgia(int idcirurgia) {
        CirurgiaAgendamento c = CirurgiaAgendamento.findById((long) idcirurgia);
        if (c == null) {
            throw new IllegalArgumentException("Cirurgia não encontrada.");
        }
        return c;
    }

    private Map<String, Object> retrato(CirurgiaDescricao d) {
        return CirurgiaRegras.campos("achados", d.getAchados(), "descrição", d.getDescricao(), "intercorrências", d.getIntercorrencias(),
                "sangramento (mL)", d.getSangramentoMl(), "hemocomponentes", d.getHemocomponentes(),
                "anatomia patológica", d.isMaterialAnatomiaPatologica(), "material enviado", d.getMaterialAnatomiaDescricao(),
                "drenos", d.getDrenos(), "condição de saída", d.getCondicaoSaida(), "destino", d.getDestinoPos());
    }

    private Map<String, Object> retrato(CirurgiaFichaAnestesica f) {
        return CirurgiaRegras.campos("anestesista", f.getNomeanestesista(), "técnica", f.getTecnica(), "ASA", f.getAsa(),
                "Mallampati", f.getMallampati(), "jejum (h)", f.getJejumHoras(), "via aérea", f.getViaAerea(),
                "acesso venoso", f.getAcessoVenoso(), "monitorização", f.getMonitorizacao(), "drogas", f.getDrogasJson(),
                "sinais vitais", f.getSinaisJson(), "intercorrências", f.getIntercorrencias(), "Aldrete", f.getAldrete(),
                "evolução na recuperação", f.getEvolucaoRpa());
    }

    /** Ficha anestésica completa (tela Ficha Anestésica), do mesmo BAM, feita no dia da cirurgia ou depois dele. */
    public ListaAnestesica fichaCompleta(int idcirurgia) {
        CirurgiaAgendamento c = garantirCirurgia(idcirurgia);
        return c.getIdbam() == null || c.getIdbam() <= 0 ? null
                : ListaAnestesica.find("bam = ?1 order by idlistaanestesica desc", c.getIdbam()).firstResult();
    }

    public CirurgiaDescricao obterDescricao(int idcirurgia) {
        return CirurgiaDescricao.find("idcirurgia", idcirurgia).firstResult();
    }

    @Transactional
    public CirurgiaDescricao salvarDescricao(int idcirurgia, CirurgiaDescricao dados, AuthenticatedUser user) {
        CirurgiaAgendamento c = garantirCirurgia(idcirurgia);
        CirurgiaDescricao d = CirurgiaDescricao.find("idcirurgia", idcirurgia).firstResult();
        if (d == null) {
            d = new CirurgiaDescricao();
            d.setIdcirurgia(idcirurgia);
        }
        if (d.isAssinado()) {
            throw new IllegalArgumentException("Descrição cirúrgica assinada não pode ser alterada.");
        }
        Map<String, Object> antes = retrato(d);
        d.setAchados(dados.getAchados());
        d.setDescricao(dados.getDescricao());
        d.setIntercorrencias(dados.getIntercorrencias());
        d.setSangramentoMl(dados.getSangramentoMl());
        d.setHemocomponentes(texto(dados.getHemocomponentes()));
        d.setMaterialAnatomiaPatologica(dados.isMaterialAnatomiaPatologica());
        d.setMaterialAnatomiaDescricao(texto(dados.getMaterialAnatomiaDescricao()));
        if (d.isMaterialAnatomiaPatologica() && d.getMaterialAnatomiaDescricao().isBlank()) {
            throw new IllegalArgumentException("Descreva o material enviado para anatomia patológica.");
        }
        d.setDrenos(texto(dados.getDrenos()));
        d.setCondicaoSaida(texto(dados.getCondicaoSaida()));
        d.setDestinoPos(texto(dados.getDestinoPos()));
        d.setAtualizadoEm(LocalDateTime.now());
        d.setUsuarioRegistro(user == null ? null : user.matricula());
        d.persist();
        String mudou = CirurgiaRegras.diferencas(antes, retrato(d));
        if (!mudou.isEmpty()) {
            rastro.registrar(c, "DESCRIÇÃO CIRÚRGICA SALVA", mudou, null, user);
        }
        return d;
    }

    @Transactional
    public CirurgiaDescricao assinarDescricao(int idcirurgia, AuthenticatedUser user) {
        CirurgiaDescricao d = CirurgiaDescricao.find("idcirurgia", idcirurgia).firstResult();
        if (d == null) {
            throw new IllegalArgumentException("Descrição cirúrgica ainda não foi preenchida.");
        }
        if (d.isAssinado()) {
            throw new IllegalArgumentException("Descrição cirúrgica já assinada.");
        }
        if (texto(d.getDescricao()).isBlank()) {
            throw new IllegalArgumentException("Preencha a descrição cirúrgica antes de assinar.");
        }
        d.setAssinado(true);
        d.setAssinadoEm(LocalDateTime.now());
        d.setAssinadoPor(user == null ? null : user.nome());
        CirurgiaAgendamento c = garantirCirurgia(idcirurgia);
        fluxoCirurgicoAssistencial.enfileirarDocumentoRnds(c, user);
        rastro.registrar(c, "DESCRIÇÃO CIRÚRGICA ASSINADA", null, null, user);
        return d;
    }

    public CirurgiaFichaAnestesica obterFicha(int idcirurgia) {
        return CirurgiaFichaAnestesica.find("idcirurgia", idcirurgia).firstResult();
    }

    @Transactional
    public CirurgiaFichaAnestesica salvarFicha(int idcirurgia, CirurgiaFichaAnestesica dados, AuthenticatedUser user) {
        CirurgiaAgendamento c = garantirCirurgia(idcirurgia);
        CirurgiaFichaAnestesica f = CirurgiaFichaAnestesica.find("idcirurgia", idcirurgia).firstResult();
        if (f == null) {
            f = new CirurgiaFichaAnestesica();
            f.setIdcirurgia(idcirurgia);
        }
        Map<String, Object> antes = retrato(f);
        f.setIdanestesista(dados.getIdanestesista());
        f.setNomeanestesista(texto(dados.getNomeanestesista()).isBlank() && user != null
                ? user.nome()
                : texto(dados.getNomeanestesista()));
        f.setTecnica(texto(dados.getTecnica()));
        f.setAsa(texto(dados.getAsa()));
        f.setMallampati(texto(dados.getMallampati()));
        f.setJejumHoras(dados.getJejumHoras());
        f.setViaAerea(texto(dados.getViaAerea()));
        f.setAcessoVenoso(texto(dados.getAcessoVenoso()));
        f.setMonitorizacao(texto(dados.getMonitorizacao()));
        f.setDrogasJson(dados.getDrogasJson());
        f.setSinaisJson(dados.getSinaisJson());
        f.setIntercorrencias(dados.getIntercorrencias());
        if (dados.getAldrete() != null && (dados.getAldrete() < 0 || dados.getAldrete() > 10)) {
            throw new IllegalArgumentException("Índice de Aldrete deve estar entre 0 e 10.");
        }
        f.setAldrete(dados.getAldrete());
        f.setEvolucaoRpa(dados.getEvolucaoRpa());
        f.setAtualizadoEm(LocalDateTime.now());
        f.setUsuarioRegistro(user == null ? null : user.matricula());
        f.persist();
        String mudou = CirurgiaRegras.diferencas(antes, retrato(f));
        if (!mudou.isEmpty()) {
            rastro.registrar(c, "RESUMO ANESTÉSICO SALVO", mudou, null, user);
        }
        return f;
    }
}
