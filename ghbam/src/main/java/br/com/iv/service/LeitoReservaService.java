package br.com.iv.service;

import java.time.Duration;
import java.time.LocalDate;
import br.com.iv.security.AuthenticatedUser;
import br.com.iv.entity.CirurgiaEvento;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import br.com.iv.entity.CirurgiaAgendamento;
import br.com.iv.entity.CirurgiaPreparo;

/** Reserva de leito pelo NIR: segura um leito livre para um BAM ate a alocacao ou o vencimento. */
@ApplicationScoped
public class LeitoReservaService {

    @ConfigProperty(name = "ghbam.nir.reserva.horas", defaultValue = "4")
    int horasDeValidade;

    @Inject
    EntityManager entityManager;

    @Inject
    CirurgiaPreparoService preparo;

    @Inject
    CirurgiaRastroService rastro;

    /** Setor de terapia intensiva, pelo nome (tabela setorcenso com o apelido s). */
    static final String SETOR_UTI_SQL = "upper(s.setor) ~ '\\m(UTI|CTI|UCI)|INTENSIV'";

    private static final Pattern SETOR_UTI = Pattern.compile("\\b(UTI|CTI|UCI)|INTENSIV", Pattern.CASE_INSENSITIVE);

    static boolean setorDeUti(String setor) {
        return setor != null && SETOR_UTI.matcher(setor).find();
    }

    private static final Pattern SETOR_NEONATAL = Pattern.compile("NEO|UTIN|UCIN", Pattern.CASE_INSENSITIVE);
    private static final Pattern SETOR_PEDIATRICO = Pattern.compile("PED|UTIP|UCIP|INFANTIL", Pattern.CASE_INSENSITIVE);

    /** NEONATAL, PEDIATRICA ou null (setor sem faixa de idade no nome), pelo nome do setor. */
    static String faixaDoSetor(String setor) {
        String nome = setor == null ? "" : setor;
        if (SETOR_NEONATAL.matcher(nome).find()) {
            return "NEONATAL";
        }
        return SETOR_PEDIATRICO.matcher(nome).find() ? "PEDIATRICA" : null;
    }

    /** Até 28 dias é neonatal; até 17 anos, pediátrica. Sem data de nascimento legível, trata como adulto. */
    static String faixaDoPaciente(String nascimento, LocalDate hoje) {
        LocalDate data = LeitoOcupacaoGuard.lerData(nascimento);
        if (data == null) {
            return "ADULTO";
        }
        if (!data.isBefore(hoje.minusDays(28))) {
            return "NEONATAL";
        }
        return data.isAfter(hoje.minusYears(18)) ? "PEDIATRICA" : "ADULTO";
    }

    /** Leito neonatal ou pediátrico só serve à própria faixa; os demais servem a qualquer paciente. */
    static boolean leitoServe(String setor, String faixaPaciente) {
        String faixa = faixaDoSetor(setor);
        return faixa == null || faixa.equals(faixaPaciente);
    }

    private static final String LEITOS_UTI_SQL = "SELECT c.idsetorlocalcenso FROM localcenso c "
            + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso WHERE " + SETOR_UTI_SQL;

    /** BAM aberto do paciente na unidade: a mesma regra de CirurgiaPreparoService.vincularAtendimento. */
    private static final String BAM_ABERTO_SQL = "(SELECT max(b.idbam) FROM bam b WHERE b.paciente_idpaciente = x.idpaciente "
            + "AND upper(b.unidade) = upper(x.unidade) AND b.daralta = false AND b.data >= CURRENT_DATE - 90)";

    /** Quanto o leito de UTI da cirurgia segue separado depois do horário previsto, se ninguém o liberar. */
    private static final int HORAS_APOS_CIRURGIA = 72;

    @Transactional
    public Map<String, Object> reservar(int idleito, int bam, String unidade, String quem) {
        return reservar(idleito, bam, unidade, quem, false, horasDeValidade);
    }

