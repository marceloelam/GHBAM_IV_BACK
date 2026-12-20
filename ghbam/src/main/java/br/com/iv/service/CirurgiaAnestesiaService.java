package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaAvaliacaoPre;
import br.com.iv.entity.CirurgiaConsentimento;
import br.com.iv.entity.CirurgiaMonitorizacao;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.security.AuthenticatedUser;

/**
 * Documentos da anestesia exigidos pela Resolução CFM 2.174/2017: avaliação pré-anestésica, consentimento
 * e monitorização com registro a cada 10 minutos, no máximo.
 */
@ApplicationScoped
public class CirurgiaAnestesiaService {

    static final int INTERVALO_MAXIMO_MIN = 10;
    private static final int LIMITE_ASSINATURA = 400_000;
    private static final List<String> CONCLUSOES = List.of("APTO", "APTO_COM_RESSALVAS", "NAO_APTO");
    private static final List<String> ASAS = List.of("I", "II", "III", "IV", "V", "VI");

    /** Campos aceitos na avaliação, com o nome que sai no log e no histórico. */
    static final Map<String, String> CAMPOS = new LinkedHashMap<>();
    static {
        String[] c = { "antecedentes", "Doenças e antecedentes", "cirurgiasPrevias", "Cirurgias e anestesias anteriores",
                "complicacaoAnestesica", "Complicação anestésica pessoal ou na família", "medicacoes", "Medicações em uso",
                "alergias", "Alergias", "habitos", "Tabagismo, álcool e outras substâncias",
                "capacidadeFuncional", "Capacidade funcional", "peso", "Peso (kg)", "altura", "Altura (cm)",
                "pa", "Pressão arterial", "fc", "Frequência cardíaca", "spo2", "Saturação",
                "exameFisico", "Exame físico", "mallampati", "Mallampati", "aberturaBucal", "Abertura da boca",
                "pescoco", "Mobilidade do pescoço", "denticao", "Dentição", "viaAereaDificil", "Via aérea difícil prevista",
                "exames", "Exames relevantes", "apfelFeminino", "Sexo feminino (Apfel)", "apfelNaoFumante", "Não fumante (Apfel)",
                "apfelHistoria", "Náusea pós-operatória ou cinetose prévia (Apfel)", "apfelOpioide", "Opioide no pós-operatório (Apfel)",
                "tecnica", "Técnica planejada", "plano", "Plano e cuidados", "orientacoes", "Orientações ao paciente",
                "ressalvas", "Ressalvas ou motivo da não liberação" };
        for (int i = 0; i < c.length; i += 2) {
            CAMPOS.put(c[i], c[i + 1]);
        }
    }

    @Inject
    ObjectMapper json;

    @Inject
    CirurgiaPreparoService preparo;

    @Inject
    CirurgiaRastroService rastro;

    // ---- Avaliação pré-anestésica ----

    static CirurgiaAvaliacaoPre avaliacao(int id) {
        return CirurgiaAvaliacaoPre.find("idcirurgia", id).firstResult();
    }

    public CirurgiaAvaliacaoPre obterAvaliacao(int id) {
        return avaliacao(id);
    }

    Map<String, Object> retrato(CirurgiaAvaliacaoPre a) {
        Map<String, Object> m = CirurgiaRegras.campos("ASA", a.asa, "conclusão", a.conclusao);
        Map<String, Object> dados = preparo.ler(a.dadosJson);
        CAMPOS.forEach((chave, rotulo) -> m.put(rotulo, dados.get(chave)));
        return m;
    }

