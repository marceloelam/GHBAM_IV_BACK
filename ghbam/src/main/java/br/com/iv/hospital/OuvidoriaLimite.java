package br.com.iv.hospital;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Freio da pagina publica da ouvidoria, so em memoria: o endereco de quem se manifesta nunca vai para o banco nem para o log.
 * O teto por endereco e folgado porque a rede do hospital sai toda por um endereco so.
 */
@ApplicationScoped
public class OuvidoriaLimite {

    private static final long JANELA_MS = 10 * 60 * 1000L;
    static final int ENVIOS = 30;
    static final int CHAVES_ERRADAS = 20;

    private record Conta(int total, long desde) {
    }

    private final Map<String, Conta> contas = new ConcurrentHashMap<>();

    void exigir(String tipo, String ip, int maximo) {
        Conta c = contas.get(tipo + ip);
        if (c != null && c.total() >= maximo && System.currentTimeMillis() - c.desde() < JANELA_MS) {
            throw HospErro.demais("Muitas tentativas seguidas. Espere alguns minutos e tente de novo.");
        }
    }

    void contar(String tipo, String ip) {
        long agora = System.currentTimeMillis();
        contas.entrySet().removeIf(e -> agora - e.getValue().desde() >= JANELA_MS);
        contas.merge(tipo + ip, new Conta(1, agora), (a, b) -> new Conta(a.total() + 1, a.desde()));
    }
}