    private Map<String, Object> reservar(int idleito, int bam, String unidade, String quem,
            boolean aceitaAlocado, int horas) {
        @SuppressWarnings("unchecked")
        List<Object[]> leitos = entityManager.createNativeQuery(
                "SELECT unidade, disponivel, excluido FROM localcenso WHERE idsetorlocalcenso = :leito FOR UPDATE")
                .setParameter("leito", idleito)
                .getResultList();
        if (leitos.isEmpty()) {
            throw new NotFoundException("Leito não encontrado.");
        }
        Object[] leito = leitos.get(0);
        if (!unidade.equals(leito[0])) {
            throw new ForbiddenException("O leito não pertence à unidade da sessão.");
        }
        if (!Boolean.TRUE.equals(leito[1]) || Boolean.TRUE.equals(leito[2])) {
            throw conflito("Este leito está bloqueado e não pode ser reservado.");
        }
        @SuppressWarnings("unchecked")
        List<Object> bams = entityManager.createNativeQuery("SELECT unidade FROM bam WHERE idbam = :bam")
                .setParameter("bam", bam)
                .getResultList();
        if (bams.isEmpty() || !unidade.equals(bams.get(0))) {
            throw new ForbiddenException("O BAM não pertence à unidade da sessão.");
        }
        if (contar("SELECT count(*) FROM novointernado WHERE local_idsetorlocalcenso = :id AND alta = false", idleito) > 0) {
            throw conflito("Este leito já está ocupado.");
        }
        if (!aceitaAlocado && contar("SELECT count(*) FROM novointernado WHERE nbam = :id AND alta = false", bam) > 0) {
            throw conflito("Este paciente já está alocado em um leito.");
        }

        entityManager.createNativeQuery(
                "UPDATE leito_reserva SET status = 'EXPIRADA', encerrada_em = expira_em "
                        + "WHERE status = 'ATIVA' AND expira_em <= LOCALTIMESTAMP AND (idleito = :leito OR bam = :bam)")
                .setParameter("leito", idleito)
                .setParameter("bam", bam)
                .executeUpdate();
        @SuppressWarnings("unchecked")
        List<Object> reservaOutroBam = entityManager.createNativeQuery(
                "SELECT bam FROM leito_reserva WHERE idleito = :leito AND status = 'ATIVA' AND bam <> :bam")
                .setParameter("leito", idleito)
                .setParameter("bam", bam)
                .getResultList();
        if (!reservaOutroBam.isEmpty()) {
            throw conflito("Este leito já está reservado para o BAM n. " + reservaOutroBam.get(0) + ".");
        }
        // Nova reserva do mesmo BAM substitui a anterior.
        entityManager.createNativeQuery(
                "UPDATE leito_reserva SET status = 'CANCELADA', encerrada_em = LOCALTIMESTAMP, encerrada_por = :quem, "
                        + "motivo_encerramento = 'Substituída por nova reserva' WHERE bam = :bam AND status = 'ATIVA'")
                .setParameter("quem", quem)
                .setParameter("bam", bam)
                .executeUpdate();
        entityManager.createNativeQuery(
                "INSERT INTO leito_reserva (idleito, bam, unidade, status, criada_por, expira_em) "
                        + "VALUES (:leito, :bam, :unidade, 'ATIVA', :quem, LOCALTIMESTAMP + make_interval(hours => :horas))")
                .setParameter("leito", idleito)
                .setParameter("bam", bam)
                .setParameter("unidade", unidade)
                .setParameter("quem", quem)
                .setParameter("horas", horas)
                .executeUpdate();
        return listarAtivas(unidade).stream()
                .filter(r -> Integer.valueOf(bam).equals(r.get("bam")))
                .findFirst()
                .orElseThrow();
    }

    public List<Map<String, Object>> listarAtivas(String unidade) {
        @SuppressWarnings("unchecked")
        List<Object[]> linhas = entityManager.createNativeQuery(
                "SELECT r.id, r.idleito, c.local, s.setor, r.bam, to_char(r.expira_em, 'DD/MM HH24:MI'), r.criada_por, s.idsetorcenso, sv.nome "
                        + "FROM leito_reserva r JOIN localcenso c ON c.idsetorlocalcenso = r.idleito "
                        + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "LEFT JOIN servidor sv ON sv.matricula = r.criada_por "
                        + "WHERE r.unidade = :unidade AND r.status = 'ATIVA' AND r.expira_em > LOCALTIMESTAMP "
                        + "ORDER BY r.expira_em")
                .setParameter("unidade", unidade)
                .getResultList();
        List<Map<String, Object>> reservas = new ArrayList<>();
        for (Object[] linha : linhas) {
            Map<String, Object> reserva = new HashMap<>();
            reserva.put("id", ((Number) linha[0]).longValue());
            reserva.put("idleito", ((Number) linha[1]).intValue());
            reserva.put("leito", linha[2]);
            reserva.put("setor", linha[3]);
            reserva.put("bam", ((Number) linha[4]).intValue());
            reserva.put("expiraEm", linha[5]);
            reserva.put("criadaPor", linha[6]);
            reserva.put("idsetor", ((Number) linha[7]).intValue());
            reserva.put("criadaPorNome", linha[8]);
            reservas.add(reserva);
        }
        return reservas;
    }