    @Transactional
    public CirurgiaAvaliacaoPre salvarAvaliacao(int id, Map<String, Object> corpo, boolean assinar, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        if (corpo == null) {
            throw new IllegalArgumentException("Informe a avaliação.");
        }
        CirurgiaAvaliacaoPre a = avaliacao(id);
        if (a == null) {
            a = new CirurgiaAvaliacaoPre();
            a.idcirurgia = id;
        } else if (a.assinado) {
            throw new IllegalArgumentException("Avaliação já assinada. Reabra informando o motivo para corrigir.");
        }
        Map<String, Object> antes = retrato(a);
        Map<String, Object> dados = new LinkedHashMap<>();
        for (String chave : CAMPOS.keySet()) {
            Object v = corpo.get(chave);
            if (v instanceof Boolean b) {
                if (b) {
                    dados.put(chave, true);
                }
            } else if (!texto(v, 4000).isEmpty()) {
                dados.put(chave, texto(v, 4000));
            }
        }
        a.asa = umDe(corpo.get("asa"), ASAS, "Classificação ASA inválida.");
        a.conclusao = umDe(corpo.get("conclusao"), CONCLUSOES, "Conclusão inválida.");
        if (assinar) {
            List<String> faltas = new ArrayList<>();
            if (a.asa.isEmpty()) {
                faltas.add("a classificação ASA");
            }
            if (!dados.containsKey("mallampati")) {
                faltas.add("a via aérea (Mallampati)");
            }
            if (!dados.containsKey("alergias")) {
                faltas.add("as alergias (escreva \"nega\" se não houver)");
            }
            if (!dados.containsKey("tecnica")) {
                faltas.add("a técnica planejada");
            }
            if (a.conclusao.isEmpty()) {
                faltas.add("a conclusão");
            } else if (!"APTO".equals(a.conclusao) && !dados.containsKey("ressalvas")) {
                faltas.add("as ressalvas ou o motivo da não liberação");
            }
            if (!faltas.isEmpty()) {
                throw new IllegalArgumentException("Para assinar, informe " + String.join(", ", faltas) + ".");
            }
        }
        try {
            a.dadosJson = json.writeValueAsString(dados);
        } catch (Exception e) {
            throw new IllegalArgumentException("Dados da avaliação inválidos.");
        }
        a.atualizadoEm = LocalDateTime.now();
        if (assinar) {
            a.assinado = true;
            a.assinadoEm = a.atualizadoEm;
            a.assinadoPor = user.nome();
            a.matricula = user.matricula();
            a.conselho = texto(user.crm(), 40);
        }
        a.persist();
        String mudou = CirurgiaRegras.diferencas(antes, retrato(a));
        if (assinar || !mudou.isEmpty()) {
            rastro.registrar(c, assinar ? "AVALIAÇÃO PRÉ-ANESTÉSICA ASSINADA" : "AVALIAÇÃO PRÉ-ANESTÉSICA SALVA", mudou, null, user);
        }
        return a;
    }

    @Transactional
    public CirurgiaAvaliacaoPre reabrirAvaliacao(int id, String motivo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        CirurgiaAvaliacaoPre a = avaliacao(id);
        if (a == null || !a.assinado) {
            throw new IllegalArgumentException("Não há avaliação assinada para reabrir.");
        }
        exigirMotivo(motivo);
        // Copia integral do que estava assinado: a trilha guarda a versão substituída.
        rastro.registrar(c, "AVALIAÇÃO PRÉ-ANESTÉSICA REABERTA", "estava assinada por " + a.assinadoPor + " em "
                + CirurgiaRegras.hora(a.assinadoEm) + "; " + CirurgiaRegras.descrever(retrato(a)), motivo, user);
        a.assinado = false;
        a.assinadoEm = null;
        a.assinadoPor = null;
        return a;
    }

    // ---- Consentimento ----

    public List<CirurgiaConsentimento> consentimentos(int id) {
        return CirurgiaConsentimento.list("idcirurgia = ?1 order by idconsentimento desc", id);
    }

    static CirurgiaConsentimento vigente(int id, String tipo) {
        return CirurgiaConsentimento.find("idcirurgia = ?1 and tipo = ?2 and canceladoEm is null order by idconsentimento desc",
                id, tipo).firstResult();
    }

