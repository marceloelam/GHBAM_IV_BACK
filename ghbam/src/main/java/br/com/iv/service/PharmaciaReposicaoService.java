package br.com.iv.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import br.com.iv.dto.LogDto;
import br.com.iv.entity.PharmaciaReposicaoParametro;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

@ApplicationScoped
public class PharmaciaReposicaoService {
    @Inject EntityManager em;
    @Inject LogService logs;

    /** Null quando a unidade ainda nao definiu: a tela usa o padrao do sistema. */
    public PharmaciaReposicaoParametro ler(String unidade) {
        return em.find(PharmaciaReposicaoParametro.class, unidade);
    }

    @Transactional
    public PharmaciaReposicaoParametro salvar(String unidade, String matricula, PharmaciaReposicaoParametro novo) {
        // Mesmos limites da tela (pharmaciaPrevisao.js) e dos CHECKs da V327.
        if (novo == null) throw new IllegalArgumentException("Informe os parametros.");
        exigir(novo.prazoDias, 1, 90, "Prazo de entrega");
        exigir(novo.segurancaDias, 0, 90, "Reserva de seguranca");
        exigir(novo.coberturaDias, 1, 180, "Abastecer por");
        exigir(novo.janelaDias, 30, 180, "Consumo analisado");
        PharmaciaReposicaoParametro p = ler(unidade);
        boolean primeiro = p == null;
        String antes = primeiro ? "padrao do sistema" : resumo(p);
        if (!primeiro && antes.equals(resumo(novo))) return p;
        if (primeiro) { p = new PharmaciaReposicaoParametro(); p.unidade = unidade; }
        p.prazoDias = novo.prazoDias; p.segurancaDias = novo.segurancaDias; p.coberturaDias = novo.coberturaDias; p.janelaDias = novo.janelaDias;
        p.atualizadoPor = matricula; p.atualizadoEm = LocalDateTime.now();
        if (primeiro) em.persist(p);
        em.flush();
        LogDto log = new LogDto(); log.setData(LocalDate.now()); log.setHora(LocalTime.now().toString().substring(0, 5)); log.setUnidade(unidade);
        log.setEvento(matricula + " alterou parametros de reposicao da farmacia: de " + antes + " para " + resumo(p)); logs.salvarLog(log);
        return p;
    }

    private static void exigir(Integer valor, int min, int max, String campo) {
        if (valor == null || valor < min || valor > max) throw new IllegalArgumentException(campo + ": informe de " + min + " a " + max + " dias.");
    }
    private static String resumo(PharmaciaReposicaoParametro p) {
        return "prazo " + p.prazoDias + ", reserva " + p.segurancaDias + ", cobertura " + p.coberturaDias + ", consumo de " + p.janelaDias + " dias";
    }
}