    @Transactional
    public void cancelar(long id, String unidade, String motivo, String quem) {
        String justificativa = motivo == null ? "" : motivo.trim();
        if (justificativa.length() < 5 || justificativa.length() > 200) {
            throw new BadRequestException("Informe o motivo do cancelamento (5 a 200 caracteres).");
        }
        int alteradas = entityManager.createNativeQuery(
                "UPDATE leito_reserva SET status = 'CANCELADA', encerrada_em = LOCALTIMESTAMP, encerrada_por = :quem, "
                        + "motivo_encerramento = :motivo WHERE id = :id AND unidade = :unidade AND status = 'ATIVA'")
                .setParameter("quem", quem)
                .setParameter("motivo", justificativa)
                .setParameter("id", id)
                .setParameter("unidade", unidade)
                .executeUpdate();
        if (alteradas == 0) {
            throw conflito("Reserva não encontrada ou já encerrada.");
        }
    }

    /** Faixas (ADULTO, PEDIATRICA, NEONATAL) com leito de UTI cadastrado na unidade, livre ou não. */
    public Set<String> faixasUtiCadastradas(String unidade) {
        List<?> setores = entityManager.createNativeQuery(
                "SELECT DISTINCT s.setor FROM localcenso c JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "WHERE c.unidade = :unidade AND c.excluido = false AND s.excluido = false AND " + SETOR_UTI_SQL)
                .setParameter("unidade", unidade)
                .getResultList();
        return setores.stream().map(s -> faixaDoSetor((String) s)).map(f -> f == null ? "ADULTO" : f)
                .collect(Collectors.toSet());
    }

    /** Cirurgias da unidade que precisam de UTI (de ontem aos próximos 7 dias) e os leitos de UTI livres. */
    public Map<String, Object> pedidosUti(String unidade) {
        @SuppressWarnings("unchecked")
        List<Object[]> linhas = entityManager.createNativeQuery(
                "SELECT a.idcirurgia, a.numero, a.nomepaciente, a.bam_atual, to_char(a.data_prevista, 'DD/MM HH24:MI'), a.status, "
                        + "CAST(a.data_prevista AS date) <= CURRENT_DATE, "
                        + "(SELECT r.id FROM leito_reserva r WHERE r.bam = a.bam_atual AND r.status = 'ATIVA' "
                        + "  AND r.expira_em > LOCALTIMESTAMP AND r.idleito IN (" + LEITOS_UTI_SQL + ")), "
                        + "(SELECT c.local || ' - ' || s.setor FROM leito_reserva r "
                        + "  JOIN localcenso c ON c.idsetorlocalcenso = r.idleito "
                        + "  JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "  WHERE r.bam = a.bam_atual AND r.status = 'ATIVA' AND r.expira_em > LOCALTIMESTAMP AND " + SETOR_UTI_SQL + "), "
                        + "(SELECT max(c.local || ' - ' || s.setor) FROM novointernado n "
                        + "  JOIN localcenso c ON c.idsetorlocalcenso = n.local_idsetorlocalcenso "
                        + "  JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "  WHERE n.nbam = a.bam_atual AND n.alta = false AND " + SETOR_UTI_SQL + "), "
                        + "CAST(a.data_prevista AS date) < CURRENT_DATE, "
                        + "(SELECT cast(p.nascimento as text) FROM pacientes p WHERE p.idpaciente = a.idpaciente) "
                        + "FROM (SELECT x.*, COALESCE(NULLIF(x.idbam, 0), " + BAM_ABERTO_SQL + ") AS bam_atual "
                        + "  FROM cirurgia_agendamento x) a WHERE a.unidade = :unidade AND a.necessita_uti = true "
                        + "AND a.status NOT IN ('SUSPENSA', 'CANCELADA') "
                        // Operado sem leito de UTI continua 7 dias, ate entrar na UTI ou ter alta.
                        + "AND a.data_prevista >= CURRENT_DATE - (CASE WHEN a.status = 'ENCERRADA' THEN 7 ELSE 1 END) "
                        + "AND a.data_prevista < CURRENT_DATE + 8 "
                        + "AND NOT (a.status = 'ENCERRADA' AND (EXISTS (SELECT 1 FROM bam b WHERE b.idbam = a.bam_atual AND b.daralta = true) "
                        + "  OR EXISTS (SELECT 1 FROM cirurgia_evento e WHERE e.idcirurgia = a.idcirurgia AND e.acao = '" + LeitoOcupacaoGuard.UTI_ATENDIDA + "'))) "
                        + "ORDER BY a.data_prevista")
                .setParameter("unidade", unidade)
                .getResultList();
        List<Map<String, Object>> pedidos = new ArrayList<>();
        Set<String> cadastradas = faixasUtiCadastradas(unidade);
        for (Object[] linha : linhas) {
            if ("ENCERRADA".equals(linha[5]) && linha[9] != null) {
                continue;
            }
            Map<String, Object> pedido = new HashMap<>();
            pedido.put("idcirurgia", ((Number) linha[0]).intValue());
            pedido.put("numero", linha[1]);
            pedido.put("paciente", linha[2]);
            pedido.put("bam", linha[3]);
            pedido.put("data", linha[4]);
            pedido.put("status", linha[5]);
            pedido.put("podeSeparar", Boolean.TRUE.equals(linha[6]));
            pedido.put("idreserva", linha[7]);
            pedido.put("leitoReservado", linha[8]);
            pedido.put("leitoAtualUti", linha[9]);
            pedido.put("operadoAntesDeHoje", "ENCERRADA".equals(linha[5]) && Boolean.TRUE.equals(linha[10]));
            pedido.put("faixa", faixaDoPaciente((String) linha[11], LocalDate.now()));
            pedido.put("temLeitoCadastrado", cadastradas.contains((String) pedido.get("faixa")));
            pedido.put("semVaga", linha[7] == null ? semVagaUti(((Number) linha[0]).intValue()) : null);
            pedidos.add(pedido);
        }

