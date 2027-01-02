package br.com.iv.security;

import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import br.com.iv.ad.UsuarioAdRegras;
import br.com.iv.entity.Servidor;
import br.com.iv.entity.Servidor2;
import br.com.iv.repository.Servidor2Repository;
import br.com.iv.repository.ServidorRepository;
import br.com.iv.service.SessaoAtivaService;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.jwt.auth.principal.ParseException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.HttpHeaders;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.mindrot.jbcrypt.BCrypt;

@ApplicationScoped
public class SecurityPermissionService {

    // Uma tela abre varias APIs em paralelo. Durante essa rajada, usuario,
    // senha inicial e permissoes sao os mesmos. Dois segundos eliminam as
    // consultas/BCrypt duplicados sem manter autorizacao obsoleta por longo tempo.
    private static final long USER_CACHE_TTL_MS = 2_000;
    private static final int USER_CACHE_MAX_ENTRIES = 2_048;
    private final ExpiringRequestCache<String, AuthenticatedUser> userCache =
            new ExpiringRequestCache<>(USER_CACHE_TTL_MS, USER_CACHE_MAX_ENTRIES);

    @Inject
    ServidorRepository servidorRepository;

    @Inject
    Servidor2Repository servidor2Repository;

    @Inject
    JWTParser jwtParser;

    @Inject
    JsonWebToken currentToken;

    @Inject
    TokenRevocationService tokenRevocationService;

    @Inject
    SessaoAtivaService sessaoAtivaService;

    // Sistemas integradores (token tipo=cliente): nao tem servidor nem sessao de pessoa.
    @Inject
    br.com.iv.plataforma.ApiClienteService apiClienteService;

    @Inject
    EntityManager em;

    // Sem a tabela (antes da V243) a consulta abortaria a transacao do chamador: confere uma vez com to_regclass.
    private volatile boolean tabelaCoordenacaoPronta;

    @Inject
    br.com.iv.repository.ServidorUnidadeRepository servidorUnidadeRepository;

    @Inject
    br.com.iv.service.InatividadeAcessoService inatividadeAcessoService;

    @Inject
    br.com.iv.ad.SemAdValidadeService semAdValidadeService;

    /** "-" ou isenção provisória de AD vencida (7 dias, V274). */
    private boolean usuarioAdSemAcesso(Servidor servidor) {
        return UsuarioAdRegras.bloqueado(servidor.getUsuarioad())
                // Null só fora do CDI (testes que instanciam com new).
                || (semAdValidadeService != null && semAdValidadeService.expirada(servidor));
    }

