package br.com.iv.plataforma;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.mindrot.jbcrypt.BCrypt;

import br.com.iv.security.AuthenticatedUser;
import br.com.iv.util.UnidadeUtil;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/**
 * Credenciais de sistemas integradores (tabela api_cliente, V259). O sistema troca client_id + segredo
 * por um JWT (tipo=cliente) e passa pelas mesmas regras de RBAC e de unidade que um profissional.
 */
@ApplicationScoped
public class ApiClienteService {

    /** Prefixo da "matricula" do cliente: nunca colide com matricula de servidor (so digitos). */
    public static final String PREFIXO = "cliente:";
    public static final String CARGO = "INTEGRACAO";

    // Cliente de integracao nunca recebe poderes de plataforma.
    static final Set<String> PERMISSOES_PROIBIDAS = Set.of("ksuperusuario", "superusuario");

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long CACHE_MS = Duration.ofSeconds(60).toMillis();

    /** vigente = sem prazo ou ainda dentro da validade (decidido pelo banco, ver buscarAtivo). */
    public record Cliente(String clientId, String nome, String unidade, List<String> permissoes, boolean ativo,
            String acesso, boolean vigente) {

        public boolean podeLer() {
            return !ACESSO_ESCRITA.equals(acesso);
        }

        public boolean podeEscrever() {
            return !ACESSO_LEITURA.equals(acesso);
        }
    }

    // Tipo de acesso (coluna acesso, V271). Valor desconhecido/antigo = leitura_escrita.
    public static final String ACESSO_LEITURA = "leitura";
    public static final String ACESSO_ESCRITA = "escrita";
    public static final String ACESSO_LEITURA_ESCRITA = "leitura_escrita";

    // GET legados que GRAVAM e escapam do detector por palavra da auditoria (docs/http-method-migration-plan.md).
    // Integrador "somente leitura" nao pode chama-los. Na duvida, o trecho bloqueia (prefere negar a gravar).
    static final List<String> GET_LEGADO_COM_ESCRITA = List.of(
            "fecharbam", "novosetor", "atualizarespera", "novacor", "/ematendimento/",
            "tratamento/idtratamento", "tratamento/idtrat/", "iditemrecebido", "atualizarobs", "alteraridade",
            "corrigirantigo", "/pw/", "/ativo/", "servidor2/matricula2", "/excluido/", "limparpainel",
            "restaurarinternacao", "novointernado/idbam", "pacientes/opcao", "alterarprontuario",
            "cancelaragendamento", "liberarpaciente");

    /** Validade pedida: em dias a partir de agora, ate o fim de uma data, ou sem prazo (os dois null). */
    record Validade(Integer dias, LocalDate data) {
        static final Validade SEM_PRAZO = new Validade(null, null);
    }

    /**
     * Validade escolhida na tela: 1d, 7d, 30d, 365d, sem (ou vazio = sem prazo) ou data:AAAA-MM-DD (vale ate o fim
     * desse dia). Aqui so valida; a conta e a comparacao ficam no banco (now()), no mesmo relogio de criado_em —
     * ler/gravar TIMESTAMP pelo Java desloca 3 h (quarkus.hibernate-orm.jdbc.timezone=UTC).
     */
    static Validade lerValidade(String validade, LocalDate hoje) {
        String v = validade == null ? "" : validade.trim().toLowerCase(Locale.ROOT);
        switch (v) {
            case "", "sem":
                return Validade.SEM_PRAZO;
            case "1d":
                return new Validade(1, null);
            case "7d":
                return new Validade(7, null);
            case "30d":
                return new Validade(30, null);
            case "365d":
                return new Validade(365, null);
            default:
                break;
        }
        if (v.startsWith("data:")) {
            LocalDate data;
            try {
                data = LocalDate.parse(v.substring(5));
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Data de validade invalida.");
            }
            if (!data.isAfter(hoje)) {
                throw new IllegalArgumentException("A data de validade precisa ser futura.");
            }
            return new Validade(null, data);
        }
        throw new IllegalArgumentException("Validade invalida.");
    }

    // Expressao SQL da validade a partir de dois parametros texto (?d = dias, ?t = data); os dois null = sem prazo.
    private static String sqlValidade(int pDias, int pData) {
        return "CASE WHEN CAST(?" + pDias + " AS INTEGER) IS NOT NULL THEN now() + CAST(?" + pDias
                + " AS INTEGER) * INTERVAL '1 day' WHEN CAST(?" + pData + " AS DATE) IS NOT NULL THEN CAST(?" + pData
                + " AS DATE) + TIME '23:59:59' END";
    }

    private static String textoOuNull(Object o) {
        return o == null ? null : o.toString();
    }

    static String normalizarAcesso(String acesso) {
        String a = acesso == null ? "" : acesso.trim().toLowerCase(Locale.ROOT);
        return ACESSO_LEITURA.equals(a) || ACESSO_ESCRITA.equals(a) ? a : ACESSO_LEITURA_ESCRITA;
    }