        @SuppressWarnings("unchecked")
        List<Object[]> livres = entityManager.createNativeQuery(
                "SELECT c.idsetorlocalcenso, c.local, s.setor FROM localcenso c "
                        + "JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "WHERE c.unidade = :unidade AND c.disponivel = true AND c.excluido = false AND s.excluido = false "
                        + "AND " + SETOR_UTI_SQL + " "
                        + "AND NOT EXISTS (SELECT 1 FROM novointernado n WHERE n.local_idsetorlocalcenso = c.idsetorlocalcenso AND n.alta = false) "
                        + "AND NOT EXISTS (SELECT 1 FROM leito_reserva r WHERE r.idleito = c.idsetorlocalcenso "
                        + "  AND r.status = 'ATIVA' AND r.expira_em > LOCALTIMESTAMP) "
                        + "ORDER BY s.setor, c.local")
                .setParameter("unidade", unidade)
                .getResultList();
        List<Map<String, Object>> leitos = new ArrayList<>();
        for (Object[] linha : livres) {
            Map<String, Object> leito = new HashMap<>();
            leito.put("idleito", ((Number) linha[0]).intValue());
            leito.put("leito", linha[1] + " - " + linha[2]);
            leito.put("faixa", faixaDoSetor((String) linha[2]));
            leitos.add(leito);
        }
        return Map.of("pedidos", pedidos, "leitos", leitos);
    }

    /** No dia da cirurgia: separa um leito de UTI, mesmo com o paciente ainda internado em outro leito. */
    @Transactional
    public Map<String, Object> reservarUti(int idcirurgia, int idleito, String unidade, AuthenticatedUser user) {
        CirurgiaAgendamento c = cirurgiaPedindoUti(idcirurgia, unidade);
        preparo.vincularAtendimento(c, user);
        if (c.getIdbam() == null || c.getIdbam() <= 0) {
            throw conflito("Paciente sem atendimento aberto: solicitar a abertura do BAM à recepção.");
        }
        if (contar("SELECT count(*) FROM (" + LEITOS_UTI_SQL + " AND c.idsetorlocalcenso = :id) u", idleito) == 0) {
            throw conflito("O leito escolhido não é de UTI.");
        }
        List<?> setor = entityManager.createNativeQuery(
                "SELECT s.setor FROM localcenso c JOIN setorcenso s ON s.idsetorcenso = c.setorcenso_idsetorcenso "
                        + "WHERE c.idsetorlocalcenso = :leito")
                .setParameter("leito", idleito)
                .getResultList();
        List<?> nascimento = entityManager.createNativeQuery(
                "SELECT cast(nascimento as text) FROM pacientes WHERE idpaciente = :id")
                .setParameter("id", c.getIdpaciente())
                .getResultList();
        String faixa = faixaDoPaciente(nascimento.isEmpty() ? null : (String) nascimento.get(0), LocalDate.now());
        if (!setor.isEmpty() && !leitoServe((String) setor.get(0), faixa)) {
            throw conflito("O leito " + setor.get(0) + " não atende a faixa de idade do paciente.");
        }
        LocalDateTime agora = LocalDateTime.now();
        LocalDateTime base = c.getDataPrevista().isAfter(agora) ? c.getDataPrevista() : agora;
        int horas = (int) Duration.between(agora, base).toHours() + HORAS_APOS_CIRURGIA;
        Map<String, Object> reserva = reservar(idleito, c.getIdbam(), unidade, user.matricula(), true, horas);
        // Encerra um "sem vaga" informado mais cedo no mesmo dia.
        rastro.registrar(c, UTI_SEPARADA, reserva.get("leito") + " - " + reserva.get("setor"), null, user);
        return reserva;
    }

    private static final String UTI_SEM_VAGA = "UTI SEM VAGA";
    private static final String UTI_SEPARADA = "UTI SEPARADA";

    /** O NIR avisa o centro cirúrgico de que não há leito de UTI para a cirurgia do dia. */
    @Transactional
    public void informarSemVagaUti(int idcirurgia, String motivo, String unidade, AuthenticatedUser user) {
        CirurgiaAgendamento c = cirurgiaPedindoUti(idcirurgia, unidade);
        if (motivo == null || motivo.trim().length() < 5) {
            throw new BadRequestException("Informe o motivo (mínimo de 5 caracteres).");
        }
        rastro.registrar(c, UTI_SEM_VAGA, motivo.trim(), null, user);
    }

    /** Aviso de "sem vaga" de hoje ainda em vigor, ou null. A situação de leitos muda a cada dia. */
    public String semVagaUti(int idcirurgia) {
        CirurgiaEvento e = CirurgiaEvento.find("idcirurgia = ?1 and acao in (?2, ?3) and registradoEm >= ?4 order by idevento desc",
                idcirurgia, UTI_SEM_VAGA, UTI_SEPARADA, LocalDate.now().atStartOfDay()).firstResult();
        if (e == null || !UTI_SEM_VAGA.equals(e.acao)) {
            return null;
        }
        return e.registradoEm.format(DateTimeFormatter.ofPattern("dd/MM HH:mm")) + " por " + e.profissional + ": " + e.detalhes;
    }

    private CirurgiaAgendamento cirurgiaPedindoUti(int idcirurgia, String unidade) {
        CirurgiaAgendamento c = CirurgiaAgendamento.findById(idcirurgia);
        if (c == null || !unidade.equals(c.getUnidade())) {
            throw new ForbiddenException("A cirurgia não pertence à unidade da sessão.");
        }
        if (!c.isNecessitaUti() || List.of("SUSPENSA", "CANCELADA").contains(c.getStatus())) {
            throw conflito("Esta cirurgia não está pedindo leito de UTI.");
        }
        if (c.getDataPrevista().toLocalDate().isAfter(LocalDate.now())) {
            throw conflito("O leito de UTI é separado no dia da cirurgia.");
        }
        return c;
    }

    /** Cirurgia suspensa, cancelada, remarcada ou sem UTI: o leito volta a ficar livre. */
    @Transactional
    public void liberarUti(CirurgiaAgendamento c, String motivo, String quem) {
        CirurgiaPreparo.update("leitoUti = null where idcirurgia = ?1", c.getIdcirurgia());
        if (c.getIdbam() == null || c.getIdbam() <= 0) {
            return;
        }
        entityManager.createNativeQuery(
                "UPDATE leito_reserva SET status = 'CANCELADA', encerrada_em = LOCALTIMESTAMP, encerrada_por = :quem, "
                        + "motivo_encerramento = :motivo WHERE bam = :bam AND status = 'ATIVA' "
                        + "AND idleito IN (" + LEITOS_UTI_SQL + ")")
                .setParameter("quem", quem == null ? "sistema" : quem)
                .setParameter("motivo", motivo)
                .setParameter("bam", c.getIdbam())
                .executeUpdate();
    }

    private long contar(String sql, int id) {
        return ((Number) entityManager.createNativeQuery(sql).setParameter("id", id).getSingleResult()).longValue();
    }

    private static WebApplicationException conflito(String erro) {
        return new WebApplicationException(Response.status(Response.Status.CONFLICT)
                .entity(Map.of("erro", erro, "campo", "RESERVA"))
                .build());
    }
}
