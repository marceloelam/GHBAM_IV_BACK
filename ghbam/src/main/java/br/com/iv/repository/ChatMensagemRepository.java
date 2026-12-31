package br.com.iv.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import br.com.iv.entity.ChatMensagem;
import br.com.iv.scheduler.VigilanciaAlertaAutomaticoJob;
import io.quarkus.hibernate.orm.panache.PanacheRepository;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class ChatMensagemRepository implements PanacheRepository<ChatMensagem> {

    /** Janela da conversa: cobre o plantão que vira a noite (antes sumia tudo à meia-noite). */
    private static final int HORAS_JANELA = 48;
    /** Até onde o botão "Carregar anteriores" vai. */
    private static final int DIAS_ANTERIORES = 30;

    private static LocalDateTime inicioJanela() {
        return LocalDateTime.now().minusHours(HORAS_JANELA);
    }

    // desdeId > 0: só as mensagens novas (busca incremental do frontend); 0 = toda a janela.

    public List<ChatMensagem> listarSala(String unidade, String sala, int limite) {
        return listarSala(unidade, sala, 0, limite);
    }

    public List<ChatMensagem> listarSala(String unidade, String sala, int desdeId, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'room' and sala = ?2 and criadoEm >= ?3 and idchatmensagem > ?4 order by criadoEm desc",
                unidade,
                sala,
                inicioJanela(),
                desdeId
        ).page(0, limite).list();
    }

    public List<ChatMensagem> listarPrivado(String unidade, String atual, String destinatario, int limite) {
        return listarPrivado(unidade, atual, destinatario, 0, limite);
    }

    public List<ChatMensagem> listarPrivado(String unidade, String atual, String destinatario, int desdeId, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'private' and ((remetenteMatricula = ?2 and destinatarioMatricula = ?3) or (remetenteMatricula = ?3 and destinatarioMatricula = ?2)) and criadoEm >= ?4 and idchatmensagem > ?5 order by criadoEm desc",
                unidade,
                atual,
                destinatario,
                inicioJanela(),
                desdeId
        ).page(0, limite).list();
    }

    /** Página anterior da sala (id menor que o mais antigo da tela). */
    public List<ChatMensagem> listarSalaAnteriores(String unidade, String sala, int antesDeId, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'room' and sala = ?2 and criadoEm >= ?3 and idchatmensagem < ?4 order by idchatmensagem desc",
                unidade,
                sala,
                LocalDateTime.now().minusDays(DIAS_ANTERIORES),
                antesDeId
        ).page(0, limite).list();
    }

    /** Página anterior da conversa privada. */
    public List<ChatMensagem> listarPrivadoAnteriores(String unidade, String atual, String destinatario, int antesDeId, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'private' and ((remetenteMatricula = ?2 and destinatarioMatricula = ?3) or (remetenteMatricula = ?3 and destinatarioMatricula = ?2)) and criadoEm >= ?4 and idchatmensagem < ?5 order by idchatmensagem desc",
                unidade,
                atual,
                destinatario,
                LocalDateTime.now().minusDays(DIAS_ANTERIORES),
                antesDeId
        ).page(0, limite).list();
    }

    /**
     * Reenvio depois de falha de rede: a primeira tentativa pode ter sido gravada e só a resposta se
     * perdeu. Devolve a mensagem igual já gravada desde a primeira tentativa, para não duplicar.
     */
    public ChatMensagem buscarJaEnviada(ChatMensagem nova, long segundosDesdeTentativa) {
        return find(
                "lower(unidade) = lower(?1) and tipo = ?2 and sala = ?3 and remetenteMatricula = ?4 and destinatarioMatricula = ?5 and mensagem = ?6 and prioridade = ?7 and coalesce(anexoNome, '') = ?8 and criadoEm >= ?9 and coalesce(idbam, 0) = ?10 order by idchatmensagem",
                nova.getUnidade(),
                nova.getTipo(),
                nova.getSala(),
                nova.getRemetenteMatricula(),
                nova.getDestinatarioMatricula(),
                nova.getMensagem(),
                nova.getPrioridade(),
                nova.getAnexoNome() == null ? "" : nova.getAnexoNome(),
                LocalDateTime.now().minusSeconds(segundosDesdeTentativa + 1),
                nova.getIdbam() == null ? 0 : nova.getIdbam()
        ).firstResult();
    }

    /** Conversa sobre um atendimento: salas em que a pessoa entra e privadas de que ela participa. */
    public List<ChatMensagem> listarDoBam(int idbam, String unidade, String matricula, java.util.Set<String> salas, int limite) {
        return find(
                "idbam = ?1 and lower(unidade) = lower(?2) and ((tipo = 'room' and sala in ?3) or (tipo = 'private' and (remetenteMatricula = ?4 or destinatarioMatricula = ?4))) order by idchatmensagem desc",
                idbam, unidade, salas, matricula
        ).page(0, limite).list();
    }

    public List<ChatMensagem> listarPrivadasRecebidas(String unidade, String matricula, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'private' and destinatarioMatricula = ?2 and criadoEm >= ?3 order by criadoEm desc",
                unidade,
                matricula,
                inicioJanela()
        ).page(0, limite).list();
    }

    public List<ChatMensagem> listarPrivadasRecebidas(String matricula, int limite) {
        return listarPrivadasRecebidas(matricula, 0, limite);
    }

    public List<ChatMensagem> listarPrivadasRecebidas(String matricula, int desdeId, int limite) {
        return find(
                "tipo = 'private' and destinatarioMatricula = ?1 and criadoEm >= ?2 and idchatmensagem > ?3 order by criadoEm desc",
                matricula,
                inicioJanela(),
                desdeId
        ).page(0, limite).list();
    }

    /**
     * Urgentes da sala ainda sem ciência (para o alerta em qualquer tela). O alerta automático da
     * vigilância é refeito a cada dia: dele vale só o de hoje, senão o de ontem apareceria junto.
     */
    public List<ChatMensagem> listarUrgentesSala(String unidade, int desdeId, int limite) {
        return find(
                "lower(unidade) = lower(?1) and tipo = 'room' and prioridade = 'URGENTE' and cienciaEm is null and criadoEm >= ?2 and idchatmensagem > ?3 and (remetenteMatricula <> ?4 or criadoEm >= ?5) order by criadoEm desc",
                unidade,
                inicioJanela(),
                desdeId,
                VigilanciaAlertaAutomaticoJob.REMETENTE,
                LocalDate.now().atStartOfDay()
        ).page(0, limite).list();
    }

    /** Marca como lida a mensagem e todas as anteriores do mesmo remetente (antes só a última era marcada). */
    public int marcarVisualizadaAte(int id, String remetente, String matricula) {
        return update("visualizadaEm = ?1 where idchatmensagem <= ?2 and tipo = 'private' and remetenteMatricula = ?3 and destinatarioMatricula = ?4 and visualizadaEm is null",
                LocalDateTime.now(), id, remetente, matricula);
    }

    /** Ciência de urgente: no privado só o destinatário; na sala, qualquer um da unidade (primeiro a assumir). */
    public int registrarCiencia(int id, String matricula, String nome, String unidade) {
        return update("cienciaEm = ?1, cienciaPor = ?2 where idchatmensagem = ?3 and prioridade = 'URGENTE' and cienciaEm is null"
                        + " and ((tipo = 'private' and destinatarioMatricula = ?4) or (tipo = 'room' and lower(unidade) = lower(?5) and remetenteMatricula <> ?4))",
                LocalDateTime.now(), nome, id, matricula, unidade);
    }
}
