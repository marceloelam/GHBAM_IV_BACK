package br.com.iv.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import br.com.iv.dto.BalancoHibricoEntradaDto;
import br.com.iv.entity.BalancoHidricoEntrada;
import br.com.iv.repository.BalancoHidricoEntradaRepository;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

/**
 * Leva o volume informado na checagem da medicação para o balanço hídrico, na mesma transação.
 * O uuid sai da própria dose: checar a mesma dose de novo nunca soma o volume duas vezes.
 */
@ApplicationScoped
public class BalancoHidricoMedicacaoService {

    static final String SUBTIPO = "CHECAGEM";
    static final double VOLUME_MAXIMO_ML = 5000;
    private static final DateTimeFormatter DATA = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm");

    /** Situação devolvida à tela: LANCADO, JA_LANCADO ou FOLHA_FECHADA. Aviso vazio = nada a conferir. */
    public record Resultado(String status, double volumeMl, String aviso) {
        public boolean lancado() {
            return !"FOLHA_FECHADA".equals(status);
        }
    }

    @Inject
    BalancoHidricoEntradaService entradas;

    @Inject
    BalancoHidricoEntradaRepository repository;

    @Inject
    BalancoHidricoRegraService regras;

    static String uuid(String chave) {
        return UUID.nameUUIDFromBytes(chave.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Null quando não há volume a lançar. Volume inválido ou horário futuro recusam a checagem inteira. */
    @Transactional
    public Resultado lancar(String chave, int idbam, Double volumeMl, LocalDateTime realizada, String descricao,
            String profissional, AuthenticatedUser user) {
        if (volumeMl == null || volumeMl == 0) return null;
        if (idbam <= 0) {
            throw BalancoHidricoRegraService.erro(Response.Status.BAD_REQUEST,
                    "Prescrição sem BAM: o volume não pode entrar no balanço hídrico.");
        }
        String bam = String.valueOf(idbam);
        regras.validar(bam, "Medicação", volumeMl);
        if (volumeMl > VOLUME_MAXIMO_ML) {
            throw BalancoHidricoRegraService.erro(Response.Status.BAD_REQUEST, "Volume acima de 5000 ml. Confira o valor.");
        }
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime momento = realizada == null ? agora : realizada;
        if (momento.isAfter(agora.plusMinutes(5))) {
            throw BalancoHidricoRegraService.erro(Response.Status.BAD_REQUEST,
                    "Horário de realização no futuro. Confira a data e a hora.");
        }

        BalancoHidricoEntrada existente = repository.findByUuid(uuid(chave));
        if (existente != null) {
            return new Resultado("JA_LANCADO", existente.getVolumeMl(), "O volume desta dose já estava no balanço hídrico ("
                    + BalancoHidricoRegraService.volume(existente.getVolumeMl()) + " ml) e não foi somado de novo.");
        }

        String hora = momento.format(HORA);
        String data = momento.format(DATA);
        LocalDate folha = BalancoHidricoDia.competencia(data, hora);
        String observacao = limitar("Checagem: " + descricao, 500);
        if (regras.fechado(bam, folha)) {
            regras.auditar(user, bam, folha, "VOLUME_MEDICACAO_NAO_LANCADO",
                    BalancoHidricoRegraService.descrever("MEDICAÇÃO", volumeMl, hora, observacao));
            return new Resultado("FOLHA_FECHADA", volumeMl,
                    "A checagem foi gravada, mas o volume não entrou no balanço: a folha deste dia já está fechada.");
        }

        List<BalancoHidricoEntrada> manuais = repository.daHora(bam, data, hora.substring(0, 2)).stream()
                .filter(e -> !SUBTIPO.equals(e.getSubtipo()))
                .filter(e -> ehMedicacao(e.getTipo()) || e.getVolumeMl() == volumeMl)
                .toList();

        BalancoHibricoEntradaDto dto = new BalancoHibricoEntradaDto();
        dto.setUuid(uuid(chave));
        dto.setBam(bam);
        dto.setTipo("Medicação");
        dto.setSubtipo(SUBTIPO);
        dto.setVolumeMl(volumeMl);
        dto.setHora(hora);
        dto.setData(folha.toString());
        dto.setObservacao(observacao);
        dto.setProfissional(limitar(user != null && user.nome() != null && !user.nome().isBlank() ? user.nome() : profissional, 180));
        dto.setTurno(momento.getHour() < 7 || momento.getHour() >= 19 ? "NOITE" : momento.getHour() < 13 ? "MANHA" : "TARDE");
        entradas.salvarBalancoHidricoEntrada(dto, user);

        return new Resultado("LANCADO", volumeMl, manuais.isEmpty() ? "" : "Já havia lançamento manual às "
                + manuais.get(0).getHora() + " (" + BalancoHidricoRegraService.volume(manuais.get(0).getVolumeMl())
                + " ml). Confira no balanço se não é a mesma dose.");
    }

    /** Checagem desfeita: tira do balanço o volume que ela lançou. Folha fechada recusa a ação inteira. */
    @Transactional
    public void estornar(String chave, AuthenticatedUser user) {
        BalancoHidricoEntrada existente = repository.findByUuid(uuid(chave));
        if (existente != null) entradas.deletarBalancoHidricoEntrada(existente.getUuid(), user);
    }

    /** Texto que fica na própria checagem, para ela contar sozinha o que aconteceu com o volume. */
    static String anotar(String observacao, Resultado resultado) {
        if (resultado == null) return observacao;
        String volume = "Volume: " + BalancoHidricoRegraService.volume(resultado.volumeMl()) + " ml ("
                + (resultado.lancado() ? "no balanço hídrico" : "fora do balanço: folha fechada") + ").";
        return observacao == null || observacao.isBlank() ? volume : observacao.trim() + " " + volume;
    }

    private static boolean ehMedicacao(String tipo) {
        return tipo != null && tipo.toUpperCase().startsWith("MEDICA");
    }

    private static String limitar(String valor, int max) {
        return valor == null || valor.length() <= max ? valor : valor.substring(0, max);
    }
}
