package br.com.iv.scheduler;

import java.util.List;
import java.util.Map;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import br.com.iv.controller.VigilanciaEpidemiologicaController;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Segunda leitura automatica por IA: nas unidades com regra ativa, pega as regras com sinal para investigacao e le os
 * casos ainda suspeitos, para a vigilancia ja abrir a tela com a leitura pronta. So apoio: nao classifica nem muda
 * contagem. Atendimento sem mudanca desde a ultima leitura nao vai de novo para a IA.
 *
 * Poucos casos por rodada e pausa entre chamadas: o provedor gratuito aceita cerca de 8 mil tokens por minuto e
 * cada leitura usa ~3 mil. Desligar: GHBAM_VIGILANCIA_SEGUNDA_LEITURA_AUTO=false.
 */
@ApplicationScoped
public class VigilanciaSegundaLeituraJob {

    private static final Logger LOG = Logger.getLogger(VigilanciaSegundaLeituraJob.class);

    @ConfigProperty(name = "ghbam.vigilancia.segunda-leitura-automatica.enabled", defaultValue = "true")
    boolean ativo;

    @ConfigProperty(name = "ghbam.vigilancia.segunda-leitura-automatica.maximo-por-unidade", defaultValue = "6")
    int maximoPorUnidade;

    @ConfigProperty(name = "ghbam.vigilancia.segunda-leitura-automatica.pausa-ms", defaultValue = "25000")
    long pausaMs;

    @Inject VigilanciaEpidemiologicaController vigilancia;

    @Scheduled(cron = "{ghbam.vigilancia.segunda-leitura-automatica.cron:0 20 */3 * * ?}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void lerAgendado() {
        if (!ativo) return;
        br.com.iv.plataforma.municipio.MunicipioRoteamento.emCadaMunicipio(VigilanciaSegundaLeituraJob.class, "segunda-leitura", b -> b.ler());
    }

    void ler() {
        List<String> unidades;
        try {
            unidades = vigilancia.unidadesComRegraAtiva();
        } catch (RuntimeException e) {
            LOG.warnf("[VIGILANCIA-IA] nao foi possivel listar as unidades: %s", e.getMessage());
            return;
        }
        int lidas = 0;
        for (String unidade : unidades) {
            Map<Integer, List<Integer>> casos;
            try {
                casos = vigilancia.casosParaLeituraAutomatica(unidade, Math.max(1, maximoPorUnidade));
            } catch (RuntimeException e) {
                LOG.warnf("[VIGILANCIA-IA] falha ao listar casos da unidade %s: %s", unidade, e.getMessage());
                continue;
            }
            for (Map.Entry<Integer, List<Integer>> regra : casos.entrySet()) {
                for (Integer bam : regra.getValue()) {
                    try {
                        if (!vigilancia.lerCasoAutomatico(regra.getKey(), bam)) continue;
                        lidas++;
                        Thread.sleep(Math.max(0, pausaMs));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    } catch (RuntimeException e) {
                        LOG.warnf("[VIGILANCIA-IA] falha na leitura regra=%d bam=%d: %s", regra.getKey(), bam, e.getMessage());
                    }
                }
            }
        }
        if (lidas > 0) LOG.infof("[VIGILANCIA-IA] %d caso(s) lido(s) automaticamente.", lidas);
    }
}
