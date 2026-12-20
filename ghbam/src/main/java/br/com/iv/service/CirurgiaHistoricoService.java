package br.com.iv.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaAvaliacaoPre;
import br.com.iv.entity.CirurgiaConsentimento;
import br.com.iv.entity.CirurgiaDescricao;
import br.com.iv.entity.CirurgiaFichaAnestesica;
import br.com.iv.entity.CirurgiaMonitorizacao;
import br.com.iv.entity.CirurgiaProcedimento;
import br.com.iv.entity.CirurgiaSrpa;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.entity.ListaAnestesica;

/**
 * Leva ao histórico completo do paciente o que foi documentado na cirurgia: descrição cirúrgica, resumo
 * anestésico, ficha anestésica completa e recuperação. Antes só o agendamento aparecia.
 */
@ApplicationScoped
public class CirurgiaHistoricoService {

    @Inject
    ObjectMapper json;

    @Inject
    CirurgiaAnestesiaService anestesia;

    public List<Map<String, Object>> eventos(int idpaciente, Collection<Integer> idsBam) {
        List<Map<String, Object>> r = new ArrayList<>();
        List<CirurgiaAgendamento> cirurgias = CirurgiaAgendamento.list("idpaciente", idpaciente);
        if (!cirurgias.isEmpty()) {
            Map<Integer, CirurgiaAgendamento> porId = cirurgias.stream()
                    .collect(Collectors.toMap(CirurgiaAgendamento::getIdcirurgia, c -> c));
            Map<Integer, CirurgiaTempo> tempos = new HashMap<>();
            for (CirurgiaTempo t : CirurgiaTempo.<CirurgiaTempo>list("idcirurgia in ?1", porId.keySet())) {
                tempos.put(t.getIdcirurgia(), t);
            }
            for (CirurgiaDescricao d : CirurgiaDescricao.<CirurgiaDescricao>list("idcirurgia in ?1", porId.keySet())) {
                if (!vazia(d)) {
                    r.add(descricao(porId.get(d.getIdcirurgia()), d, tempos.get(d.getIdcirurgia())));
                }
            }
            for (CirurgiaFichaAnestesica f : CirurgiaFichaAnestesica.<CirurgiaFichaAnestesica>list("idcirurgia in ?1", porId.keySet())) {
                r.add(resumoAnestesico(porId.get(f.getIdcirurgia()), f, tempos.get(f.getIdcirurgia())));
            }
            for (CirurgiaSrpa s : CirurgiaSrpa.<CirurgiaSrpa>list("idcirurgia in ?1", porId.keySet())) {
                r.add(recuperacao(porId.get(s.idcirurgia), s));
            }
            for (CirurgiaAvaliacaoPre a : CirurgiaAvaliacaoPre.<CirurgiaAvaliacaoPre>list("idcirurgia in ?1", porId.keySet())) {
                r.add(avaliacaoPre(porId.get(a.idcirurgia), a));
            }
            for (CirurgiaConsentimento t : CirurgiaConsentimento.<CirurgiaConsentimento>list("idcirurgia in ?1", porId.keySet())) {
                r.add(consentimento(porId.get(t.idcirurgia), t));
            }
            CirurgiaMonitorizacao.<CirurgiaMonitorizacao>list("idcirurgia in ?1 and canceladoEm is null order by horario, idregistro",
                    porId.keySet()).stream().collect(Collectors.groupingBy(m -> m.idcirurgia))
                    .forEach((id, linhas) -> r.add(monitorizacao(porId.get(id), linhas)));
        }
        if (!idsBam.isEmpty()) {
            for (ListaAnestesica f : ListaAnestesica.<ListaAnestesica>list("bam in ?1", idsBam)) {
                r.add(fichaCompleta(f));
            }
        }
        return r;
    }

    private static boolean vazia(CirurgiaDescricao d) {
        return !d.isAssinado() && CirurgiaPreparoService.vazio(d.getDescricao()) && CirurgiaPreparoService.vazio(d.getAchados());
    }

