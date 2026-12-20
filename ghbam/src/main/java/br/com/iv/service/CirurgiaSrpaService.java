package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaSrpa;
import br.com.iv.entity.CirurgiaSrpaAvaliacao;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.security.AuthenticatedUser;

/** Sala de recuperação pós-anestésica: entrada, avaliações seriadas (Aldrete) e alta médica. */
@ApplicationScoped
public class CirurgiaSrpaService {

    static final List<String> DESTINOS = List.of("ENFERMARIA", "UTI", "ALTA_HOSPITALAR", "SALA_CIRURGICA",
            "TRANSFERENCIA", "OBITO");

    @Inject
    CirurgiaPreparoService preparo;

    @Inject
    CirurgiaRastroService rastro;

    public CirurgiaSrpa obter(int id) {
        return CirurgiaSrpa.find("idcirurgia", id).firstResult();
    }

    public List<CirurgiaSrpaAvaliacao> avaliacoes(int id) {
        return CirurgiaSrpaAvaliacao.list("idcirurgia = ?1 order by idavaliacao", id);
    }

    private static CirurgiaSrpaAvaliacao ultima(List<CirurgiaSrpaAvaliacao> lista) {
        return lista.isEmpty() ? null : lista.get(lista.size() - 1);
    }

    /** Situação completa, com o que falta para a alta e a hora da próxima avaliação. */
    public Map<String, Object> situacao(int id) {
        CirurgiaSrpa s = obter(id);
        List<CirurgiaSrpaAvaliacao> lista = avaliacoes(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("srpa", s);
        m.put("avaliacoes", lista);
        if (s != null && s.saidaEm == null) {
            m.put("pendenciasAlta", CirurgiaRegras.pendenciasAltaSrpa(ultima(lista), "ENFERMARIA", LocalDateTime.now()));
            m.put("proximaAvaliacaoEm", proxima(s, ultima(lista)));
        }
        return m;
    }

    static LocalDateTime proxima(CirurgiaSrpa s, CirurgiaSrpaAvaliacao ultima) {
        return ultima == null ? s.entradaEm
                : ultima.registradoEm.plusMinutes(CirurgiaRegras
                        .intervaloAvaliacaoSrpa(Duration.between(s.entradaEm, ultima.registradoEm).toMinutes()));
    }

    @Transactional
    public Map<String, Object> entrada(int id, Map<String, Object> corpo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgia(id);
        if ("CANCELADA".equals(c.getStatus()) || "SUSPENSA".equals(c.getStatus())) {
            throw new IllegalArgumentException("Cirurgia suspensa ou cancelada não tem recuperação.");
        }
        if (obter(id) != null) {
            throw new IllegalArgumentException("A entrada na recuperação já foi registrada.");
        }
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", id).firstResult();
        if (t == null || t.getSaidaSala() == null) {
            throw new IllegalArgumentException("Registre a saída de sala antes da entrada na recuperação.");
        }
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime hora = CirurgiaPreparoService.passado(corpo == null ? null : corpo.get("horario"),
                "Entrada na recuperação", agora);
        if (hora == null) {
            hora = agora;
        }
        // O campo de horário da tela só tem minutos: compara no mesmo grão.
        if (hora.isBefore(t.getSaidaSala().withSecond(0).withNano(0))) {
            throw new IllegalArgumentException("A entrada na recuperação não pode ser antes da saída de sala.");
        }
        CirurgiaSrpa s = new CirurgiaSrpa();
        s.idcirurgia = id;
        s.unidade = c.getUnidade();
        s.leito = CirurgiaPreparoService.texto(corpo == null ? null : corpo.get("leito"), 40);
        s.entradaEm = hora;
        s.usuarioRegistro = user == null ? null : user.matricula();
        s.persist();
        rastro.registrar(c, "RECUPERAÇÃO: ENTRADA", "leito " + (s.leito.isEmpty() ? "não informado" : s.leito)
                + ", " + CirurgiaRegras.hora(hora), null, user);
        return situacao(id);
    }

    @Transactional
    public Map<String, Object> avaliar(int id, CirurgiaSrpaAvaliacao dados, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgia(id);
        aberta(id);
        if (dados == null) {
            throw new IllegalArgumentException("Informe a avaliação.");
        }
        faixa(dados.dor, 0, 10, "Dor");
        faixa(dados.fc, 0, 300, "Frequência cardíaca");
        faixa(dados.fr, 0, 100, "Frequência respiratória");
        faixa(dados.spo2, 0, 100, "Saturação");
        if (dados.temperatura != null && (dados.temperatura.doubleValue() < 25 || dados.temperatura.doubleValue() > 45)) {
            throw new IllegalArgumentException("Temperatura deve estar entre 25 e 45 °C.");
        }
        String pa = CirurgiaPreparoService.texto(dados.pa, 10);
        if (!pa.isEmpty() && !pa.matches("\\d{2,3}\\s*[xX/]\\s*\\d{2,3}")) {
            throw new IllegalArgumentException("Informe a pressão no formato 120x80.");
        }
        CirurgiaSrpaAvaliacao a = new CirurgiaSrpaAvaliacao();
        a.idcirurgia = id;
        a.atividade = dados.atividade;
        a.respiracao = dados.respiracao;
        a.circulacao = dados.circulacao;
        a.consciencia = dados.consciencia;
        a.saturacao = dados.saturacao;
        a.aldrete = CirurgiaRegras.totalAldrete(dados);
        a.dor = dados.dor;
        a.pa = pa;
        a.fc = dados.fc;
        a.fr = dados.fr;
        a.spo2 = dados.spo2;
        a.temperatura = dados.temperatura;
        a.nausea = dados.nausea;
        a.sangramento = dados.sangramento;
        a.observacao = CirurgiaPreparoService.texto(dados.observacao, 2000);
        a.registradoEm = LocalDateTime.now();
        a.matricula = user == null ? null : user.matricula();
        a.profissional = user == null ? null : user.nome();
        a.persist();
        Map<String, Object> valores = CirurgiaRegras.campos("Aldrete", a.aldrete, "atividade", a.atividade,
                "respiração", a.respiracao, "circulação", a.circulacao, "consciência", a.consciencia,
                "saturação (Aldrete)", a.saturacao, "PA", a.pa, "FC", a.fc, "FR", a.fr, "SpO2", a.spo2,
                "temperatura", a.temperatura, "dor", a.dor, "náusea", a.nausea, "sangramento", a.sangramento,
                "observação", a.observacao);
        rastro.registrar(c, "RECUPERAÇÃO: AVALIAÇÃO", CirurgiaRegras.descrever(valores), null, user);
        return situacao(id);
    }

    @Transactional
    public Map<String, Object> alta(int id, Map<String, Object> corpo, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgia(id);
        CirurgiaSrpa s = aberta(id);
        Map<String, Object> dados = corpo == null ? Map.of() : corpo;
        String destino = CirurgiaPreparoService.texto(dados.get("destino"), 30).toUpperCase(Locale.ROOT);
        if (!DESTINOS.contains(destino)) {
            throw new IllegalArgumentException("Escolha o destino do paciente.");
        }
        String justificativa = CirurgiaPreparoService.texto(dados.get("justificativa"), 1000);
        CirurgiaSrpaAvaliacao ultima = ultima(avaliacoes(id));
        LocalDateTime agora = LocalDateTime.now();
        List<String> faltas = CirurgiaRegras.pendenciasAltaSrpa(ultima, destino, agora);
        if (!faltas.isEmpty() && justificativa.isEmpty()) {
            throw new PendenciaJustificavelException("Critério de alta não atingido: " + String.join("; ", faltas) + ".");
        }
        s.saidaEm = agora;
        s.destino = destino;
        s.orientacoes = CirurgiaPreparoService.texto(dados.get("orientacoes"), 4000);
        s.justificativa = justificativa;
        s.altaPor = user == null ? null : user.nome();
        s.altaMatricula = user == null ? null : user.matricula();
        s.altaConselho = user == null ? null : CirurgiaPreparoService.texto(user.crm(), 40);
        rastro.registrar(c, "RECUPERAÇÃO: ALTA", CirurgiaRegras.descrever(CirurgiaRegras.campos("destino", destino,
                "permanência (min)", Duration.between(s.entradaEm, agora).toMinutes(),
                "último Aldrete", ultima == null ? null : ultima.aldrete,
                "pendências", String.join(", ", faltas), "orientações", s.orientacoes)), justificativa, user);
        return situacao(id);
    }

    private CirurgiaSrpa aberta(int id) {
        CirurgiaSrpa s = obter(id);
        if (s == null) {
            throw new IllegalArgumentException("Registre primeiro a entrada na recuperação.");
        }
        if (s.saidaEm != null) {
            throw new IllegalArgumentException("O paciente já teve alta da recuperação.");
        }
        return s;
    }

    private static void faixa(Integer v, int min, int max, String rotulo) {
        if (v != null && (v < min || v > max)) {
            throw new IllegalArgumentException(rotulo + " deve estar entre " + min + " e " + max + ".");
        }
    }
}
