package br.com.iv.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;

import br.com.iv.dto.BalancoHibricoEntradaDto;
import br.com.iv.dto.BalancoHibricoSaidaDto;
import br.com.iv.entity.BalancoHidricoEntrada;
import br.com.iv.entity.BalancoHidricoSaida;
import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaTempo;
import br.com.iv.security.AuthenticatedUser;

/**
 * Leva ao balanço hídrico do paciente o que ele recebeu e perdeu na cirurgia.
 *
 * Usa o serviço do próprio balanço (dia de competência, folha fechada e auditoria continuam valendo).
 * O uuid fixo por cirurgia e tipo faz a correção atualizar o lançamento em vez de somar outro.
 */
@ApplicationScoped
public class CirurgiaBalancoService {

    record Linha(String chave, String rotulo, boolean entrada, String tipo) {
    }

    static final List<Linha> LINHAS = List.of(
            new Linha("SORO", "Soro e cristaloides", true, "EV"),
            new Linha("SANGUE", "Hemocomponentes", true, "HEMOCOMPONENTE"),
            new Linha("SANGRAMENTO", "Sangramento", false, "OUTROS"),
            new Linha("DIURESE", "Diurese", false, "URINA"),
            new Linha("DRENO", "Drenos", false, "DRENAGEM"));

    @Inject
    CirurgiaPreparoService preparo;

    @Inject
    CirurgiaRastroService rastro;

    @Inject
    BalancoHidricoEntradaService entradas;

    @Inject
    BalancoHidricoSaidaService saidas;

    private static String uuid(int id, Linha l) {
        return "CIR-" + id + "-" + l.chave();
    }

    private static Double lancado(int id, Linha l) {
        if (l.entrada()) {
            BalancoHidricoEntrada e = BalancoHidricoEntrada.find("uuid", uuid(id, l)).firstResult();
            return e == null ? null : e.getVolumeMl();
        }
        BalancoHidricoSaida s = BalancoHidricoSaida.find("uuid", uuid(id, l)).firstResult();
        return s == null ? null : s.getVolumeMl();
    }

    public Map<String, Object> obter(int id) {
        CirurgiaAgendamento c = preparo.cirurgia(id);
        List<Map<String, Object>> itens = new ArrayList<>();
        for (Linha l : LINHAS) {
            itens.add(CirurgiaRegras.campos("chave", l.chave(), "rotulo", l.rotulo(), "entrada", l.entrada(),
                    "volumeMl", lancado(id, l)));
        }
        return CirurgiaRegras.campos("bam", c.getIdbam(), "disponivel", c.getIdbam() != null && c.getIdbam() > 0,
                "itens", itens);
    }

    @Transactional
    public Map<String, Object> lancar(int id, Map<String, Object> volumes, AuthenticatedUser user) {
        CirurgiaAgendamento c = preparo.cirurgia(id);
        preparo.vincularAtendimento(c, user);
        if (c.getIdbam() == null || c.getIdbam() <= 0) {
            throw new IllegalArgumentException("Esta cirurgia não tem BAM vinculado, então não há balanço hídrico para lançar.");
        }
        CirurgiaTempo t = CirurgiaTempo.find("idcirurgia", id).firstResult();
        if (t == null || t.getInicioCirurgia() == null) {
            throw new IllegalArgumentException("Registre a incisão antes de lançar o balanço da cirurgia.");
        }
        LocalDateTime fim = t.getFimCirurgia() != null ? t.getFimCirurgia() : LocalDateTime.now();
        String hora = fim.format(DateTimeFormatter.ofPattern("HH:mm"));
        // O balanço começa às 08:00: o lançamento da madrugada pertence à folha do dia anterior.
        String folha = (fim.getHour() < BalancoHidricoDia.HORA_INICIO ? fim.toLocalDate().minusDays(1) : fim.toLocalDate()).toString();
        String turno = fim.getHour() >= 7 && fim.getHour() < 13 ? "MANHA" : fim.getHour() >= 13 && fim.getHour() < 19 ? "TARDE" : "NOITE";
        Map<String, Object> antes = new LinkedHashMap<>();
        Map<String, Object> depois = new LinkedHashMap<>();
        try {
            for (Linha l : LINHAS) {
                Double volume = volume(volumes == null ? null : volumes.get(l.chave()), l.rotulo());
                Double anterior = lancado(id, l);
                if (volume == null || volume.equals(anterior) || (volume == 0 && anterior == null)) {
                    continue;
                }
                antes.put(l.rotulo() + " (mL)", anterior);
                depois.put(l.rotulo() + " (mL)", volume);
                gravar(c, l, volume, anterior != null, hora, folha, turno, user);
            }
        } catch (WebApplicationException e) {
            Object corpo = e.getResponse() == null ? null : e.getResponse().getEntity();
            throw new IllegalArgumentException(corpo instanceof Map<?, ?> m && m.values().iterator().hasNext()
                    ? String.valueOf(m.values().iterator().next())
                    : corpo != null ? String.valueOf(corpo) : e.getMessage());
        }
        if (!depois.isEmpty()) {
            rastro.registrar(c, "BALANÇO HÍDRICO DA CIRURGIA", CirurgiaRegras.diferencas(antes, depois), null, user);
        }
        return obter(id);
    }

    private void gravar(CirurgiaAgendamento c, Linha l, Double volume, boolean existe, String hora, String folha,
            String turno, AuthenticatedUser user) {
        String observacao = l.rotulo() + " na cirurgia " + c.getNumero();
        String bam = String.valueOf(c.getIdbam());
        String profissional = user == null ? "" : user.nome();
        String uuid = uuid(c.getIdcirurgia(), l);
        if (l.entrada()) {
            BalancoHibricoEntradaDto d = new BalancoHibricoEntradaDto();
            d.setUuid(uuid);
            d.setHora(hora);
            d.setData(folha);
            d.setTipo(l.tipo());
            d.setVolumeMl(volume);
            d.setObservacao(observacao);
            d.setBam(bam);
            d.setProfissional(profissional);
            d.setTurno(turno);
            if (existe) {
                entradas.alterarBalancoHidricoEntrada(uuid, d, user);
            } else {
                entradas.salvarBalancoHidricoEntrada(d, user);
            }
            return;
        }
        BalancoHibricoSaidaDto d = new BalancoHibricoSaidaDto();
        d.setUuid(uuid);
        d.setHora(hora);
        d.setData(folha);
        d.setTipo(l.tipo());
        d.setVolumeMl(volume);
        d.setObservacao(observacao);
        d.setBam(bam);
        d.setProfissional(profissional);
        d.setTurno(turno);
        if (existe) {
            saidas.alterarBalancoHidricoSaida(uuid, d, user);
        } else {
            saidas.salvarBalancoHidricoSaida(d, user);
        }
    }

    private static Double volume(Object valor, String rotulo) {
        String v = valor == null ? "" : String.valueOf(valor).trim().replace(',', '.');
        if (v.isEmpty()) {
            return null;
        }
        try {
            double n = Double.parseDouble(v);
            if (n >= 0 && n <= 50000) {
                return n;
            }
        } catch (NumberFormatException e) {
            // cai na mensagem abaixo
        }
        throw new IllegalArgumentException(rotulo + ": informe o volume em mL.");
    }
}