    @Transactional
    public CirurgiaConsentimento registrarConsentimento(int id, Map<String, Object> corpo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        Map<String, Object> d = corpo == null ? Map.of() : corpo;
        CirurgiaConsentimento t = new CirurgiaConsentimento();
        t.idcirurgia = id;
        t.tipo = umDe(d.get("tipo"), List.of("CIRURGICO", "ANESTESICO"), "Tipo de termo inválido.");
        t.situacao = umDe(d.get("situacao"), List.of("ASSINADO", "PAPEL", "RECUSADO"), "Situação do termo inválida.");
        t.texto = texto(d.get("texto"), 20_000);
        t.assinante = texto(d.get("assinante"), 160);
        t.documento = texto(d.get("documento"), 30);
        t.parentesco = texto(d.get("parentesco"), 60);
        t.medico = texto(d.get("medico"), 160);
        t.testemunha = texto(d.get("testemunha"), 160);
        t.motivo = texto(d.get("motivo"), 2000);
        if (t.tipo.isEmpty() || t.situacao.isEmpty() || t.texto.isEmpty()) {
            throw new IllegalArgumentException("Termo incompleto.");
        }
        if (vigente(id, t.tipo) != null) {
            throw new IllegalArgumentException("Já existe um termo deste tipo. Cancele o anterior para registrar outro.");
        }
        if (t.medico.isEmpty()) {
            throw new IllegalArgumentException("Informe o médico que explicou o procedimento e os riscos.");
        }
        if (t.assinante.isEmpty()) {
            throw new IllegalArgumentException("Informe quem assina: o paciente ou o responsável.");
        }
        if ("RECUSADO".equals(t.situacao) && t.motivo.isEmpty()) {
            throw new IllegalArgumentException("Registre o que o paciente alegou para recusar.");
        }
        if ("ASSINADO".equals(t.situacao)) {
            String imagem = d.get("assinatura") == null ? "" : String.valueOf(d.get("assinatura"));
            if (!imagem.matches("data:image/png;base64,[A-Za-z0-9+/=]+") || imagem.length() > LIMITE_ASSINATURA) {
                throw new IllegalArgumentException("Colete a assinatura na tela ou registre como assinado em papel.");
            }
            t.assinatura = imagem;
        }
        t.registradoEm = LocalDateTime.now();
        t.matricula = user == null ? null : user.matricula();
        t.profissional = user == null ? null : user.nome();
        t.persist();
        rastro.registrar(c, "CONSENTIMENTO " + ("CIRURGICO".equals(t.tipo) ? "CIRÚRGICO" : "ANESTÉSICO") + " "
                + switch (t.situacao) {
                    case "RECUSADO" -> "RECUSADO";
                    case "PAPEL" -> "ASSINADO EM PAPEL";
                    default -> "ASSINADO NA TELA";
                },
                CirurgiaRegras.descrever(CirurgiaRegras.campos("assinado por", t.assinante, "documento", t.documento,
                        "parentesco", t.parentesco, "explicado por", t.medico, "testemunha", t.testemunha, "motivo da recusa", t.motivo)),
                null, user);
        return t;
    }

    @Transactional
    public CirurgiaConsentimento cancelarConsentimento(int id, long idconsentimento, String motivo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        CirurgiaConsentimento t = CirurgiaConsentimento.findById(idconsentimento);
        if (t == null || t.idcirurgia != id || t.canceladoEm != null) {
            throw new IllegalArgumentException("Termo não encontrado ou já cancelado.");
        }
        exigirMotivo(motivo);
        t.canceladoEm = LocalDateTime.now();
        t.canceladoPor = user == null ? null : user.nome();
        t.canceladoMotivo = texto(motivo, 1000);
        rastro.registrar(c, "CONSENTIMENTO CANCELADO", t.tipo.toLowerCase(Locale.ROOT) + ", assinado por " + t.assinante, motivo, user);
        return t;
    }

    /** Estado de cada documento exigido antes da anestesia. Vazio = não há documento no sistema. */
    static Map<String, String> situacaoDocumentos(int id) {
        Map<String, String> r = new LinkedHashMap<>();
        for (String tipo : List.of("CIRURGICO", "ANESTESICO")) {
            CirurgiaConsentimento t = vigente(id, tipo);
            if (t != null) {
                r.put("CONSENT_" + tipo, "RECUSADO".equals(t.situacao) ? "O paciente recusou o consentimento." : "");
            }
        }
        CirurgiaAvaliacaoPre a = avaliacao(id);
        if (a != null) {
            r.put("AVALIACAO_PRE_ANESTESICA", !a.assinado ? "Avaliação iniciada, falta assinar."
                    : "NAO_APTO".equals(a.conclusao) ? "O anestesista não liberou o paciente." : "");
        }
        return r;
    }

