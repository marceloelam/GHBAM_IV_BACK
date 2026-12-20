package br.com.iv.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.TransactionPhase;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.Bam;
import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaEvento;
import br.com.iv.entity.CirurgiaListaEspera;
import br.com.iv.entity.ListaAnestesica;
import br.com.iv.security.AuthenticatedUser;

/**
 * Registra cada acao do centro cirurgico em dois lugares: na trilha da cirurgia
 * (cirurgia_evento, na mesma transacao da acao) e no log geral do sistema.
 *
 * O log geral so e gravado depois do commit: acao que falhou nao pode aparecer como feita.
 */
@ApplicationScoped
public class CirurgiaRastroService {

    record AcaoRegistrada(LogDto log) {
    }

    @Inject
    LogService logService;

    @Inject
    Event<AcaoRegistrada> aoConfirmar;

    @Transactional
    public void registrar(CirurgiaAgendamento c, String acao, String detalhes, String justificativa,
            AuthenticatedUser user) {
        exigirUnidade(c.getUnidade(), user);
        gravar(c.getIdcirurgia(), null, c.getIdpaciente(), c.getNomepaciente(), c.getUnidade(),
                "cirurgia " + texto(c.getNumero()), acao, detalhes, justificativa, user);
    }

    @Transactional
    public void registrar(CirurgiaListaEspera e, String acao, String detalhes, String justificativa,
            AuthenticatedUser user) {
        exigirUnidade(e.getUnidade(), user);
        gravar(e.getIdcirurgia(), e.getIdespera(), e.getIdpaciente(), e.getNomepaciente(), e.getUnidade(),
                "fila cirurgica item " + e.getIdespera(), acao, detalhes, justificativa, user);
    }

    /** Ficha anestesica completa: pertence ao BAM e pode existir sem cirurgia no mapa. */
    @Transactional
    public void registrar(ListaAnestesica f, String acao, String detalhes, AuthenticatedUser user) {
        Bam bam = Bam.findById(f.getBam());
        Integer idpaciente = bam == null || bam.getPaciente() == null ? null : bam.getPaciente().getIdpaciente();
        gravar(null, null, idpaciente, f.getNomePaciente(), user == null ? null : user.unidade(),
                "BAM " + f.getBam() + ", ficha " + f.getIdlistaanestesica(), acao, detalhes, null, user);
    }

    /** Acao sem paciente (sala, cartao de preferencia). */
    @Transactional
    public void registrar(String unidade, String alvo, String acao, String detalhes, AuthenticatedUser user) {
        gravar(null, null, null, null, unidade, alvo, acao, detalhes, null, user);
    }

    public List<CirurgiaEvento> historico(int idcirurgia) {
        return CirurgiaEvento.list("idcirurgia = ?1 order by idevento desc", idcirurgia);
    }

    /**
     * Toda alteração passa por aqui antes do commit: quem está em outra unidade pode consultar, mas não altera.
     * A exceção desfaz a transação inteira.
     */
    private static void exigirUnidade(String unidade, AuthenticatedUser user) {
        String sessao = user == null ? "" : texto(user.unidade());
        if (!sessao.isEmpty() && !"TODAS".equalsIgnoreCase(sessao) && !texto(unidade).isEmpty()
                && !sessao.equalsIgnoreCase(texto(unidade))) {
            throw new IllegalArgumentException("Este registro é da unidade " + texto(unidade)
                    + ". Entre nela para fazer alterações.");
        }
    }

    private void gravar(Integer idcirurgia, Integer idespera, Integer idpaciente, String paciente, String unidade,
            String alvo, String acao, String detalhes, String justificativa, AuthenticatedUser user) {
        CirurgiaEvento e = new CirurgiaEvento();
        e.idcirurgia = idcirurgia;
        e.idespera = idespera;
        e.idpaciente = idpaciente;
        e.nomepaciente = cortar(paciente, 160);
        e.unidade = cortar(unidade, 25);
        e.acao = cortar(acao, 80);
        e.detalhes = texto(detalhes);
        e.justificativa = texto(justificativa);
        e.matricula = user == null ? null : cortar(user.matricula(), 40);
        e.profissional = user == null ? null : cortar(user.nome(), 160);
        e.cargo = user == null ? null : cortar(user.cargo(), 80);
        e.registradoEm = LocalDateTime.now();
        e.persist();

        StringBuilder evento = new StringBuilder("CENTRO CIRURGICO - ").append(acao).append(" - ").append(alvo);
        if (idpaciente != null) {
            evento.append(" | paciente=").append(texto(paciente)).append(" (id ").append(idpaciente).append(")");
        }
        if (!texto(detalhes).isEmpty()) {
            evento.append(" | ").append(texto(detalhes));
        }
        if (!texto(justificativa).isEmpty()) {
            evento.append(" | justificativa=").append(texto(justificativa));
        }
        if (user != null) {
            evento.append(" | usuario=").append(texto(user.nome())).append(" | matricula=").append(texto(user.matricula()));
        }
        LogDto dto = new LogDto();
        dto.setData(LocalDate.now());
        dto.setHora(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        dto.setEvento(evento.toString());
        dto.setUnidade(texto(unidade).isEmpty() ? "GERAL" : texto(unidade));
        aoConfirmar.fire(new AcaoRegistrada(dto));
    }

    void enviarAoLog(@Observes(during = TransactionPhase.AFTER_SUCCESS) AcaoRegistrada acao) {
        logService.salvarLogAsync(acao.log());
    }

    private static String cortar(String valor, int limite) {
        String v = texto(valor);
        return v.length() <= limite ? v : v.substring(0, limite);
    }

    private static String texto(String valor) {
        return valor == null ? "" : valor.trim();
    }
}
