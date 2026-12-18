package br.com.iv.util;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.IntConsumer;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Fila global das chamadas de IA dos RAGs. O limite do Groq (tokens por minuto) vale para a
 * chave inteira, nao por usuario; entao cada chamada reserva seu consumo estimado numa janela
 * deslizante de 60 s e espera a vez em vez de falhar com 429/413. Se a espera passar do maximo,
 * devolve {@link IaOcupadaException} com o tempo estimado.
 */
@ApplicationScoped
public class FilaIa {

    private static final long JANELA_MS = 60_000L;

    @ConfigProperty(name = "ghbam.ia.fila.tokens-por-minuto", defaultValue = "7000")
    int tokensPorMinuto;

    @ConfigProperty(name = "ghbam.ia.fila.espera-maxima-seg", defaultValue = "20")
    int esperaMaximaSeg;

    /** Reservas {inicioMs, tokens}, em ordem crescente de inicio. */
    private final List<long[]> reservas = new ArrayList<>();

    /** Estimativa de tokens: ~3,5 caracteres por token na entrada + o max_tokens da saida. */
    public static int estimarTokens(List<Map<String, String>> mensagens, int maxTokens) {
        long chars = 0;
        if (mensagens != null) {
            for (Map<String, String> m : mensagens) {
                String c = m.get("content");
                if (c != null) chars += c.length();
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, chars * 10 / 35 + maxTokens);
    }

    /**
     * Reserva a vez e devolve quantos ms esperar antes de chamar a IA (0 = pode ir agora).
     * @throws IaOcupadaException se a espera passar do maximo configurado
     */
    synchronized long reservar(int tokensEstimados, long agoraMs) {
        int orcamento = Math.max(1000, tokensPorMinuto);
        int tokens = Math.min(Math.max(tokensEstimados, 1), orcamento);
        reservas.removeIf(r -> r[0] <= agoraMs - JANELA_MS);

        long t = agoraMs;
        if (!reservas.isEmpty()) {
            t = Math.max(t, reservas.get(reservas.size() - 1)[0]);
        }
        while (true) {
            long soma = 0;
            long maisAntiga = Long.MAX_VALUE;
            for (long[] r : reservas) {
                if (r[0] > t - JANELA_MS && r[0] <= t) {
                    soma += r[1];
                    maisAntiga = Math.min(maisAntiga, r[0]);
                }
            }
            if (soma + tokens <= orcamento || maisAntiga == Long.MAX_VALUE) break;
            t = maisAntiga + JANELA_MS;
        }

        long espera = t - agoraMs;
        if (espera > esperaMaximaSeg * 1000L) {
            throw new IaOcupadaException((int) Math.max(1, (espera + 999) / 1000));
        }
        reservas.add(new long[] {t, tokens});
        return espera;
    }

    /**
     * Espera a vez na fila e executa a chamada. {@code aoEsperar} recebe os segundos de espera
     * (so quando passa de 1 s), para a tela mostrar "aguardando a vez".
     */
    public <T> T executar(List<Map<String, String>> mensagens, int maxTokens,
                          IntConsumer aoEsperar, Callable<T> chamada) throws Exception {
        long espera = reservar(estimarTokens(mensagens, maxTokens), System.currentTimeMillis());
        if (espera > 1000) {
            if (aoEsperar != null) aoEsperar.accept((int) ((espera + 999) / 1000));
            try {
                Thread.sleep(espera);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Consulta interrompida enquanto aguardava a IA.", e);
            }
        }
        return chamada.call();
    }

    /**
     * Texto claro para o profissional quando o provedor recusa por limite (429/413) ou quando a
     * fila esta cheia; null se o erro for de outra natureza.
     */
    public static String mensagemAmigavel(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IaOcupadaException) return t.getMessage();
            String m = t.getMessage();
            if (m == null) continue;
            if (m.contains(": 429 ") || m.contains(": 413 ") || m.contains("rate_limit")
                || m.contains("Rate limit") || m.contains("tokens per minute")) {
                return "O limite de uso da IA foi atingido por alguns instantes. "
                    + "Aguarde cerca de 1 minuto e pergunte de novo.";
            }
        }
        return null;
    }
}