    // ---- Monitorização ----

    public List<CirurgiaMonitorizacao> registros(int id) {
        return CirurgiaMonitorizacao.list("idcirurgia = ?1 order by horario, idregistro", id);
    }

    public Map<String, Object> monitorizacao(int id) {
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", id).firstResult();
        List<CirurgiaMonitorizacao> todos = registros(id);
        LocalDateTime inicio = t == null ? null : t.getInicioAnestesia();
        LocalDateTime fim = t == null ? null : t.getFimAnestesia() != null ? t.getFimAnestesia() : t.getSaidaSala();
        LocalDateTime agora = LocalDateTime.now();
        List<LocalDateTime> sinais = todos.stream().filter(r -> r.canceladoEm == null && "SINAIS".equals(r.tipo))
                .map(r -> r.horario).toList();
        return CirurgiaRegras.campos("registros", todos, "inicio", inicio, "fim", fim,
                "emAndamento", inicio != null && fim == null,
                "intervaloMaximoMin", INTERVALO_MAXIMO_MIN,
                "lacunas", inicio == null ? List.of() : lacunas(inicio, fim == null ? agora : fim, sinais));
    }

    /** Trechos da anestesia sem sinais vitais por mais de 10 minutos. */
    static List<Map<String, Object>> lacunas(LocalDateTime inicio, LocalDateTime fim, List<LocalDateTime> sinais) {
        List<Map<String, Object>> r = new ArrayList<>();
        LocalDateTime anterior = inicio;
        List<LocalDateTime> pontos = new ArrayList<>(sinais.stream().filter(s -> s.isAfter(inicio) && s.isBefore(fim)).sorted().toList());
        pontos.add(fim);
        for (LocalDateTime p : pontos) {
            long min = Duration.between(anterior, p).toMinutes();
            if (min > INTERVALO_MAXIMO_MIN) {
                r.add(CirurgiaRegras.campos("de", anterior, "ate", p, "minutos", min));
            }
            anterior = p;
        }
        return r;
    }