    private Map<String, Object> descricao(CirurgiaAgendamento c, CirurgiaDescricao d, CirurgiaTempo t) {
        List<CirurgiaProcedimento> procedimentos = CirurgiaProcedimento.list("idcirurgia = ?1 and realizado = true", c.getIdcirurgia());
        return evento("CIRURGIA_DESCRICAO", d.isAssinado() ? "Descrição cirúrgica" : "Descrição cirúrgica (não assinada)",
                d.getIddescricao(), c.getIdbam(), momento(t == null ? null : t.getInicioCirurgia(), d.getAtualizadoEm(), c),
                d.isAssinado() ? d.getAssinadoPor() : c.getNomecirurgiao(), c.getUnidade(),
                CirurgiaRegras.campos("Cirurgia", c.getNumero(),
                        "Procedimentos realizados", procedimentos.stream().map(CirurgiaProcedimento::getDescricao).collect(Collectors.joining("; ")),
                        "Achados", d.getAchados(), "Descrição", d.getDescricao(), "Intercorrências", d.getIntercorrencias(),
                        "Sangramento (mL)", d.getSangramentoMl(), "Hemocomponentes", d.getHemocomponentes(),
                        "Material para anatomia patológica", d.isMaterialAnatomiaPatologica() ? d.getMaterialAnatomiaDescricao() : null,
                        "Drenos", d.getDrenos(), "Condição de saída", d.getCondicaoSaida(), "Destino", d.getDestinoPos(),
                        "Assinada em", d.isAssinado() ? d.getAssinadoEm() : null));
    }

    private Map<String, Object> resumoAnestesico(CirurgiaAgendamento c, CirurgiaFichaAnestesica f, CirurgiaTempo t) {
        return evento("ANESTESIA", "Resumo anestésico", f.getIdficha(), c.getIdbam(),
                momento(t == null ? null : t.getInicioAnestesia(), f.getAtualizadoEm(), c), f.getNomeanestesista(), c.getUnidade(),
                CirurgiaRegras.campos("Cirurgia", c.getNumero(), "Técnica", f.getTecnica(), "ASA", f.getAsa(),
                        "Mallampati", f.getMallampati(), "Jejum (h)", f.getJejumHoras(), "Via aérea", f.getViaAerea(),
                        "Acesso venoso", f.getAcessoVenoso(), "Monitorização", f.getMonitorizacao(),
                        "Medicamentos", lista(f.getDrogasJson()), "Sinais vitais", lista(f.getSinaisJson()),
                        "Intercorrências", f.getIntercorrencias(), "Aldrete", f.getAldrete(),
                        "Evolução na recuperação", f.getEvolucaoRpa()));
    }

    private Map<String, Object> recuperacao(CirurgiaAgendamento c, CirurgiaSrpa s) {
        List<CirurgiaSrpaAvaliacao> avaliacoes = CirurgiaSrpaAvaliacao.list("idcirurgia = ?1 order by idavaliacao", s.idcirurgia);
        String evolucao = avaliacoes.stream().map(a -> CirurgiaRegras.descrever(CirurgiaRegras.campos("", CirurgiaRegras.hora(a.registradoEm),
                "Aldrete", a.aldrete, "PA", a.pa, "FC", a.fc, "FR", a.fr, "SpO2", a.spo2, "temperatura", a.temperatura, "dor", a.dor,
                "obs.", a.observacao)).replaceFirst("^: ", "") + " (" + CirurgiaRegras.valor(a.profissional) + ")").collect(Collectors.joining("\n"));
        return evento("RECUPERACAO_ANESTESICA", s.saidaEm == null ? "Recuperação anestésica (em andamento)" : "Recuperação anestésica",
                s.idsrpa, c.getIdbam(), s.entradaEm, s.altaPor, c.getUnidade(),
                CirurgiaRegras.campos("Cirurgia", c.getNumero(), "Leito", s.leito, "Entrada", s.entradaEm, "Alta", s.saidaEm,
                        "Destino", s.destino, "Avaliações", evolucao, "Orientações", s.orientacoes, "Justificativa da alta", s.justificativa));
    }

    private Map<String, Object> avaliacaoPre(CirurgiaAgendamento c, CirurgiaAvaliacaoPre a) {
        Map<String, Object> campos = CirurgiaRegras.campos("Cirurgia", c.getNumero());
        campos.putAll(anestesia.retrato(a));
        campos.put("Assinada em", a.assinadoEm);
        return evento("ANESTESIA", a.assinado ? "Avaliação pré-anestésica" : "Avaliação pré-anestésica (não assinada)", a.idavaliacao,
                c.getIdbam(), a.assinado ? a.assinadoEm : a.atualizadoEm, a.assinadoPor, c.getUnidade(), campos);
    }

