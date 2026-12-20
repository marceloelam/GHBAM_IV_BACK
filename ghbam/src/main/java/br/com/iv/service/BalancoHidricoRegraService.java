package br.com.iv.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.BalancoHidricoAuditoria;
import br.com.iv.entity.BalancoHidricoPlantao;
import br.com.iv.entity.Bam;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Trava do plantão fechado e trilha de auditoria dos lançamentos, validadas no servidor. */
@ApplicationScoped
public class BalancoHidricoRegraService {

    @Inject
    LogService logService;

    public boolean fechado(String bam, LocalDate competencia) {
        return competencia != null && BalancoHidricoPlantao.count(
            "bam = ?1 and data = ?2 and (statusFechamento is null or statusFechamento not in ('DESBLOQUEADO', 'CANCELADO'))",
            bam, competencia) > 0;
    }

    public void exigirAberto(String bam, LocalDate competencia) {
        if (fechado(bam, competencia)) {
            throw erro(Response.Status.CONFLICT,
                "O balanço desta data já foi fechado. Peça o desbloqueio a um administrador para alterar.");
        }
    }

    public void exigirNaoFuturo(LocalDate competencia) {
        if (competencia != null && competencia.isAfter(LocalDate.now())) {
            throw erro(Response.Status.BAD_REQUEST, "Não é possível lançar em data futura.");
        }
    }

    public void validar(String bam, String tipo, Double volumeMl) {
        if (bam == null || bam.isBlank() || tipo == null || tipo.isBlank()) {
            throw erro(Response.Status.BAD_REQUEST, "BAM e tipo do lançamento são obrigatórios.");
        }
        if (volumeMl == null || volumeMl.isNaN() || volumeMl.isInfinite() || volumeMl < 0) {
            throw erro(Response.Status.BAD_REQUEST, "Informe um volume igual ou maior que zero.");
        }
    }

    /**
     * Grava quem fez, para qual paciente, o que fez e os valores (antes e depois), na auditoria do
     * balanço e no log do sistema. Roda na transação da ação: se o log falhar, a ação também não grava.
     */
    @Transactional
    public void auditar(AuthenticatedUser user, String bam, LocalDate folha, String evento, String descricao) {
        BalancoHidricoAuditoria a = new BalancoHidricoAuditoria();
        a.bam = bam;
        a.data = folha == null ? LocalDate.now() : folha;
        a.tipo = evento;
        a.descricao = descricao;
        a.destino = "Balanço hídrico";
        if (user != null) {
            a.profissional = limitar(user.nome(), 150);
            a.matricula = limitar(user.matricula(), 40);
            a.unidade = limitar(user.unidade(), 80);
        }
        a.persist();

        LocalDateTime agora = LocalDateTime.now();
        LogDto log = new LogDto();
        log.setData(agora.toLocalDate());
        log.setHora(agora.format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(a.unidade);
        log.setEvento(textoLog(a, paciente(bam)));
        logService.salvarLog(log);
    }

    static String textoLog(BalancoHidricoAuditoria a, String paciente) {
        String quem = a.profissional == null || a.profissional.isBlank() ? "Profissional não identificado" : a.profissional;
        String matricula = a.matricula == null || a.matricula.isBlank() ? "" : " (mat. " + a.matricula + ")";
        return quem + matricula + ", Balanço hídrico: " + acao(a.tipo) + ": " + a.descricao
            + " — paciente " + paciente + ", BAM " + a.bam
            + ", folha de " + a.data.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
    }

    private static String acao(String tipo) {
        return switch (tipo == null ? "" : tipo) {
            case "ENTRADA_GRAVADA" -> "lançou entrada";
            case "ENTRADA_ALTERADA" -> "alterou entrada";
            case "ENTRADA_REMOVIDA" -> "removeu entrada";
            case "SAIDA_GRAVADA" -> "lançou saída";
            case "SAIDA_ALTERADA" -> "alterou saída";
            case "SAIDA_REMOVIDA" -> "removeu saída";
            case "ANOTACAO_ENFERMAGEM_GRAVADA" -> "gravou anotação de enfermagem";
            case "PESO_REGISTRADO" -> "registrou o peso";
            case "PENDENCIA_CRIADA" -> "criou pendência";
            case "PENDENCIA_ATUALIZADA" -> "atualizou pendência";
            case "FECHAMENTO_PLANTAO" -> "fechou o plantão";
            case "DESBLOQUEIO_PLANTAO" -> "desbloqueou a folha fechada";
            case "VOLUME_MEDICACAO_NAO_LANCADO" -> "não lançou o volume da medicação checada, folha fechada";
            case "TRANSPORTE_SALDO" -> "transportou saldo";
            default -> "registrou " + tipo;
        };
    }

    private String paciente(String bam) {
        try {
            Bam registro = Bam.findById(Integer.parseInt(bam.trim()));
            if (registro != null && registro.getPaciente() != null) {
                String prontuario = registro.getPaciente().getProntuario();
                return registro.getPaciente().getNome()
                    + (prontuario == null || prontuario.isBlank() ? "" : " (pront. " + prontuario + ")");
            }
        } catch (NumberFormatException e) {
            // BAM fora do padrão numérico: segue só com o número.
        }
        return "não localizado";
    }

    /** "vazio" explícito, para o log dizer que o campo foi apagado. */
    public static String valor(String texto) {
        return texto == null || texto.isBlank() ? "vazio" : "\"" + texto.trim() + "\"";
    }

    public static String descrever(String tipo, double volumeMl, String hora, String observacao) {
        return tipo + " · " + volume(volumeMl) + " ml · " + (hora == null ? "--:--" : hora)
            + (observacao == null || observacao.isBlank() ? "" : " · obs.: " + observacao.trim());
    }

    static String volume(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v).replace('.', ',');
    }

    public static WebApplicationException erro(Response.Status status, String mensagem) {
        return new WebApplicationException(mensagem, Response.status(status)
            .type(MediaType.APPLICATION_JSON).entity(Map.of("message", mensagem)).build());
    }

    private static String limitar(String valor, int max) {
        return valor == null || valor.length() <= max ? valor : valor.substring(0, max);
    }
}