    @Transactional
    public Map<String, Object> registrar(int id, CirurgiaMonitorizacao d, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", id).firstResult();
        if (t == null || t.getEntradaSala() == null) {
            throw new IllegalArgumentException("Registre a entrada em sala antes de monitorizar.");
        }
        if (d == null) {
            throw new IllegalArgumentException("Informe o registro.");
        }
        LocalDateTime agora = LocalDateTime.now();
        CirurgiaMonitorizacao r = new CirurgiaMonitorizacao();
        r.idcirurgia = id;
        r.horario = d.horario == null ? agora : d.horario;
        if (r.horario.isAfter(agora.plusMinutes(1))) {
            throw new IllegalArgumentException("O horário não pode estar no futuro.");
        }
        if (r.horario.isBefore(t.getEntradaSala().withSecond(0).withNano(0))) {
            throw new IllegalArgumentException("Horário anterior à entrada em sala.");
        }
        if (t.getSaidaSala() != null && r.horario.isAfter(t.getSaidaSala())) {
            throw new IllegalArgumentException("Horário posterior à saída de sala. Use a aba Recuperação.");
        }
        r.tipo = umDe(d.tipo, List.of("SINAIS", "MEDICACAO", "EVENTO"), "Tipo de registro inválido.");
        if (r.tipo.isEmpty()) {
            throw new IllegalArgumentException("Tipo de registro inválido.");
        }
        if ("SINAIS".equals(r.tipo)) {
            r.pas = faixa(d.pas, 20, 300, "Pressão sistólica");
            r.pad = faixa(d.pad, 10, 200, "Pressão diastólica");
            r.fc = faixa(d.fc, 0, 300, "Frequência cardíaca");
            r.fr = faixa(d.fr, 0, 100, "Frequência respiratória");
            r.spo2 = faixa(d.spo2, 0, 100, "Saturação");
            r.etco2 = faixa(d.etco2, 0, 150, "EtCO2");
            r.temperatura = d.temperatura;
            if (r.temperatura != null && (r.temperatura.doubleValue() < 25 || r.temperatura.doubleValue() > 45)) {
                throw new IllegalArgumentException("Temperatura deve estar entre 25 e 45 °C.");
            }
            if (r.pas != null && r.pad != null && r.pad >= r.pas) {
                throw new IllegalArgumentException("A pressão diastólica deve ser menor que a sistólica.");
            }
            if (r.pas == null && r.fc == null && r.spo2 == null && r.etco2 == null && r.fr == null && r.temperatura == null) {
                throw new IllegalArgumentException("Informe ao menos um sinal vital.");
            }
        } else if (texto(d.descricao, 200).isEmpty()) {
            throw new IllegalArgumentException("MEDICACAO".equals(r.tipo) ? "Informe a medicação." : "Descreva o evento.");
        } else if ("MEDICACAO".equals(r.tipo) && texto(d.dose, 60).isEmpty()) {
            throw new IllegalArgumentException("Informe a dose.");
        }
        r.descricao = texto(d.descricao, 200);
        r.dose = texto(d.dose, 60);
        r.via = texto(d.via, 40);
        r.registradoEm = agora;
        r.matricula = user == null ? null : user.matricula();
        r.profissional = user == null ? null : user.nome();
        r.persist();
        rastro.registrar(c, "ANESTESIA: " + switch (r.tipo) {
            case "SINAIS" -> "SINAIS VITAIS";
            case "MEDICACAO" -> "MEDICAÇÃO";
            default -> "EVENTO";
        }, descrever(r), null, user);
        return monitorizacao(id);
    }

    @Transactional
    public Map<String, Object> cancelarRegistro(int id, long idregistro, String motivo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgiaAberta(id);
        CirurgiaMonitorizacao r = CirurgiaMonitorizacao.findById(idregistro);
        if (r == null || r.idcirurgia != id || r.canceladoEm != null) {
            throw new IllegalArgumentException("Registro não encontrado ou já cancelado.");
        }
        exigirMotivo(motivo);
        r.canceladoEm = LocalDateTime.now();
        r.canceladoPor = user == null ? null : user.nome();
        r.canceladoMotivo = texto(motivo, 1000);
        rastro.registrar(c, "ANESTESIA: REGISTRO CANCELADO", descrever(r), motivo, user);
        return monitorizacao(id);
    }

    static String descrever(CirurgiaMonitorizacao r) {
        return CirurgiaRegras.descrever(CirurgiaRegras.campos("horário", r.horario,
                "PA", r.pas == null ? null : r.pas + "x" + (r.pad == null ? "?" : r.pad), "FC", r.fc, "FR", r.fr, "SpO2", r.spo2,
                "EtCO2", r.etco2, "temperatura", r.temperatura, "MEDICACAO".equals(r.tipo) ? "medicação" : "evento", r.descricao,
                "dose", r.dose, "via", r.via));
    }

    private static String umDe(Object valor, List<String> aceitos, String erro) {
        String v = texto(valor, 40).toUpperCase(Locale.ROOT);
        if (!v.isEmpty() && !aceitos.contains(v)) {
            throw new IllegalArgumentException(erro);
        }
        return v;
    }

    private static Integer faixa(Integer v, int min, int max, String rotulo) {
        if (v != null && (v < min || v > max)) {
            throw new IllegalArgumentException(rotulo + " deve estar entre " + min + " e " + max + ".");
        }
        return v;
    }

    private static void exigirMotivo(String motivo) {
        if (CirurgiaPreparoService.vazio(motivo)) {
            throw new IllegalArgumentException("Informe o motivo.");
        }
    }

    private static String texto(Object valor, int limite) {
        return CirurgiaPreparoService.texto(valor, limite);
    }
}