    private static Map<String, Object> consentimento(CirurgiaAgendamento c, CirurgiaConsentimento t) {
        String tipo = "CIRURGICO".equals(t.tipo) ? "cirúrgico" : "anestésico";
        String situacao = t.canceladoEm != null ? " (cancelado)" : "RECUSADO".equals(t.situacao) ? " (recusado)" : "";
        return evento("CONSENTIMENTO_CIRURGICO", "Consentimento " + tipo + situacao, t.idconsentimento, c.getIdbam(), t.registradoEm,
                t.medico, c.getUnidade(),
                CirurgiaRegras.campos("Cirurgia", c.getNumero(), "Situação", switch (t.situacao) {
                    case "RECUSADO" -> "Recusado";
                    case "PAPEL" -> "Assinado em papel";
                    default -> "Assinado na tela";
                }, "Paciente ou responsável", t.assinante, "Documento", t.documento, "Parentesco", t.parentesco, "Explicado por", t.medico,
                        "Testemunha", t.testemunha, "Motivo da recusa", t.motivo, "Registrado por", t.profissional,
                        "Cancelado em", t.canceladoEm, "Cancelado por", t.canceladoPor, "Motivo do cancelamento", t.canceladoMotivo,
                        "Termo", t.texto));
    }

    private static Map<String, Object> monitorizacao(CirurgiaAgendamento c, List<CirurgiaMonitorizacao> linhas) {
        CirurgiaMonitorizacao primeira = linhas.get(0);
        return evento("ANESTESIA", "Folha de anestesia (monitorização)", primeira.idregistro, c.getIdbam(), primeira.horario,
                primeira.profissional, c.getUnidade(), CirurgiaRegras.campos("Cirurgia", c.getNumero(), "Registros",
                        linhas.stream().map(CirurgiaAnestesiaService::descrever).collect(Collectors.joining("\n"))));
    }

    private Map<String, Object> fichaCompleta(ListaAnestesica f) {
        Map<String, Object> e = evento("ANESTESIA", "Ficha anestésica completa", f.getIdlistaanestesica(), f.getBam(), null, f.getAnestesistas(), null,
                CirurgiaRegras.campos("Procedimento", f.getProcedimento(), "Cirurgiões", f.getCirurgioes(), "Sala", f.getNumeroSala(),
                        "Início", f.getHoraInicio(), "Fim", f.getHoraFim(), "ASA", f.getAsa(), "Pré-medicação", f.getEfeitoPreMedicacao(),
                        "O2", f.getO2(), "N2O", f.getN2o(), "Propofol", f.getPropofol(), "Remifentanil", f.getRemifentanil(),
                        "Cristaloides", f.getCristaloides(), "Hemoderivados", f.getHemoderivados(), "Intubação", f.getIntubacao(),
                        "Intubação difícil", f.isIntubacaoDificil() ? "sim" : null, "Ventilação", f.getVentilacao(),
                        "Antibiótico às", f.getHoraAntibiotico(), "Intercorrências", f.isIntercorrencias() ? f.getDescricaoIntercorrencias() : null,
                        "Observações", f.getObservacoes()));
        e.put("data", f.getData());
        e.put("hora", f.getHoraInicio());
        return e;
    }

    private static LocalDateTime momento(LocalDateTime ato, LocalDateTime registro, CirurgiaAgendamento c) {
        return ato != null ? ato : registro != null ? registro : c.getDataPrevista();
    }

    private static Map<String, Object> evento(String tipo, String titulo, Object id, Integer bam, LocalDateTime data, String profissional,
            String local, Map<String, Object> campos) {
        StringBuilder html = new StringBuilder();
        campos.forEach((rotulo, v) -> {
            String valor = CirurgiaRegras.valor(v);
            if (!valor.isEmpty()) {
                html.append("<p><strong>").append(rotulo).append(":</strong> ").append(escapar(valor).replace("\n", "<br>")).append("</p>");
            }
        });
        return CirurgiaRegras.campos("tipo", tipo, "titulo", titulo, "id", id, "bam", bam == null || bam <= 0 ? null : bam,
                "data", data == null ? null : data.withNano(0).toString(),
                "hora", data == null ? null : data.toLocalTime().withSecond(0).withNano(0).toString(),
                "profissional", profissional, "local", local, "conteudo", html.toString(), "status", "");
    }

    /** Listas do resumo (medicamentos, sinais) são JSON de objetos: vira uma linha por registro. */
    private String lista(String texto) {
        if (CirurgiaPreparoService.vazio(texto)) {
            return null;
        }
        try {
            List<Map<String, Object>> itens = json.readValue(texto, new TypeReference<List<Map<String, Object>>>() {
            });
            return itens.stream().map(CirurgiaRegras::descrever).filter(s -> !s.isEmpty()).collect(Collectors.joining("\n"));
        } catch (Exception e) {
            return texto;
        }
    }

    private static String escapar(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
