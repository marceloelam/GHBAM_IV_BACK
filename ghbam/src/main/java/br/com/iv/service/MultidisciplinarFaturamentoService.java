package br.com.iv.service;

import java.text.SimpleDateFormat;
import java.util.Date;

import org.jboss.logging.Logger;

import br.com.iv.dto.AfaturarDto;
import br.com.iv.entity.AtendimentoMultidisciplinar;
import br.com.iv.entity.Bam;
import br.com.iv.entity.Pacientes;
import br.com.iv.entity.ProcedimentosSus;
import br.com.iv.entity.Servidor;
import br.com.iv.repository.ProcedimentosSusRepository;
import br.com.iv.repository.ServidorRepository;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * Producao SUS do atendimento multidisciplinar finalizado (fisioterapia, nutricao,
 * psicologia, servico social, fono, TO, farmacia clinica, enfermagem especializada).
 *
 * Todas as categorias da tela sao de nivel superior, entao o ato e a consulta de
 * profissional de nivel superior na atencao especializada (exceto medico), BPA-I.
 * Antes nada era lancado: o atendimento era assinado e a producao se perdia.
 *
 * - Chave de origem MULTI_0301010048 + id do atendimento: corrigir/reabrir e finalizar
 *   de novo devolve a linha existente (AfaturarService.salvarFatura e idempotente).
 * - Profissional = quem finaliza e assina; o CBO vem do cadastro dele e o motor confere
 *   CBO x procedimento pelo SIGTAP (CBO_INCOMPATIVEL).
 * - Paciente internado: o robo (internado-coberto-aih) marca a linha como coberta pela AIH.
 */
@ApplicationScoped
public class MultidisciplinarFaturamentoService {

    private static final Logger LOG = Logger.getLogger(MultidisciplinarFaturamentoService.class);

    static final String PROCEDIMENTO = "0301010048";
    static final String DESCRICAO = "CONSULTA DE PROFISSIONAIS DE NIVEL SUPERIOR NA ATENCAO ESPECIALIZADA (EXCETO MEDICO)";
    static final String ORIGEM_MODULO = "MULTI_0301010048";
    private static final String LOCAL = "MULTIDISCIPLINAR";

    @Inject
    AfaturarService afaturarService;

    @Inject
    ProcedimentosSusRepository procedimentosSusRepository;

    @Inject
    ServidorRepository servidorRepository;

    /**
     * Recebe o atendimento ja finalizado (a transacao de quem chama ainda nao fez commit,
     * entao reler do banco aqui veria o status antigo). Transacao propria e nunca lanca:
     * falha no faturamento nao desfaz a finalizacao nem a assinatura - vira log.
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void gerarProducao(AtendimentoMultidisciplinar atendimento, AuthenticatedUser usuario) {
        if (atendimento == null || atendimento.getId() <= 0) {
            return;
        }
        try {
            String matricula = usuario != null && !texto(usuario.matricula()).isEmpty()
                    ? texto(usuario.matricula())
                    : texto(atendimento.getMatriculaProfissional());
            Servidor profissional = matricula.isEmpty() ? null : servidorRepository.localizarMatricula(matricula);
            afaturarService.salvarFatura(montar(atendimento, profissional, matricula), usuario);
        } catch (RuntimeException e) {
            LOG.errorf(e, "[FATURAMENTO] atendimento multidisciplinar %s nao gerou producao", atendimento.getId());
        }
    }

    AfaturarDto montar(AtendimentoMultidisciplinar a, Servidor profissional, String matricula) {
        AfaturarDto dto = new AfaturarDto();
        dto.setProcedimento(PROCEDIMENTO);
        dto.setDescricao(DESCRICAO);
        dto.setOrigemModulo(ORIGEM_MODULO);
        dto.setOrigemId(a.getId());
        dto.setOrigeminfo("BPA");
        dto.setLocal(LOCAL);
        dto.setLocalsolicitante(LOCAL);
        dto.setUnidade(texto(a.getUnidade(), 25));
        dto.setCarateratend(1);
        dto.setCid10("0");
        dto.setRealizado(true);

        int idbam = a.getIdbam() == null ? 0 : a.getIdbam();
        dto.setBam(idbam);
        Bam bam = idbam > 0 ? Bam.findById(idbam) : null;
        dto.setIdregistro(bam == null || bam.getRegistro() == null ? 0 : bam.getRegistro().getIdregistro());

        // Data do atendimento, nao a da finalizacao: a competencia do BPA sai dela.
        Date quando = a.getDataAtendimento() != null ? a.getDataAtendimento() : a.getCriadoEm();
        String data = quando == null ? "" : new SimpleDateFormat("yyyy-MM-dd").format(quando);
        dto.setData(data);
        dto.setDtatendimento(data);

        aplicarPaciente(dto, Pacientes.find("idpaciente", a.getIdpaciente()).firstResult());
        dto.setMatriculaservidor(texto(matricula, 10));
        if (profissional != null) {
            dto.setNomeservidor(texto(profissional.getNome(), 55));
            dto.setCbo(texto(profissional.getCbo(), 55));
            dto.setCnsdoprofissional(texto(profissional.getCns(), 16));
        }

        String competencia = data.length() >= 7 ? data.substring(0, 7).replace("-", "") : "";
        ProcedimentosSus sigtap = procedimentosSusRepository.filtrarPorProcedimentoNaCompetencia(PROCEDIMENTO, competencia);
        if (sigtap != null) {
            dto.setPa_sa(sigtap.getPa_sa());
            dto.setPa_sp(sigtap.getPa_sp());
            dto.setPa_sh(sigtap.getPa_sh());
            dto.setPa_tpreg(texto(sigtap.getPa_tpreg()));
            dto.setPa_eletiva(texto(sigtap.getPa_eletiva(), 1));
        }
        return dto;
    }

    private void aplicarPaciente(AfaturarDto dto, Pacientes paciente) {
        if (paciente == null) return;
        dto.setIdpaciente(paciente.getIdpaciente());
        dto.setNomepaciente(texto(paciente.getNome(), 30));
        dto.setCnsdopciente(texto(paciente.getCns(), 16));
        dto.setSexo(texto(paciente.getSexo(), 1));
        dto.setDtnascimento(texto(paciente.getNascimento(), 12));
        dto.setIdade(paciente.getIdade());
        dto.setEndereco(texto(paciente.getEndereco(), 30));
        dto.setNumerocasa(texto(paciente.getNumero(), 5));
        dto.setBairro(texto(paciente.getBairro(), 30));
        dto.setCep(somenteDigitosInt(paciente.getCep()));
        dto.setTelefone(somenteDigitosLong(paciente.getTelefone()));
    }

    private static String texto(String valor) {
        return valor == null ? "" : valor.trim();
    }

    private static String texto(String valor, int limite) {
        String limpo = texto(valor);
        return limpo.length() <= limite ? limpo : limpo.substring(0, limite).trim();
    }

    private static int somenteDigitosInt(String valor) {
        String digitos = texto(valor).replaceAll("[^0-9]", "");
        try {
            return digitos.isEmpty() ? 0 : Integer.parseInt(digitos);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long somenteDigitosLong(String valor) {
        String digitos = texto(valor).replaceAll("[^0-9]", "");
        try {
            return digitos.isEmpty() ? 0L : Long.parseLong(digitos);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
