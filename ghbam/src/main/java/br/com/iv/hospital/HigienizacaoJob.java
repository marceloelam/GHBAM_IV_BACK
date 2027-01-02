package br.com.iv.hospital;

import br.com.iv.plataforma.municipio.MunicipioRoteamento;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

/** Abre a limpeza logo depois da alta, mesmo sem ninguem com o painel aberto. So nas unidades que ligaram o controle. */
@ApplicationScoped
public class HigienizacaoJob {

    private static final Logger LOG = Logger.getLogger(HigienizacaoJob.class);

    @Inject
    HigienizacaoService service;

    @Scheduled(every = "{ghbam.higienizacao.sincronizar:2m}", delayed = "1m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void agendado() {
        MunicipioRoteamento.emCadaMunicipio(HigienizacaoJob.class, "higienizacao", HigienizacaoJob::sincronizar);
    }

    void sincronizar() {
        for (String unidade : service.unidadesAtivas()) {
            try {
                service.sincronizar(unidade);
            } catch (RuntimeException e) {
                LOG.warnf("Higienizacao: falha ao sincronizar %s: %s", unidade, e.getMessage());
            }
        }
    }
}