    public record Criado(String clientId, String clientSecret) {
    }

    private record EmCache(Cliente cliente, long lidoEm) {
    }

    private final Map<String, EmCache> cache = new ConcurrentHashMap<>();

    @Inject
    EntityManager em;

    /** Lista de permissoes (csv) limpa: minusculas, sem repetidas, sem as de plataforma. */
    static List<String> normalizarPermissoes(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split("[,;\\s]+"))
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                // Permissoes do sistema sao k* (perfil) ou p* (tela): o resto e' descartado.
                .filter(p -> p.matches("[kp][a-z0-9_]{2,59}") && !PERMISSOES_PROIBIDAS.contains(p))
                .distinct()
                .collect(Collectors.toList());
    }

    /** Usuario da requisicao para um cliente ativo (mesmo formato de um profissional). */
    static AuthenticatedUser paraUsuario(Cliente c) {
        Map<String, Boolean> perms = new LinkedHashMap<>();
        c.permissoes().forEach(p -> perms.put(p, true));
        return new AuthenticatedUser("", PREFIXO + c.clientId(), c.nome(), CARGO, c.unidade(), "", "", "", "", "",
                "", "", false, perms);
    }

    static String gerarSegredo() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String gerarClientId() {
        byte[] b = new byte[10];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder("cli_");
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    @Transactional
    public Criado criar(String nome, String unidade, String permissoesCsv, String acesso, String validade,
            String criadoPor) {
        Validade val = lerValidade(validade, LocalDate.now());
        String n = nome == null ? "" : nome.trim();
        String u = UnidadeUtil.normalizar(unidade);
        if (n.isBlank() || u.isBlank()) {
            throw new IllegalArgumentException("Nome e unidade do sistema integrador sao obrigatorios.");
        }
        List<String> perms = normalizarPermissoes(permissoesCsv);
        if (perms.isEmpty()) {
            throw new IllegalArgumentException("Informe ao menos uma permissao (ex.: kenfermagem).");
        }
        String clientId = gerarClientId();
        String segredo = gerarSegredo();
        // Sem tipo informado, o mais restrito (somente leitura).
        String tipo = acesso == null || acesso.isBlank() ? ACESSO_LEITURA : normalizarAcesso(acesso);
        em.createNativeQuery("INSERT INTO api_cliente (client_id, segredo_hash, nome, unidade, permissoes, criado_por,"
                + " acesso, valido_ate) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, " + sqlValidade(8, 9) + ")")
                .setParameter(1, clientId)
                .setParameter(2, BCrypt.hashpw(segredo, BCrypt.gensalt()))
                .setParameter(3, n.length() > 120 ? n.substring(0, 120) : n)
                .setParameter(4, u)
                .setParameter(5, String.join(",", perms))
                .setParameter(6, criadoPor)
                .setParameter(7, tipo)
                // Texto (ou null) + CAST no SQL: null tipado sem depender do driver.
                .setParameter(8, textoOuNull(val.dias()))
                .setParameter(9, textoOuNull(val.data()))
                .executeUpdate();
        return new Criado(clientId, segredo);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listar() {
        // Datas como texto do proprio banco: via JDBC (jdbc.timezone=UTC) chegavam 3 h atrasadas na tela.
        List<Object[]> linhas = em.createNativeQuery("SELECT client_id, nome, unidade, permissoes, ativo, criado_por,"
                + " to_char(criado_em, 'YYYY-MM-DD\"T\"HH24:MI:SS'), to_char(ultimo_uso, 'YYYY-MM-DD\"T\"HH24:MI:SS'),"
                + " acesso, to_char(valido_ate, 'YYYY-MM-DD\"T\"HH24:MI:SS'),"
                + " (valido_ate IS NOT NULL AND valido_ate <= now()) FROM api_cliente ORDER BY criado_em DESC")
                .getResultList();
        return linhas.stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("clientId", l[0]);
            m.put("nome", l[1]);
            m.put("unidade", l[2]);
            m.put("permissoes", l[3]);
            m.put("ativo", l[4]);
            m.put("criadoPor", l[5]);
            m.put("criadoEm", l[6] == null ? null : l[6].toString());
            m.put("ultimoUso", l[7] == null ? null : l[7].toString());
            m.put("acesso", normalizarAcesso(l[8] == null ? null : l[8].toString()));
            m.put("validoAte", l[9]);
            m.put("vencido", Boolean.TRUE.equals(l[10]));
            return m;
        }).collect(Collectors.toList());
    }

    @Transactional
    public boolean desativar(String clientId) {
        int n = em.createNativeQuery("UPDATE api_cliente SET ativo = FALSE WHERE client_id = ?1")
                .setParameter(1, clientId).executeUpdate();
        cache.remove(clientId);
        return n > 0;
    }

    /** Nova validade (mesmos codigos do cadastro), sem trocar o segredo. So para cliente ativo. */
    @Transactional
    public boolean renovar(String clientId, String validade) {
        Validade val = lerValidade(validade, LocalDate.now());
        int n = em.createNativeQuery("UPDATE api_cliente SET valido_ate = " + sqlValidade(2, 3)
                + " WHERE client_id = ?1 AND ativo")
                .setParameter(1, clientId)
                .setParameter(2, textoOuNull(val.dias()))
                .setParameter(3, textoOuNull(val.data()))
                .executeUpdate();
        cache.remove(clientId);
        return n > 0;
    }

    /** Cliente ativo cujo segredo confere, ou null. */
    @Transactional
    public Cliente autenticar(String clientId, String segredo) {
        if (clientId == null || segredo == null || clientId.isBlank() || segredo.isBlank()) {
            return null;
        }
        List<?> linhas = em.createNativeQuery("SELECT segredo_hash FROM api_cliente WHERE client_id = ?1 AND ativo")
                .setParameter(1, clientId.trim()).setMaxResults(1).getResultList();
        if (linhas.isEmpty() || linhas.get(0) == null) {
            return null;
        }
        boolean confere;
        try {
            confere = BCrypt.checkpw(segredo, linhas.get(0).toString());
        } catch (IllegalArgumentException e) {
            confere = false;
        }
        if (!confere) {
            return null;
        }
        em.createNativeQuery("UPDATE api_cliente SET ultimo_uso = now() WHERE client_id = ?1")
                .setParameter(1, clientId.trim()).executeUpdate();
        cache.remove(clientId.trim());
        return buscarAtivo(clientId.trim());
    }

    /** Cliente ativo (cache de 60 s; desativar vale em ate 1 minuto), ou null. */
    public Cliente buscarAtivo(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        long agora = System.currentTimeMillis();
        EmCache c = cache.get(clientId);
        if (c != null && agora - c.lidoEm() < CACHE_MS) {
            return dentroDaValidade(c.cliente());
        }
        List<?> linhas = em.createNativeQuery("SELECT client_id, nome, unidade, permissoes, ativo, acesso,"
                + " (valido_ate IS NULL OR valido_ate > now()) FROM api_cliente WHERE client_id = ?1")
                .setParameter(1, clientId).setMaxResults(1).getResultList();
        Cliente cliente = null;
        if (!linhas.isEmpty() && linhas.get(0) instanceof Object[] l && Boolean.TRUE.equals(l[4])) {
            cliente = new Cliente(String.valueOf(l[0]), String.valueOf(l[1]), String.valueOf(l[2]),
                    normalizarPermissoes(l[3] == null ? "" : l[3].toString()), true,
                    normalizarAcesso(l[5] == null ? null : l[5].toString()), Boolean.TRUE.equals(l[6]));
        }
        cache.put(clientId, new EmCache(cliente, agora));
        return dentroDaValidade(cliente);
    }

    /**
     * Motivo para barrar a chamada pelo tipo de acesso, ou null se pode seguir. Consulta = GET/HEAD que nao seja
     * GET legado com escrita (mesmo detector da auditoria). "Quem sou eu" (seguranca/contexto) vale sempre.
     */
    public static String bloqueioPorAcesso(String acesso, String method, String path) {
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if ("OPTIONS".equals(m)) {
            return null;
        }
        String p = path == null ? "" : path.trim().replaceAll("^/+", "").toLowerCase(Locale.ROOT);
        if (p.startsWith("seguranca/contexto")) {
            return null;
        }
        boolean consulta = ("GET".equals(m) || "HEAD".equals(m)) && !br.com.iv.security.AuditRequestFilter.isLegacyGetWrite(p)
                && GET_LEGADO_COM_ESCRITA.stream().noneMatch(p::contains);
        String a = normalizarAcesso(acesso);
        if (ACESSO_LEITURA.equals(a) && !consulta) {
            return "Sistema integrador com acesso somente de leitura";
        }
        if (ACESSO_ESCRITA.equals(a) && consulta) {
            return "Sistema integrador com acesso somente de escrita";
        }
        return null;
    }

    // Vencido conta como inativo: token novo recusado e token ja emitido para de valer (checado a cada chamada;
    // como no Desativar, o cache de 60 s pode estender o acesso por ate 1 minuto).
    private static Cliente dentroDaValidade(Cliente c) {
        return c != null && c.vigente() ? c : null;
    }

    /** Usuario para o token de cliente (claim clientId), ou null se o cliente nao existe/esta inativo. */
    public AuthenticatedUser usuarioDoCliente(String clientId) {
        Cliente c = buscarAtivo(clientId);
        return c == null ? null : paraUsuario(c);
    }
}