    /**
     * Coordena algum setor numa unidade a que ainda tem acesso (setor_coordenacao): libera o menu e as rotas de
     * coordenacao-setor. Conta inativa/bloqueada ou transferida para outra unidade nao conta.
     */
    @SuppressWarnings("unchecked")
    boolean coordenaSetor(Servidor s) {
        if (!acessoPermitido(s)) return false;
        String m = safe(s.getMatricula());
        if (m.isBlank()) return false;
        try {
            if (!tabelaCoordenacaoPronta) {
                tabelaCoordenacaoPronta = Boolean.TRUE.equals(
                        em.createNativeQuery("SELECT to_regclass('setor_coordenacao') IS NOT NULL").getSingleResult());
                if (!tabelaCoordenacaoPronta) return false;
            }
            java.util.List<Object> unidades = em.createNativeQuery(
                    "SELECT DISTINCT unidade FROM setor_coordenacao WHERE matricula = :m AND papel = 'COORDENADOR' AND removido_em IS NULL")
                    .setParameter("m", m).getResultList();
            return unidades.stream().anyMatch(u -> temAcessoAUnidade(s, String.valueOf(u)));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Unidade principal do cadastro ou vinculada em servidor_unidade (mesma regra da troca de unidade). */
    public boolean temAcessoAUnidade(Servidor s, String unidade) {
        if (s == null) return false;
        String u = safe(unidade).split(":")[0].trim();
        if (u.isBlank()) return false;
        String principal = safe(s.getUnidade()).split(":")[0].trim();
        if (principal.equalsIgnoreCase(u)) return true;
        try {
            // Cadastro de acessos (servidor2) também define a unidade: é dele que vêm as listas de servidores da unidade.
            Servidor2 s2 = servidor2Repository.localizarMatricula(safe(s.getMatricula()));
            if (s2 != null && safe(s2.getUnidade()).split(":")[0].trim().equalsIgnoreCase(u)) return true;
            return servidorUnidadeRepository.pertenceAUnidade(s.getIdservidor(), u);
        } catch (RuntimeException e) {
            return false;
        }
    }

    @ConfigProperty(name = "ghbam.security.legacy-header-auth.enabled", defaultValue = "false")
    boolean legacyHeaderAuthEnabled;

    public AuthenticatedUser authenticate(String matricula, String senha) {
        return authenticate(matricula, senha, "");
    }

    @Transactional
    public AuthenticatedUser authenticate(String matricula, String senha, String senhaMontada) {
        Servidor servidor = servidorRepository.localizarMatricula(safe(matricula));
        if (!acessoPermitido(servidor)) {
            return null;
        }
        String storedPassword = safe(servidor.getPwd());
        String requestedPassword = safe(senha);
        boolean jaConferidaNoBcrypt = false;
        if (requestedPassword.isBlank() && !safe(senhaMontada).isBlank()) {
            requestedPassword = resolvePasswordFromKeypad(storedPassword, senhaMontada);
            // No caminho bcrypt o candidato devolvido ja passou no checkpw;
            // repetir custaria mais um hash a toa.
            jaConferidaNoBcrypt = !requestedPassword.isBlank() && isBcryptHash(storedPassword);
        }
        if (!jaConferidaNoBcrypt && !passwordMatches(storedPassword, requestedPassword)) {
            return null;
        }
        migrarSenhaParaBcryptSeNecessario(servidor, storedPassword, requestedPassword);
        // A senha em texto ja esta conferida aqui: comparar direto evita outro
        // BCrypt.checkpw("123456", hash) so para saber se ainda e a padrao.
        return fromServidor(servidor, "123456".equals(requestedPassword));
    }

    /**
     * Login recusado so pelo usuario AD bloqueado ('-'): cadastro ativo e senha correta. So nesse caso o
     * login pode dizer o motivo; senha errada continua com a recusa generica (nao revela o cadastro).
     */
    public boolean senhaConfereMasSemAd(String matricula, String senha, String senhaMontada) {
        Servidor servidor = servidorRepository.localizarMatricula(safe(matricula));
        if (servidor == null || !Boolean.TRUE.equals(servidor.getAtivo())
                || !usuarioAdSemAcesso(servidor)) {
            return false;
        }
        String storedPassword = safe(servidor.getPwd());
        String requestedPassword = safe(senha);
        if (requestedPassword.isBlank() && !safe(senhaMontada).isBlank()) {
            requestedPassword = resolvePasswordFromKeypad(storedPassword, senhaMontada);
            if (!requestedPassword.isBlank() && isBcryptHash(storedPassword)) {
                return true;
            }
        }
        return passwordMatches(storedPassword, requestedPassword);
    }

    // Reutilizado tambem fora do login (RbacRequestFilter, a cada requisicao
    // autenticada): como e derivado so do hash salvo, da pra saber se a senha
    // "de fabrica" ainda esta em vigor sem precisar da senha em texto que o
    // usuario digitou no momento do login.
    private boolean senhaAindaEhPadrao(String storedPassword) {
        String stored = safe(storedPassword);
        if (isBcryptHash(stored)) {
            try {
                return BCrypt.checkpw("123456", stored);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return "123456".equals(stored) || "123456".equals(decodedPassword(stored));
    }

    // Migracao transparente: no primeiro login bem-sucedido de cada usuario
    // apos este deploy, a senha em texto/Base64 vira hash bcrypt. Ninguem
    // precisa trocar senha nem ser avisado - so acontece na hora que o
    // login ja deu certo pelo metodo antigo.
    private void migrarSenhaParaBcryptSeNecessario(Servidor servidor, String storedPassword, String resolvedPlaintext) {
        if (isBcryptHash(storedPassword) || resolvedPlaintext == null || resolvedPlaintext.isBlank()) {
            return;
        }
        servidor.setPwd(BCrypt.hashpw(resolvedPlaintext, BCrypt.gensalt()));
        servidor.persist();
    }

    public AuthenticatedUser resolve(ContainerRequestContext requestContext) {
        AuthenticatedUser usuario = resolveFromHeaderLookup(requestContext::getHeaderString);
        // Troca de unidade so muda o claim "unidade" do JWT (assinado, emitido apos validar o acesso).
        // Sem isto, user.unidade() devolvia sempre a unidade do cadastro e as telas ignoravam a troca.
        if (usuario != null && !safe(usuario.matricula()).isBlank()) {
            String authorization = requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);
            if (clienteDoAuthorization(authorization) == null) {
                String daSessao = unidadeDoAuthorization(authorization);
                if (!daSessao.isBlank() && !daSessao.equals(usuario.unidade())) {
                    return usuario.comUnidade(daSessao);
                }
            }
        }
        return usuario;
    }

    // Mesma resolucao de resolve(ContainerRequestContext), pra uso fora do
    // RbacRequestFilter - GerarToken (troca de unidade, minhas-unidades) fica
    // no prefixo publico "auth" e por isso nunca passa pelo filtro, mas
    // precisa do mesmo fallback por header legado (X-GHBAM-MATRICULA) que o
    // resto do app usa quando a sessao Bearer esta orfa/inativa.
    public AuthenticatedUser resolveFromHeaders(jakarta.ws.rs.core.HttpHeaders httpHeaders) {
        return resolveFromHeaderLookup(httpHeaders::getHeaderString);
    }

    // Matricula de um Bearer de PESSOA valido e ativo; "" quando a requisicao veio pelo
    // header legado (X-GHBAM-MATRICULA), por token de sistema integrador ou sem token.
    // Usado por operacoes que agem em nome do profissional com validade legal
    // (assinatura ICP-Brasil feita no servidor): header legado nunca basta.
    public String matriculaDoBearerValido(ContainerRequestContext requestContext) {
        String authorization = requestContext == null ? null : requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);
        String bearerToken = bearerToken(authorization);
        if (bearerToken.isBlank() || clienteDoAuthorization(authorization) != null) {
            return "";
        }
        if (tokenRevocationService.isAuthorizationRevoked(authorization) || !sessaoAtivaService.tokenAtivo(bearerToken)) {
            return "";
        }
        return identityFromAuthorization(authorization).matricula();
    }

    private AuthenticatedUser resolveFromHeaderLookup(java.util.function.Function<String, String> headerLookup) {
        String authorization = headerLookup.apply(HttpHeaders.AUTHORIZATION);
        String bearerToken = bearerToken(authorization);

        if (!bearerToken.isBlank()) {
            String clientId = clienteDoAuthorization(authorization);
            if (clientId != null) {
                if (tokenRevocationService.isAuthorizationRevoked(authorization) || apiClienteService == null) {
                    return AuthenticatedUser.empty();
                }
                AuthenticatedUser cliente = apiClienteService.usuarioDoCliente(clientId);
                return cliente == null ? AuthenticatedUser.empty() : cliente;
            }
            boolean bearerValido = !tokenRevocationService.isAuthorizationRevoked(authorization) && sessaoAtivaService.tokenAtivo(bearerToken);
            if (bearerValido) {
                TokenIdentity tokenIdentity = identityFromAuthorization(authorization);
                if (!tokenIdentity.matricula().isBlank()) {
                    return findServidorAtivo(tokenIdentity.matricula(), tokenIdentity.senhaInicial());
                }
            }
            // Bearer presente mas invalido/revogado/sem matricula: nao aceitar fallback por header em producao.
        }

        if (!legacyHeaderAuthEnabled) {
            return AuthenticatedUser.empty();
        }

        String matricula = sanitizarMatriculaHeader(headerLookup.apply("X-GHBAM-MATRICULA"));
        if (matricula.isBlank()) {
            return AuthenticatedUser.empty();
        }
        return findServidorAtivo(matricula);
    }

    // Quando o header X-GHBAM-MATRICULA chega duplicado na mesma requisicao
    // (dois interceptadores de fetch/axios no frontend setando o mesmo header
    // sem coordenacao), o RestEasy junta os valores repetidos com ", "
    // (ex.: "852852, 852852"), o que nunca bate com nenhuma matricula real no
    // banco e derruba a resolucao do usuario (missing-user) mesmo com sessao
    // valida. Matricula nunca contem virgula de verdade, entao pegar so o
    // primeiro token normaliza o caso duplicado sem afetar o caso normal.
    private String sanitizarMatriculaHeader(String value) {
        String raw = safe(value);
        if (raw.isBlank()) return "";
        int virgula = raw.indexOf(',');
        return virgula >= 0 ? safe(raw.substring(0, virgula)) : raw;
    }

    // Claim personalizada pode vir como jakarta.json.JsonString (toString com aspas) ou String.
    static String textoDoClaim(Object valor) {
        if (valor == null) {
            return "";
        }
        if (valor instanceof jakarta.json.JsonString js) {
            return js.getString().trim();
        }
        String s = valor.toString().trim();
        return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    /** clientId do token de sistema integrador (claim tipo=cliente, assinatura valida), ou null. */
    String clienteDoAuthorization(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        try {
            JsonWebToken token = jwtParser.parse(authorization.substring(7).trim());
            if (!"cliente".equals(textoDoClaim(token.getClaim("tipo")))) {
                return null;
            }
            String clientId = textoDoClaim(token.getClaim("clientId"));
            return clientId.isBlank() ? null : clientId;
        } catch (ParseException | RuntimeException e) {
            return null;
        }
    }

    public boolean isAuthorizationRevokedOrInactive(String authorization) {
        String clientId = clienteDoAuthorization(authorization);
        if (clientId != null) {
            // Cliente nao tem "sessao ativa" de pessoa: vale enquanto nao revogado e o cadastro estiver ativo.
            return tokenRevocationService.isAuthorizationRevoked(authorization)
                    || apiClienteService == null || apiClienteService.buscarAtivo(clientId) == null;
        }
        String bearerToken = bearerToken(authorization);
        return !bearerToken.isBlank()
                && (tokenRevocationService.isAuthorizationRevoked(authorization) || !sessaoAtivaService.tokenAtivo(bearerToken));
    }

    // Variante usada apenas no endpoint de troca da propria senha
    // (servidor/{matricula}/senha/{pwd}). O usuario e obrigado a trocar a senha
    // inicial; se a sessao dele foi encerrada por um novo login em outra aba/
    // dispositivo, o Bearer ainda e' uma prova valida de autenticacao (nao
    // revogado, nao expirado) e nao deve travar o fluxo obrigatorio com 401
    // SESSAO_ENCERRADA. A checagem de sessao ativa continua valendo para todas
    // as demais rotas via isAuthorizationRevokedOrInactive().
    public AuthenticatedUser resolveForPasswordChange(ContainerRequestContext requestContext) {
        String authorization = requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);
        String bearerToken = bearerToken(authorization);

        if (!bearerToken.isBlank() && !tokenRevocationService.isAuthorizationRevoked(authorization)) {
            TokenIdentity tokenIdentity = identityFromAuthorization(authorization);
            if (tokenIdentity.matricula().isBlank()) {
                tokenIdentity = identityFromToken(currentToken);
            }
            if (!tokenIdentity.matricula().isBlank()) {
                return findServidorAtivo(tokenIdentity.matricula(), tokenIdentity.senhaInicial());
            }

        }

        if (!legacyHeaderAuthEnabled) {
            return AuthenticatedUser.empty();
        }

        String matricula = sanitizarMatriculaHeader(requestContext.getHeaderString("X-GHBAM-MATRICULA"));
        if (matricula.isBlank()) {
            return AuthenticatedUser.empty();
        }
        return findServidorAtivo(matricula);
    }

    private AuthenticatedUser findServidorAtivo(String matricula) {
        return findServidorAtivo(matricula, null);
    }

    private AuthenticatedUser findServidorAtivo(String matricula, Boolean senhaInicialToken) {
        String normalized = safe(matricula);
        if (normalized.isBlank()) {
            return AuthenticatedUser.empty();
        }
        return userCache.get(normalized, ignored -> loadServidorAtivo(normalized, senhaInicialToken));
    }

    private AuthenticatedUser loadServidorAtivo(String matricula, Boolean senhaInicialToken) {
        Servidor servidor = servidorRepository.localizarMatricula(matricula);
        if (!acessoPermitido(servidor)) {
            return AuthenticatedUser.empty();
        }
        return senhaInicialToken == null
                ? fromServidor(servidor)
                : fromServidor(servidor, senhaInicialToken);
    }

    public boolean acessoPermitido(Servidor servidor) {
        return servidor != null
                && Boolean.TRUE.equals(servidor.getAtivo())
                && !usuarioAdSemAcesso(servidor)
                // 60 dias sem acesso (V265): suspensa até um líder reativar.
                // Null só fora do CDI (testes que instanciam com new): aí não há controle de inatividade.
                && (inatividadeAcessoService == null || !inatividadeAcessoService.suspensa(servidor));
    }

    /** Senha confere, mas a conta está suspensa por inatividade: o login mostra o motivo e registra no log. */
    @Transactional
    public boolean senhaConfereMasSuspensaInatividade(String matricula, String senha, String senhaMontada) {
        Servidor servidor = servidorRepository.localizarMatricula(safe(matricula));
        if (servidor == null || !Boolean.TRUE.equals(servidor.getAtivo())
                || usuarioAdSemAcesso(servidor)
                || inatividadeAcessoService == null || !inatividadeAcessoService.suspensa(servidor)) {
            return false;
        }
        String storedPassword = safe(servidor.getPwd());
        String requestedPassword = safe(senha);
        boolean confere;
        if (requestedPassword.isBlank() && !safe(senhaMontada).isBlank()) {
            requestedPassword = resolvePasswordFromKeypad(storedPassword, senhaMontada);
            confere = !requestedPassword.isBlank()
                    && (isBcryptHash(storedPassword) || passwordMatches(storedPassword, requestedPassword));
        } else {
            confere = passwordMatches(storedPassword, requestedPassword);
        }
        if (confere) {
            br.com.iv.service.LogSistemaRegistro.registrar(em, servidor.getUnidade(), servidor.getNome(), servidor.getMatricula(),
                    "Login recusado: conta suspensa por inatividade (60 dias sem acesso)");
        }
        return confere;
    }

    public void invalidateUserCache(String matricula) {
        userCache.invalidate(safe(matricula));
    }

    public AuthenticatedUser findByMatricula(String matricula) {
        Servidor servidor = servidorRepository.localizarMatricula(safe(matricula));
        return servidor == null ? AuthenticatedUser.empty() : fromServidor(servidor);
    }

    public AuthenticatedUser fromServidor(Servidor servidor) {
        if (servidor == null) {
            return AuthenticatedUser.empty();
        }
        return fromServidor(servidor, senhaAindaEhPadrao(servidor.getPwd()));
    }

    public AuthenticatedUser fromServidor(Servidor servidor, boolean senhaInicial) {
        if (servidor == null) {
            return AuthenticatedUser.empty();
        }
        Servidor2 servidor2 = servidor2Repository.localizarMatricula(servidor.getMatricula());
        return new AuthenticatedUser(
                String.valueOf(servidor.getIdservidor()),
                safe(servidor.getMatricula()),
                safe(servidor.getNome()),
                safe(servidor.getCargo()),
                safe(servidor.getUnidade()),
                safe(servidor.getCns()),
                safe(servidor.getCrm()),
                safe(servidor.getCorem()),
                safe(servidor.getCbo()),
                safe(servidor.getEspecialidade()),
                safe(servidor.getFoto()),
                safe(servidor.getUsuarioad()),
                senhaInicial,
                permissions(servidor, servidor2));
    }

    private Map<String, Boolean> permissions(Servidor s, Servidor2 s2) {
        Map<String, Boolean> p = new LinkedHashMap<>();
        put(p, "kadm", s.getAdministracao());
        put(p, "ksubadm", s.getSubadm());
        put(p, "krecepcao", s.getRecepcao());
        put(p, "ktriagem", s.getTriagem());
        put(p, "kmedico", s.getMedico());
        put(p, "kdentista", s.getDentista());
        put(p, "kremedios", s.getRemedios());
        put(p, "kdanfe", s.getDanfe());
        put(p, "klaboratorio", s.getLaboratorio());
        put(p, "krx", s.getRx());
        put(p, "kmedicacao", s.getMedicacao());
        put(p, "ktomografia", s.getTomografia());
        put(p, "kultrassonografia", s.getUltrassonografia());
        put(p, "kenfermagem", s.getEnfermagem());
        put(p, "kfaturamento", s.getFaturamento());
        put(p, "kfarmacia", s.getFarmacia());
        put(p, "kfarmhmsfx", s.getFarmhmsfx());
        put(p, "kfarmcentral", s.getFarmcentral());
        put(p, "kfisioterapia", s.getFisioterapia());
        put(p, "kassistencia", s.getAssistencia());
        put(p, "knutricao", s.getNutricao());
        put(p, "kfonoaudiologia", s.getFonoaudiologia());
        put(p, "kpsicologia", s.getPsicologia());
        put(p, "kfarmaciacentral", s.getFarmcentral());
        put(p, "ktcenfermagem", s.getTcenfermagem());
        put(p, "kcriaragenda", s.getCriaragenda());
        put(p, "kagendarpaciente", s.getAgendarpaciente());
        put(p, "pcoordenadorsetor", coordenaSetor(s));
        put(p, "kconsultorio_admin", s2 != null && Boolean.TRUE.equals(s2.getConsultorioadmin())); // a tela de permissoes grava em servidor2
        put(p, "kconsultorio_recepcao", s2 != null && Boolean.TRUE.equals(s2.getConsultoriorecepcao())); // a tela de permissoes grava em servidor2
        put(p, "kconsultorio_medico", s2 != null && Boolean.TRUE.equals(s2.getConsultoriomedico())); // a tela de permissoes grava em servidor2
        put(p, "kconsultorio_financeiro", s2 != null && Boolean.TRUE.equals(s2.getConsultoriofinanceiro())); // a tela de permissoes grava em servidor2
        put(p, "krh", s.getRh());

        boolean superusuario = s2 != null && Boolean.TRUE.equals(s2.getSuperusuario());
        put(p, "ksuperusuario", superusuario);
        put(p, "superusuario", superusuario);
        put(p, "pcadsalas", s2 != null && Boolean.TRUE.equals(s2.getCadsalas()));
        put(p, "pcadsetores", s2 != null && Boolean.TRUE.equals(s2.getCadsetores()));
        put(p, "pcadusuarios", s2 != null && Boolean.TRUE.equals(s2.getCadusuarios()));
        put(p, "pcadleitos", s2 != null && Boolean.TRUE.equals(s2.getCadleitos()));
        put(p, "pcadsetor", s2 != null && Boolean.TRUE.equals(s2.getCadsetor()));
        put(p, "prestaurarpaciente", s2 != null && Boolean.TRUE.equals(s2.getRestaurarpaciente()));
        put(p, "pbiexecutivo", s2 != null && Boolean.TRUE.equals(s2.getBiexecutivo()));
        put(p, "pnirrestaurarinternacao", s2 != null && Boolean.TRUE.equals(s2.getNirrestaurarinternacao()));
        put(p, "pged", s2 != null && Boolean.TRUE.equals(s2.getGed()));
        put(p, "pgedremover", s2 != null && Boolean.TRUE.equals(s2.getGedremover()));
        put(p, "pgedconsulta", s2 != null && Boolean.TRUE.equals(s2.getGedconsulta()));
        put(p, "pcautela", s2 != null && Boolean.TRUE.equals(s2.getCautela()));
        put(p, "pfarmaciaprodutos", s2 != null && Boolean.TRUE.equals(s2.getFarmaciaprodutos()));
        put(p, "pfarmaciaestoque", s2 != null && Boolean.TRUE.equals(s2.getFarmaciaestoque()));
        put(p, "pfarmaciadispensacao", s2 != null && Boolean.TRUE.equals(s2.getFarmaciadispensacao()));
        put(p, "pfarmaciapermutas", s2 != null && Boolean.TRUE.equals(s2.getFarmaciapermutas()));
        put(p, "pfarmaciaoperacoes", s2 != null && Boolean.TRUE.equals(s2.getFarmaciaoperacoes()));
        put(p, "pfarmaciaavaliacao", s2 != null && Boolean.TRUE.equals(s2.getFarmaciaavaliacao()));
        put(p, "pfarmaciarelatorios", s2 != null && Boolean.TRUE.equals(s2.getFarmaciarelatorios()));
        put(p, "pregrasdose", s2 != null && Boolean.TRUE.equals(s2.getRegrasdose()));
        put(p, "pnir", s2 != null && Boolean.TRUE.equals(s2.getNir()));
        put(p, "ppainelnir", s2 != null && Boolean.TRUE.equals(s2.getPainelnir()));
        put(p, "plocalcenso", s2 != null && Boolean.TRUE.equals(s2.getLocalcenso()));
        put(p, "ppesquisanir", s2 != null && Boolean.TRUE.equals(s2.getPesquisanir()));
        put(p, "pnirrelatorio", s2 != null && Boolean.TRUE.equals(s2.getNirrelatorio()));
        put(p, "pnirlaudointernacao", s2 != null && Boolean.TRUE.equals(s2.getNirlaudointernacao()));
        put(p, "pnirenfermariaseleitos", s2 != null && Boolean.TRUE.equals(s2.getNirenfermariaseleitos()));
        put(p, "pnirhistoricocompleto", s2 != null && Boolean.TRUE.equals(s2.getNirhistoricocompleto()));
        put(p, "psetorcenso", s2 != null && Boolean.TRUE.equals(s2.getSetorcenso()));
        put(p, "pinternadosvisitaimp", s2 != null && Boolean.TRUE.equals(s2.getInternadosvisitaimp()));
        put(p, "pcadunidades", s2 != null && Boolean.TRUE.equals(s2.getCadunidades()));
        put(p, "pauditoriaclinica", s2 != null && Boolean.TRUE.equals(s2.getAuditoriaclinica()));
        put(p, "pintegracaosus", s2 != null && Boolean.TRUE.equals(s2.getIntegracaosus()));
        put(p, "pmigracaodados", s2 != null && Boolean.TRUE.equals(s2.getMigracaodados()));
        put(p, "plistausuarios", s2 != null && Boolean.TRUE.equals(s2.getListausuarios()));
        put(p, "pmapapacientes", s2 != null && Boolean.TRUE.equals(s2.getMapapacientes()));
        put(p, "presumopaciente", s2 != null && Boolean.TRUE.equals(s2.getResumopaciente()));
        put(p, "pbalancohidrico", s2 != null && Boolean.TRUE.equals(s2.getBalancohidrico()));
        put(p, "pccih", s2 != null && Boolean.TRUE.equals(s2.getCcih()));
        put(p, "pdriveenfermagem", s2 != null && Boolean.TRUE.equals(s2.getDriveenfermagem()));
        put(p, "pcaddrives", s2 != null && Boolean.TRUE.equals(s2.getCaddrives()));
        put(p, "pescalaenfermagem", s2 != null && Boolean.TRUE.equals(s2.getEscalaenfermagem()));
        put(p, "pevolucaomultidisciplinar", s2 != null && Boolean.TRUE.equals(s2.getEvolucaomultidisciplinar()));
        put(p, "paguardandoatendimento", s2 != null && Boolean.TRUE.equals(s2.getAguardandoatendimento()));
        put(p, "patendimentoperiodo", s2 != null && Boolean.TRUE.equals(s2.getAtendimentoperiodo()));
        put(p, "pbiometria", s2 != null && Boolean.TRUE.equals(s2.getBiometria()));
        put(p, "pcomunicacaoespecialistas", s2 != null && Boolean.TRUE.equals(s2.getComunicacaoespecialistas()));
        put(p, "pcorrecaobam", s2 != null && Boolean.TRUE.equals(s2.getCorrecaobam()));
        // Item "Enfermarias e Leitos" do menu NIR usa as mesmas APIs da tela original.
        put(p, "penfermariaseleitos", s2 != null && (Boolean.TRUE.equals(s2.getEnfermariaseleitos()) || Boolean.TRUE.equals(s2.getNirenfermariaseleitos())));
        put(p, "pimprimirbam", s2 != null && Boolean.TRUE.equals(s2.getImprimirbam()));
        put(p, "plimparpainel", s2 != null && Boolean.TRUE.equals(s2.getLimparpainel()));
        put(p, "ppacientesematendimento", s2 != null && Boolean.TRUE.equals(s2.getPacientesematendimento()));
        put(p, "ppedidosexame", s2 != null && Boolean.TRUE.equals(s2.getPedidosexame()));
        put(p, "pavaliacaopacienteia_adm", s2 != null && Boolean.TRUE.equals(s2.getAvaliacaopacienteia_adm()));
        put(p, "ppendenciaassinatura", s2 != null && Boolean.TRUE.equals(s2.getPendenciaassinatura()));
        put(p, "phistoricocompleto_adm", s2 != null && Boolean.TRUE.equals(s2.getHistoricocompleto_adm()));
        put(p, "pprontuariocompleto", s2 != null && Boolean.TRUE.equals(s2.getProntuariocompleto()));
        put(p, "pexportardadoslgpd", s2 != null && Boolean.TRUE.equals(s2.getExportardadoslgpd()));
        put(p, "pcomoestaopaciente", s2 != null && Boolean.TRUE.equals(s2.getComoestaopaciente()));
        put(p, "pverificarassinatura", s2 != null && Boolean.TRUE.equals(s2.getVerificarassinatura()));
        put(p, "pragprontuario", s2 != null && Boolean.TRUE.equals(s2.getRagprontuario()));
        put(p, "presumoclinicoia", s2 != null && Boolean.TRUE.equals(s2.getResumoclinicoia()));
        put(p, "ppersonalizacaovisual", s2 != null && Boolean.TRUE.equals(s2.getPersonalizacaovisual()));
        put(p, "ppacs", s2 != null && Boolean.TRUE.equals(s2.getPacs()));
        put(p, "pcentrocirurgico", s2 != null && Boolean.TRUE.equals(s2.getPcentrocirurgico()));
        put(p, "pcirurgiaagendar", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiaagendar()));
        put(p, "pcirurgiaexecutar", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiaexecutar()));
        put(p, "pcirurgiadescrever", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiadescrever()));
        put(p, "pcirurgiaanestesia", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiaanestesia()));
        put(p, "pcirurgiasuspender", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiasuspender()));
        put(p, "pcirurgiaopme", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiaopme()));
        put(p, "pcirurgiasalas", s2 != null && Boolean.TRUE.equals(s2.getPcirurgiasalas()));
        put(p, "pcirurgialistaespera", s2 != null && Boolean.TRUE.equals(s2.getPcirurgialistaespera()));
        put(p, "papoioassistencial", s2 != null && Boolean.TRUE.equals(s2.getPapoioassistencial()));
        put(p, "pcme", s2 != null && Boolean.TRUE.equals(s2.getPcme()));
        put(p, "palmoxarifado", s2 != null && Boolean.TRUE.equals(s2.getPalmoxarifado()));
        put(p, "palmoxpedir", s2 != null && Boolean.TRUE.equals(s2.getPalmoxpedir()));
        put(p, "prhponto", s2 != null && Boolean.TRUE.equals(s2.getPrhponto()));
        put(p, "pprotocoloaprovacao", s2 != null && Boolean.TRUE.equals(s2.getPprotocoloaprovacao()));
        put(p, "pfluxopacientes", s2 != null && Boolean.TRUE.equals(s2.getPfluxopacientes()));
        put(p, "pafastamentosacesso", s2 != null && Boolean.TRUE.equals(s2.getPafastamentosacesso()));
        put(p, "psuporteremoto", s2 != null && Boolean.TRUE.equals(s2.getPsuporteremoto()));
        put(p, "pdrives", s2 != null && Boolean.TRUE.equals(s2.getPdrives()));
        put(p, "plistaagendamentos", s2 != null && Boolean.TRUE.equals(s2.getPlistaagendamentos()));
        put(p, "plocalizaratendimento", s2 != null && Boolean.TRUE.equals(s2.getPlocalizaratendimento()));
        put(p, "pprimeiroatendimento", s2 != null && Boolean.TRUE.equals(s2.getPprimeiroatendimento()));
        put(p, "pvolumepainel", s2 != null && Boolean.TRUE.equals(s2.getPvolumepainel()));
        put(p, "pvisitapacientes", s2 != null && Boolean.TRUE.equals(s2.getPvisitapacientes()));
        put(p, "pmultiassistencia", s2 != null && Boolean.TRUE.equals(s2.getPmultiassistencia()));
        put(p, "pmultifisioterapia", s2 != null && Boolean.TRUE.equals(s2.getPmultifisioterapia()));
        put(p, "pmultifono", s2 != null && Boolean.TRUE.equals(s2.getPmultifono()));
        put(p, "pmultinutricao", s2 != null && Boolean.TRUE.equals(s2.getPmultinutricao()));
        put(p, "pmultipsicologia", s2 != null && Boolean.TRUE.equals(s2.getPmultipsicologia()));
        put(p, "podontologia", s2 != null && Boolean.TRUE.equals(s2.getPodontologia()));
        put(p, "padmissaorn", s2 != null && Boolean.TRUE.equals(s2.getPadmissaorn()));
        put(p, "papac", s2 != null && Boolean.TRUE.equals(s2.getPapac()));
        put(p, "pbpa", s2 != null && Boolean.TRUE.equals(s2.getPbpa()));
        put(p, "pccihresumo", s2 != null && Boolean.TRUE.equals(s2.getPccihresumo()));
        put(p, "pcdsspreventivo", s2 != null && Boolean.TRUE.equals(s2.getPcdsspreventivo()));
        put(p, "pclassificarpaciente", s2 != null && Boolean.TRUE.equals(s2.getPclassificarpaciente()));
        put(p, "pcoleta", s2 != null && Boolean.TRUE.equals(s2.getPcoleta()));
        put(p, "pcorrigirresultados", s2 != null && Boolean.TRUE.equals(s2.getPcorrigirresultados()));
        put(p, "pfarmaciaatendimento", s2 != null && Boolean.TRUE.equals(s2.getPfarmaciaatendimento()));
        put(p, "pfaturamentosus", s2 != null && Boolean.TRUE.equals(s2.getPfaturamentosus()));
        put(p, "pfaturas", s2 != null && Boolean.TRUE.equals(s2.getPfaturas()));
        put(p, "pfichaanestesica", s2 != null && Boolean.TRUE.equals(s2.getPfichaanestesica()));
        put(p, "pimprimiridentificacao", s2 != null && Boolean.TRUE.equals(s2.getPimprimiridentificacao()));
        put(p, "pindicadorescirurgicos", s2 != null && Boolean.TRUE.equals(s2.getPindicadorescirurgicos()));
        put(p, "pinternados", s2 != null && Boolean.TRUE.equals(s2.getPinternados()));
        put(p, "pjornadapa", s2 != null && Boolean.TRUE.equals(s2.getPjornadapa()));
        put(p, "plimitesdose", s2 != null && Boolean.TRUE.equals(s2.getPlimitesdose()));
        put(p, "pmapacirurgico", s2 != null && Boolean.TRUE.equals(s2.getPmapacirurgico()));
        put(p, "pmapaepidemiologico", s2 != null && Boolean.TRUE.equals(s2.getPmapaepidemiologico()));
        put(p, "pmedicacaomaternidade", s2 != null && Boolean.TRUE.equals(s2.getPmedicacaomaternidade()));
        put(p, "pmedicacaopediatria", s2 != null && Boolean.TRUE.equals(s2.getPmedicacaopediatria()));
        put(p, "pmedicacaospa", s2 != null && Boolean.TRUE.equals(s2.getPmedicacaospa()));
        put(p, "pmodelosprescricao", s2 != null && Boolean.TRUE.equals(s2.getPmodelosprescricao()));
        put(p, "ppainelmunicipal", s2 != null && Boolean.TRUE.equals(s2.getPpainelmunicipal()));
        put(p, "ppendenciaspa", s2 != null && Boolean.TRUE.equals(s2.getPpendenciaspa()));
        put(p, "ppepatendimento", s2 != null && Boolean.TRUE.equals(s2.getPpepatendimento()));
        put(p, "pplantaoenfermagem", s2 != null && Boolean.TRUE.equals(s2.getPplantaoenfermagem()));
        put(p, "pprocessosinternacao", s2 != null && Boolean.TRUE.equals(s2.getPprocessosinternacao()));
        put(p, "pproducaoassistencial", s2 != null && Boolean.TRUE.equals(s2.getPproducaoassistencial()));
        put(p, "pprotocolosfluxograma", s2 != null && Boolean.TRUE.equals(s2.getPprotocolosfluxograma()));
        put(p, "praas", s2 != null && Boolean.TRUE.equals(s2.getPraas()));
        put(p, "prealizarexames", s2 != null && Boolean.TRUE.equals(s2.getPrealizarexames()));
        put(p, "preclassificarpaciente", s2 != null && Boolean.TRUE.equals(s2.getPreclassificarpaciente()));
        put(p, "presumodealta", s2 != null && Boolean.TRUE.equals(s2.getPresumodealta()));
        put(p, "psumarioobito", s2 != null && Boolean.TRUE.equals(s2.getPsumarioobito()));
        put(p, "ptiss", s2 != null && Boolean.TRUE.equals(s2.getPtiss()));
        put(p, "phemoterapia", s2 != null && Boolean.TRUE.equals(s2.getPhemoterapia()));
        put(p, "phigienizacao", s2 != null && Boolean.TRUE.equals(s2.getPhigienizacao()));
        put(p, "phigienizacaogestao", s2 != null && Boolean.TRUE.equals(s2.getPhigienizacaogestao()));
        put(p, "plabinterface", s2 != null && Boolean.TRUE.equals(s2.getPlabinterface()));
        put(p, "phemoagencia", s2 != null && Boolean.TRUE.equals(s2.getPhemoagencia()));
        put(p, "ppartograma", s2 != null && Boolean.TRUE.equals(s2.getPpartograma()));
        put(p, "pengclinica", s2 != null && Boolean.TRUE.equals(s2.getPengclinica()));
        put(p, "pengchamado", s2 != null && Boolean.TRUE.equals(s2.getPengchamado()));
        put(p, "pregulacaoexterna", s2 != null && Boolean.TRUE.equals(s2.getPregulacaoexterna()));
        put(p, "pcustos", s2 != null && Boolean.TRUE.equals(s2.getPcustos()));
        put(p, "pouvidoria", s2 != null && Boolean.TRUE.equals(s2.getPouvidoria()));
        put(p, "pouvidorianotifica", s2 != null && Boolean.TRUE.equals(s2.getPouvidorianotifica()));
        put(p, "plavanderia", s2 != null && Boolean.TRUE.equals(s2.getPlavanderia()));
        put(p, "presiduos", s2 != null && Boolean.TRUE.equals(s2.getPresiduos()));
        put(p, "pquimioterapia", s2 != null && Boolean.TRUE.equals(s2.getPquimioterapia()));
        put(p, "phemodialise", s2 != null && Boolean.TRUE.equals(s2.getPhemodialise()));
        put(p, "prelatorioshospitalares", s2 != null && Boolean.TRUE.equals(s2.getPrelatorioshospitalares()));
        put(p, "psnd", s2 != null && Boolean.TRUE.equals(s2.getPsnd()));
        put(p, "prnds", s2 != null && Boolean.TRUE.equals(s2.getPrnds()));
        put(p, "pnsp", s2 != null && Boolean.TRUE.equals(s2.getPnsp()));
        put(p, "pnspgestao", s2 != null && Boolean.TRUE.equals(s2.getPnspgestao()));
        put(p, "pnspclassificar", s2 != null && Boolean.TRUE.equals(s2.getPnspclassificar()));
        put(p, "pnspbloqueado", s2 != null && Boolean.TRUE.equals(s2.getPnspbloqueado()));
        put(p, "pfhirsumarioalta", s2 != null && Boolean.TRUE.equals(s2.getPfhirsumarioalta()));
        put(p, "plogs", s2 != null && Boolean.TRUE.equals(s2.getLogs()));
        put(p, "pminhasassinaturas", s2 != null && Boolean.TRUE.equals(s2.getMinhasassinaturas()));
        put(p, "pavaliacaopacienteia", s2 != null && Boolean.TRUE.equals(s2.getAvaliacaopacienteia()));
        put(p, "pbulario", s2 != null && Boolean.TRUE.equals(s2.getBulario()));
        put(p, "pbulariomedico", s2 != null && Boolean.TRUE.equals(s2.getBulariomedico()));
        put(p, "pciclomedicacao", s2 != null && Boolean.TRUE.equals(s2.getCiclomedicacao()));
        // Item "Histórico completo" do menu NIR usa as mesmas APIs da tela original.
        put(p, "phistoricocompleto", s2 != null && (Boolean.TRUE.equals(s2.getHistoricocompleto()) || Boolean.TRUE.equals(s2.getNirhistoricocompleto())));
        put(p, "psaeenfermagem", s2 != null && Boolean.TRUE.equals(s2.getSaeenfermagem()));
        put(p, "pclassificacaoghbam", s2 != null && Boolean.TRUE.equals(s2.getClassificacaoghbam()));
        put(p, "pclassificacaoghbam_revisar", s2 != null && Boolean.TRUE.equals(s2.getClassificacaoghbam_revisar()));
        put(p, "pclassificacaoghbam_aprovar", s2 != null && Boolean.TRUE.equals(s2.getClassificacaoghbam_aprovar()));
        put(p, "pclassificacaoghbam_admin", s2 != null && Boolean.TRUE.equals(s2.getClassificacaoghbam_admin()));
        put(p, "pclassificacaoghbam_auditar", s2 != null && Boolean.TRUE.equals(s2.getClassificacaoghbam_auditar()));
        put(p, "pcontroleassistencial", s2 != null && Boolean.TRUE.equals(s2.getControleassistencial()));
        put(p, "psinan", s2 != null && Boolean.TRUE.equals(s2.getSinan()));
        put(p, "pdocumentosassistenciais", s2 != null && Boolean.TRUE.equals(s2.getDocumentosassistenciais()));
        put(p, "panotacoesenfermagem", s2 != null && Boolean.TRUE.equals(s2.getAnotacoesenfermagem()));
        put(p, "pmonitoramento", s2 != null && Boolean.TRUE.equals(s2.getMonitoramento()));
        put(p, "pcontroleplantoes", s2 != null && Boolean.TRUE.equals(s2.getControleplantoes()));
        put(p, "pprodutividaderh", s2 != null && Boolean.TRUE.equals(s2.getProdutividaderh()));
        put(p, "ptreinamentocertificacao", s2 != null && Boolean.TRUE.equals(s2.getTreinamentocertificacao()));
        put(p, "pgerenciarcertificados", s2 != null && Boolean.TRUE.equals(s2.getGerenciarcertificados()));
        put(p, "pvigilanciaepidemiologica", s2 != null && Boolean.TRUE.equals(s2.getVigilanciaepidemiologica()));
        put(p, "pconfiguracaovigilanciaepidemiologica", s2 != null && Boolean.TRUE.equals(s2.getConfiguracaovigilanciaepidemiologica()));
        put(p, "pproducaomedica", s2 != null && Boolean.TRUE.equals(s2.getProducaomedica()));
        put(p, "ppainelenfermagem", s2 != null && Boolean.TRUE.equals(s2.getPainelenfermagem()));
        put(p, "ppainelspa", s2 != null && Boolean.TRUE.equals(s2.getPainelspa()));
        put(p, "ppainelmaternidade", s2 != null && Boolean.TRUE.equals(s2.getPainelmaternidade()));
        put(p, "ppainelpediatria", s2 != null && Boolean.TRUE.equals(s2.getPainelpediatria()));
        put(p, "pmodeloevolucaoenf", s2 != null && Boolean.TRUE.equals(s2.getModeloevolucaoenf()));
        put(p, "pmodeloprescricaoenf", s2 != null && Boolean.TRUE.equals(s2.getModeloprescricaoenf()));
        put(p, "presumopacientes", s2 != null && Boolean.TRUE.equals(s2.getResumopacientes()));
        put(p, "pchatprofissionais", s2 != null && Boolean.TRUE.equals(s2.getChatprofissionais()));
        put(p, "pfaturamentosuslancar", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosuslancar()));
        put(p, "pfaturamentosuscorrigir", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosuscorrigir()));
        put(p, "pfaturamentosusauditar", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosusauditar()));
        put(p, "pfaturamentosusfechar", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosusfechar()));
        put(p, "pfaturamentosusreabrir", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosusreabrir()));
        put(p, "sigtapimportar", s2 != null && Boolean.TRUE.equals(s2.getSigtapimportar()));
        put(p, "bpaexportar", s2 != null && Boolean.TRUE.equals(s2.getBpaexportar()));
        put(p, "apacautorizar", s2 != null && Boolean.TRUE.equals(s2.getApacautorizar()));
        put(p, "aihauditar", s2 != null && Boolean.TRUE.equals(s2.getAihauditar()));
        put(p, "faturamentosusimportarretorno", s2 != null && Boolean.TRUE.equals(s2.getFaturamentosusimportarretorno()));
        // GHBAM APS (Atencao Primaria / substituto do PEC e-SUS nas UBS/ESF)
        // G-PEC: cada parte marcada no card de /servidores2 libera tambem o perfil
        // de API que ela usa (a checagem fina continua nos controllers APS).
        boolean gAtend = s2 != null && Boolean.TRUE.equals(s2.getGpecatendimentos());
        boolean gCid = s2 != null && Boolean.TRUE.equals(s2.getGpeccidadaos());
        boolean gAgenda = s2 != null && Boolean.TRUE.equals(s2.getGpecagenda());
        boolean gVac = s2 != null && Boolean.TRUE.equals(s2.getGpecvacinacao());
        boolean gTerr = s2 != null && Boolean.TRUE.equals(s2.getGpecterritorio());
        boolean gReg = s2 != null && Boolean.TRUE.equals(s2.getGpecregistros());
        boolean gAcomp = s2 != null && Boolean.TRUE.equals(s2.getGpecacompanhamento());
        boolean gRel = s2 != null && Boolean.TRUE.equals(s2.getGpecrelatorios());
        boolean gTrans = s2 != null && Boolean.TRUE.equals(s2.getGpectransmissao());
        boolean gConf = s2 != null && Boolean.TRUE.equals(s2.getGpecconfiguracao());
        boolean gAcs = s2 != null && Boolean.TRUE.equals(s2.getGpecappacs());
        put(p, "pgpecatendimentos", gAtend);
        put(p, "pgpeccidadaos", gCid);
        put(p, "pgpecagenda", gAgenda);
        put(p, "pgpecvacinacao", gVac);
        put(p, "pgpecterritorio", gTerr);
        put(p, "pgpecregistros", gReg);
        put(p, "pgpecacompanhamento", gAcomp);
        put(p, "pgpecrelatorios", gRel);
        put(p, "pgpectransmissao", gTrans);
        put(p, "pgpecconfiguracao", gConf);
        put(p, "pgpecappacs", gAcs);
        put(p, "paps", (s2 != null && Boolean.TRUE.equals(s2.getAps())) || gAtend || gCid || gAgenda || gReg || gAcomp);
        put(p, "papsacs", (s2 != null && Boolean.TRUE.equals(s2.getApsacs())) || gTerr || gAcs);
        put(p, "papsvacina", (s2 != null && Boolean.TRUE.equals(s2.getApsvacina())) || gVac);
        put(p, "papsgestao", (s2 != null && Boolean.TRUE.equals(s2.getApsgestao())) || gRel || gTrans || gConf);
        return p;
    }


    private String bearerToken(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return "";
        }
        return authorization.substring(7).trim();
    }
    /**
     * Unidade em que a sessao foi aberta (claim "unidade" do JWT assinado, atualizada
     * na troca de unidade). Vazio quando nao ha Bearer valido (ex.: header legado em dev).
     */
    public String unidadeDaSessao(ContainerRequestContext requestContext) {
        return unidadeDoAuthorization(requestContext.getHeaderString("Authorization"));
    }

    /**
     * Unidade em que a pessoa esta trabalhando, para gravar o log: a da sessao (JWT) ou, sem token valido
     * (sessao legada por cabecalho), a informada pela tela. Vazio para sistema integrador e quando nao se sabe.
     */
    public String unidadeParaLog(ContainerRequestContext requestContext) {
        if (requestContext == null || clienteDoAuthorization(requestContext.getHeaderString("Authorization")) != null) {
            return "";
        }
        return escolherUnidadeParaLog(unidadeDaSessao(requestContext), requestContext.getHeaderString("X-GHBAM-UNIT"));
    }

    static String escolherUnidadeParaLog(String daSessao, String doCabecalho) {
        for (String candidata : new String[] { daSessao, doCabecalho }) {
            String sigla = candidata == null ? "" : candidata.split("[:,]", 2)[0].replaceAll("[\\r\\n]+", " ").trim();
            if (!sigla.isEmpty() && !"TODAS".equalsIgnoreCase(sigla) && !"GERAL".equalsIgnoreCase(sigla)) {
                return sigla.length() > 20 ? sigla.substring(0, 20) : sigla;
            }
        }
        return "";
    }

    /** Resolucao a partir do valor "Bearer ..." recebido fora do JAX-RS (ex.: WebSocket). Sem fallback legado. */
    public AuthenticatedUser resolveFromAuthorization(String authorization) {
        return resolveFromHeaderLookup(header -> HttpHeaders.AUTHORIZATION.equalsIgnoreCase(header) ? authorization : null);
    }

    public String unidadeDoAuthorization(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return "";
        }
        try {
            JsonWebToken token = jwtParser.parse(authorization.substring(7).trim());
            Object claim = token.getClaim("unidade");
            return claim == null ? "" : safe(claim.toString());
        } catch (ParseException | RuntimeException e) {
            return "";
        }
    }

    private TokenIdentity identityFromAuthorization(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return TokenIdentity.empty();
        }
        try {
            JsonWebToken token = jwtParser.parse(authorization.substring(7).trim());
            return identityFromToken(token);
        } catch (ParseException | RuntimeException e) {
            return TokenIdentity.empty();
        }
    }

    private TokenIdentity identityFromToken(JsonWebToken token) {
        if (token == null) {
            return TokenIdentity.empty();
        }
        try {
            String matricula = primeiroClaimTexto(token, "matricula", "username", "preferred_username", "upn", "matServidor", "sub");
            if (matricula.isBlank()) {
                matricula = token.getName() == null ? "" : token.getName();
            }

            Object senhaInicialClaim = token.getClaim("senhaInicial");
            Boolean senhaInicial = senhaInicialClaim instanceof Boolean value
                    ? value
                    : senhaInicialClaim == null ? null : Boolean.valueOf(senhaInicialClaim.toString());
            return new TokenIdentity(safe(matricula), senhaInicial);
        } catch (RuntimeException e) {
            return TokenIdentity.empty();
        }
    }

    private String primeiroClaimTexto(JsonWebToken token, String... nomes) {
        for (String nome : nomes) {
            Object value = token.getClaim(nome);
            String texto = safe(value == null ? "" : value.toString());
            if (!texto.isBlank()) {
                return texto;
            }
        }
        return "";
    }

    private record TokenIdentity(String matricula, Boolean senhaInicial) {
        private static TokenIdentity empty() {
            return new TokenIdentity("", null);
        }
    }

    private void put(Map<String, Boolean> permissions, String key, Boolean value) {
        permissions.put(key, Boolean.TRUE.equals(value));
    }

    private void put(Map<String, Boolean> permissions, String key, boolean value) {
        permissions.put(key, value);
    }

    private String safe(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n]+", " ").trim();
    }

    private String decodeBase64(String value) {
        try {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private String decodedPassword(String value) {
        String decoded = safe(decodeBase64(value));
        return decoded.matches("\\d{6}") ? decoded : "";
    }

    private static final java.util.regex.Pattern BCRYPT_PATTERN = java.util.regex.Pattern.compile("^\\$2[aby]\\$\\d{2}\\$.{53}$");

    private boolean isBcryptHash(String value) {
        return value != null && BCRYPT_PATTERN.matcher(value).matches();
    }

    private boolean passwordMatches(String storedPassword, String requestedPassword) {
        String requested = safe(requestedPassword);
        if (requested.isBlank()) {
            return false;
        }
        String stored = safe(storedPassword);
        if (isBcryptHash(stored)) {
            try {
                return BCrypt.checkpw(requested, stored);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        if (stored.equals(requested)) {
            return true;
        }
        String decoded = decodedPassword(stored);
        return !decoded.isBlank() && decoded.equals(requested);
    }

    private String resolvePasswordFromKeypad(String storedPassword, String senhaMontada) {
        String stored = safe(storedPassword);

        if (isBcryptHash(stored)) {
            return resolvePasswordFromKeypadBcrypt(stored, senhaMontada);
        }

        String decoded = decodedPassword(stored);

        String resolved = extractPasswordFromKeypad(stored, senhaMontada);
        if (passwordMatches(stored, resolved)) {
            return resolved;
        }

        if (!decoded.isBlank()) {
            resolved = extractPasswordFromKeypad(decoded, senhaMontada);
            if (passwordMatches(stored, resolved)) {
                return resolved;
            }
        }

        return "";
    }

    // O teclado virtual manda 6 pares de digito (12 chars): em cada posicao,
    // o usuario clicou em UM dos dois, mas o front deliberadamente nao sabe
    // qual e o certo (evita que quem grava a tela ou olha por cima do ombro
    // aprenda a senha real so vendo o clique). Antes, o backend descobria o
    // digito certo comparando caractere a caractere contra a senha em texto
    // guardada no banco. Bcrypt e um hash de mao unica - nao da pra "abrir"
    // pra comparar digito a digito. Em vez disso, testamos as combinacoes
    // possiveis (no maximo 2^6 = 64) contra o hash ate achar a unica que bate.
    private String resolvePasswordFromKeypadBcrypt(String storedHash, String senhaMontada) {
        String keypad = safe(senhaMontada);
        if (keypad.length() < 12) {
            return "";
        }
        char[][] opcoes = new char[6][2];
        for (int posicao = 0; posicao < 6; posicao++) {
            int indice = posicao * 2;
            opcoes[posicao][0] = keypad.charAt(indice);
            opcoes[posicao][1] = keypad.charAt(indice + 1);
        }
        java.util.Set<String> candidatos = new java.util.LinkedHashSet<>();
        montarCandidatosBcrypt(opcoes, new char[6], 0, candidatos);
        // Ate 64 checkpw em sequencia davam varios segundos no "Entrar".
        // Em paralelo o tempo cai para ~64/nucleos hashes; findAny para no
        // primeiro acerto (so a senha real bate, entao o resultado e unico).
        return candidatos.parallelStream()
            .filter(tentativa -> {
                try {
                    return BCrypt.checkpw(tentativa, storedHash);
                } catch (IllegalArgumentException e) {
                    return false;
                }
            })
            .findAny()
            .orElse("");
    }

    private void montarCandidatosBcrypt(char[][] opcoes, char[] candidato, int posicao, java.util.Set<String> destino) {
        if (posicao == opcoes.length) {
            destino.add(new String(candidato));
            return;
        }
        for (char opcao : opcoes[posicao]) {
            candidato[posicao] = opcao;
            montarCandidatosBcrypt(opcoes, candidato, posicao + 1, destino);
        }
    }

    private String extractPasswordFromKeypad(String storedPassword, String senhaMontada) {
        String keypad = safe(senhaMontada);
        String pwd = safe(storedPassword);
        if (pwd.length() < 6 || keypad.length() < 12) {
            return "";
        }

        StringBuilder resolved = new StringBuilder();
        for (int passwordIndex = 0; passwordIndex < 6; passwordIndex++) {
            int keypadIndex = passwordIndex * 2;
            String expected = pwd.substring(passwordIndex, passwordIndex + 1);
            String first = keypad.substring(keypadIndex, keypadIndex + 1);
            String second = keypad.substring(keypadIndex + 1, keypadIndex + 2);
            if (expected.equals(first)) {
                resolved.append(first);
            } else if (expected.equals(second)) {
                resolved.append(second);
            } else {
                return "";
            }
        }
        return resolved.toString();
    }
}

