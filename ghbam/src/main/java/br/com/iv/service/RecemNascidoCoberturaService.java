package br.com.iv.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.logging.Logger;

import br.com.iv.entity.Afaturar;
import br.com.iv.entity.FaturamentoAih;
import br.com.iv.entity.NovoInternado;
import br.com.iv.enums.InstrumentoRegistro;
import br.com.iv.repository.NovoInternadoRepository;

/**
 * Robo do faturamento: marca como "coberto pela AIH" o recem-nascido cuja producao inteira
 * cai dentro da internacao registrada no censo. E a mesma regra do botao "Selecionar
 * cobertos" de FaturamentoSusRecemNascidos.jsx, trazida para o servidor para rodar sozinha.
 *
 * Mais rigoroso que a tela de proposito: a tela aceita linha sem data ("o censo diz que
 * esteve internado"), porque ali ha um operador olhando. O robo, sem ninguem olhando, so
 * decide quando as duas datas existem; o resto continua na lista para a equipe.
 *
 * Bebe misto (parte dentro, parte depois da alta): marca so as linhas dentro do periodo; as
 * de fora e o bebe sem registro no censo NAO sao tocados - so quem conhece o caso sabe se o
 * retorno pertencia ao episodio do parto.
 * Cada linha marcada fica auditada (DESCARTAR_PRODUCAO) e pode ser revertida pela tela.
 */
@ApplicationScoped
public class RecemNascidoCoberturaService {

    private static final Logger LOG = Logger.getLogger(RecemNascidoCoberturaService.class);

    // Mesmo padrao de recemNascidoSus.js (ehRecemNascido).
    static final Pattern NOME_RN = Pattern.compile("^(r\\.?\\s*n\\.?(\\s|\\d|$)|recem[\\s-]?nascid)",
            Pattern.CASE_INSENSITIVE);

    // Status em que o RN sem CNS aparece (com critica ou pendente de classificacao).
    static final List<String> STATUS_VARRIDOS = List.of("PRODUCAO_COM_CRITICA", "PENDENTE_CLASSIFICACAO");

    static final String MOTIVO = "Robo do faturamento: recem-nascido internado, atendimento coberto pela AIH do "
            + "parto/internacao (RN sadio em alojamento conjunto nao gera cobranca ambulatorial propria). "
            + "Nao entra no BPA.";

