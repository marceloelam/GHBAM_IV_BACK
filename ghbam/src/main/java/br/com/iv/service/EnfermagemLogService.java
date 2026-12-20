package br.com.iv.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import br.com.iv.dto.LogDto;
import br.com.iv.entity.Bam;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/**
 * Log do sistema das acoes de enfermagem: quem fez, para qual paciente e o que foi feito.
 * Roda na transacao da acao: se o log falhar, a acao tambem nao grava.
 */
@ApplicationScoped
public class EnfermagemLogService {

    @Inject
    LogService logService;

    @Transactional
    public void registrar(AuthenticatedUser usuario, String modulo, Integer idbam, String nomePaciente, String acao) {
        LocalDateTime agora = LocalDateTime.now();
        LogDto log = new LogDto();
        log.setData(agora.toLocalDate());
        log.setHora(agora.format(DateTimeFormatter.ofPattern("HH:mm")));
        log.setUnidade(usuario.unidade());
        log.setEvento(texto(usuario, modulo, paciente(idbam, nomePaciente), idbam, acao));
        logService.salvarLog(log);
    }

    static String texto(AuthenticatedUser usuario, String modulo, String paciente, Integer idbam, String acao) {
        String cargo = usuario.cargo() == null || usuario.cargo().isBlank() ? "" : ", " + usuario.cargo().trim();
        return usuario.nome() + " (mat. " + usuario.matricula() + cargo + "), " + modulo + ": " + acao
                + " — paciente " + paciente + ", BAM " + (idbam == null ? "não informado" : idbam);
    }

    private static String paciente(Integer idbam, String nomePaciente) {
        Bam bam = idbam == null || idbam <= 0 ? null : Bam.findById(idbam);
        if (bam != null && bam.getPaciente() != null) {
            String prontuario = bam.getPaciente().getProntuario();
            return bam.getPaciente().getNome()
                    + (prontuario == null || prontuario.isBlank() ? "" : " (pront. " + prontuario.trim() + ")");
        }
        return nomePaciente == null || nomePaciente.isBlank() ? "não localizado" : nomePaciente.trim();
    }
}