    private static final Pattern ISO = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})");
    private static final Pattern BR = Pattern.compile("^(\\d{2})/(\\d{2})/(\\d{4})");

    @Inject
    FaturamentoProducaoService producaoService;

    @Inject
    NovoInternadoRepository novoInternadoRepository;

    public Map<String, Object> marcarCobertosPelaAih(int idcompetencia, String unidade) {
        String sigla = normalizarUnidade(unidade);
        List<Afaturar> linhas = Afaturar.list("idcompetencia = ?1 and status in ?2", idcompetencia, STATUS_VARRIDOS);

        Map<String, List<Afaturar>> porBebe = new LinkedHashMap<>();
        for (Afaturar linha : linhas) {
            if (!ehRecemNascido(linha.getNomepaciente())) continue;
            if (!sigla.isEmpty() && !sigla.equals(normalizarUnidade(linha.getUnidade()))) continue;
            porBebe.computeIfAbsent(texto(linha.getNomepaciente()).toUpperCase(), k -> new ArrayList<>()).add(linha);
        }

        Map<Integer, NovoInternado> censo = new HashMap<>();
        int bebesMarcados = 0, linhasMarcadas = 0, falhas = 0, deixadosParaEquipe = 0;
        // Linha a linha: o que cai dentro da internacao do censo esta coberto pela AIH, mesmo
        // que o bebe tenha outra linha fora do periodo. Antes era tudo-ou-nada por bebe, e uma
        // unica linha de retorno prendia dezenas de linhas da internacao (homologacao 07/2026:
        // 165 de 290). So a linha fora do periodo (retorno, antes da entrada) fica para a equipe.
        for (List<Afaturar> bebe : porBebe.values()) {
            int marcadasDoBebe = 0;
            boolean sobrouLinha = false;
            for (Afaturar linha : bebe) {
                NovoInternado registro = censo.computeIfAbsent(linha.getBam(), bam -> buscarCenso(bam, sigla));
                String motivo = motivoSeCoberta(linha, registro);
                if (motivo == null) {
                    sobrouLinha = true;
                    continue;
                }
                try {
                    producaoService.classificarManualmente(linha.getIdafaturar(),
                            InstrumentoRegistro.NAO_FATURAVEL, motivo, null, null);
                    marcadasDoBebe++;
                } catch (RuntimeException e) {
                    falhas++;
                    sobrouLinha = true;
                    LOG.warnf("[FATURAMENTO-AUTO] RN: producao %d nao marcada (%s)", linha.getIdafaturar(),
                            e.getMessage());
                }
            }
            if (sobrouLinha) deixadosParaEquipe++;
            if (marcadasDoBebe > 0) bebesMarcados++;
            linhasMarcadas += marcadasDoBebe;
        }

        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("bebes", porBebe.size());
        resultado.put("bebesMarcados", bebesMarcados);
        resultado.put("linhasMarcadas", linhasMarcadas);
        resultado.put("deixadosParaEquipe", deixadosParaEquipe);
        resultado.put("falhas", falhas);
        return resultado;
    }

    // Adulto/crianca internado (03/12/2026): exame, coleta, medicacao e procedimento lancados
    // durante a internacao iam para o BPA enquanto a mesma internacao era cobrada na AIH -
    // duplicidade SIA x SIH. Mesma trava de datas do RN, e mais uma: so mexe se o BAM tem
    // conta AIH, isto e, se a internacao esta de fato sendo cobrada no SIH. O que admite
    // registro de AIH (03/04/05) entra na conta como secundario; o resto sai como coberto.
    static final List<String> STATUS_INTERNADO = List.of("APTO_FATURAMENTO", "PRODUCAO_COM_CRITICA",
            "PENDENTE_CLASSIFICACAO", "REVISAO_RECOMENDADA");
    static final String MOTIVO_INTERNADO = "Robo do faturamento: producao de paciente internado com conta AIH, "
            + "coberta pela internacao (SIH). Nao entra no BPA.";

    public Map<String, Object> marcarInternadosCobertosPelaAih(int idcompetencia, String unidade) {
        String sigla = normalizarUnidade(unidade);
        List<Afaturar> linhas = Afaturar.list("idcompetencia = ?1 and status in ?2", idcompetencia, STATUS_INTERNADO);
        Map<Integer, NovoInternado> censo = new HashMap<>();
        Map<Integer, Boolean> temConta = new HashMap<>();
        int paraAih = 0, cobertas = 0, falhas = 0;
        for (Afaturar linha : linhas) {
            String atual = texto(linha.getInstrumentoRegistro());
            if (InstrumentoRegistro.AIH.name().equals(atual) || InstrumentoRegistro.NAO_FATURAVEL.name().equals(atual)
                    || InstrumentoRegistro.APAC.name().equals(atual) || InstrumentoRegistro.RAAS.name().equals(atual)) {
                continue;
            }
            if (ehRecemNascido(linha.getNomepaciente())) continue; // regra propria acima
            if (!sigla.isEmpty() && !sigla.equals(normalizarUnidade(linha.getUnidade()))) continue;
            int bam = linha.getBam();
            if (!temConta.computeIfAbsent(bam, b -> b > 0 && FaturamentoAih.count("bam", String.valueOf(b)) > 0)) {
                continue;
            }
            NovoInternado registro = censo.computeIfAbsent(bam, b -> buscarCenso(b, sigla));
            String motivo = motivoSeCoberta(linha, registro, MOTIVO_INTERNADO);
            if (motivo == null) continue;
            boolean aceitaAih = FaturamentoProducaoService.admiteRegistro(
                    texto(linha.getPa_tpreg()).replaceAll("\\D", ""), "03", "04", "05");
            try {
                producaoService.classificarManualmente(linha.getIdafaturar(),
                        aceitaAih ? InstrumentoRegistro.AIH : InstrumentoRegistro.NAO_FATURAVEL,
                        aceitaAih ? motivo + " Vai para a AIH como procedimento secundario." : motivo, null, null);
                if (aceitaAih) paraAih++; else cobertas++;
            } catch (RuntimeException e) {
                falhas++;
                LOG.warnf("[FATURAMENTO-AUTO] internado: producao %d nao marcada (%s)", linha.getIdafaturar(),
                        e.getMessage());
            }
        }
        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("linhasParaAih", paraAih);
        resultado.put("linhasCobertas", cobertas);
        resultado.put("falhas", falhas);
        return resultado;
    }

    private NovoInternado buscarCenso(int bam, String unidade) {
        if (bam <= 0 || unidade.isEmpty()) return null;
        return novoInternadoRepository.find("nbam = ?1 and unidade = ?2", bam, unidade).firstResult();
    }

    /**
     * Motivo auditado se a linha cai dentro da internacao do censo; null quando o robo nao
     * pode decidir (sem censo, sem data, antes da internacao ou depois da alta).
     */
    static String motivoSeCoberta(Afaturar linha, NovoInternado registro) {
        return motivoSeCoberta(linha, registro, MOTIVO);
    }

    static String motivoSeCoberta(Afaturar linha, NovoInternado registro, String prefixo) {
        if (registro == null) return null;
        LocalDate atendimento = data(linha.getData());
        LocalDate entrada = registro.getDiainternacao();
        if (atendimento == null || entrada == null) return null;
        LocalDate saida = registro.isAlta() ? registro.getDatadaacao() : null;
        if (registro.isAlta() && saida == null) return null;
        if (atendimento.isBefore(entrada)) return null;
        if (saida != null && atendimento.isAfter(saida)) return null;
        return prefixo + " Censo: BAM " + linha.getBam() + " internado em " + entrada
                + (saida != null ? ", alta em " + saida : ", sem alta registrada")
                + "; atendimento de " + atendimento + " dentro do periodo.";
    }

    static boolean ehRecemNascido(String nome) {
        return NOME_RN.matcher(texto(nome)).find();
    }

    static LocalDate data(String valor) {
        String t = texto(valor);
        try {
            Matcher iso = ISO.matcher(t);
            if (iso.find()) return LocalDate.of(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)),
                    Integer.parseInt(iso.group(3)));
            Matcher br = BR.matcher(t);
            if (br.find()) return LocalDate.of(Integer.parseInt(br.group(3)), Integer.parseInt(br.group(2)),
                    Integer.parseInt(br.group(1)));
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    static String normalizarUnidade(String valor) {
        return texto(valor).split(":")[0].trim().toUpperCase();
    }

    private static String texto(String valor) {
        return valor == null ? "" : valor.trim();
    }
}
