package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.inteiro;
import static br.com.iv.hospital.HospDb.longo;
import static br.com.iv.hospital.HospDb.p;
import static br.com.iv.hospital.HospDb.texto;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Quimioterapia (RDC 220/2004): prescricao medica, avaliacao farmaceutica, preparo com dupla conferencia e administracao.
 * O esquema de doses e cadastrado e aprovado pela propria unidade; aqui so ha conta, conferencia e rastro.
 */
@ApplicationScoped
public class QuimioterapiaService {

    private static final Pattern ISO = Pattern.compile("^(\\d{4})[-/](\\d{2})[-/](\\d{2})");
    private static final Pattern BR = Pattern.compile("^(\\d{2})[-/](\\d{2})[-/](\\d{4})");

    @Inject
    HospDb h;

    // ---- Protocolos ----

    /** Entrega a unidade os modelos do catalogo que ela ainda nao tem, sem aprovacao; os desativados nao voltam. */
    @Transactional
    public List<Map<String, Object>> protocolos(Ator ator) {
        h.executar("INSERT INTO onco_protocolo (unidade, nome, indicacao, referencia, intervalo_dias, ciclos, cid, finalidade, itens, criado_por) "
                + "SELECT CAST(:un AS varchar), m.nome, m.indicacao, m.referencia, m.intervalo_dias, m.ciclos, m.cid, m.finalidade, m.itens, 'Catálogo do sistema' FROM onco_protocolo_modelo m "
                + "WHERE NOT EXISTS (SELECT 1 FROM onco_protocolo p WHERE p.unidade = :un AND p.nome = m.nome) ON CONFLICT (unidade, nome) DO NOTHING", "un", ator.unidade());
        return h.lista("SELECT * FROM onco_protocolo WHERE unidade = :un ORDER BY ativo DESC, nome, id", "un", ator.unidade());
    }

    @Transactional
    public void salvarProtocolo(Ator ator, Entrada e) {
        ator.exigir("O protocolo é cadastrado pelo médico ou pelo farmacêutico.", "kmedico", "kfarmaciacentral", "ppharmacia");
        String nome = e.exigido("nome", "Nome do protocolo", 80);
        List<Map<String, Object>> itens = new ArrayList<>();
        Set<String> nomes = new HashSet<>();
        for (Entrada i : e.lista("itens")) {
            String farmaco = i.exigido("farmaco", "Medicamento", 120);
            if (!nomes.add(farmaco.toUpperCase())) throw HospErro.invalido(farmaco + " está repetido: junte os dias em uma linha só.");
            List<Integer> dias = new ArrayList<>();
            for (String d : i.exigido("dias", "Dias de " + farmaco, 100).split("[,; ]+")) {
                try {
                    int n = Integer.parseInt(d);
                    if (n < 1 || n > 180) throw new NumberFormatException();
                    if (!dias.contains(n)) dias.add(n);
                } catch (NumberFormatException x) {
                    throw HospErro.invalido("Dias de " + farmaco + ": use números separados por vírgula, como 1, 8, 15.");
                }
            }
            itens.add(p("farmaco", farmaco, "base", i.opcao("base", "Base da dose de " + farmaco, QuimioRules.BASES), "valor", i.numeroExigido("valor", "Dose de " + farmaco, "0.001", "100000"),
                    "maxima", i.numero("maxima", "Dose máxima de " + farmaco, "0.001", "100000"), "limite_acumulado", i.numero("limite_acumulado", "Limite acumulado de " + farmaco, "0.1", "100000"),
                    "via", i.exigido("via", "Via de " + farmaco, 20), "diluente", i.texto("diluente", "Diluente", 120), "minutos", i.inteiro("minutos", "Tempo de infusão", 0, 10080),
                    "vesicante", i.logico("vesicante"), "dias", dias));
        }
        if (itens.isEmpty()) throw HospErro.invalido("Inclua ao menos um medicamento.");
        // Protocolo em uso nao muda por baixo de quem ja esta em tratamento: cadastre outro com novo nome.
        if (h.contar("SELECT count(*) FROM onco_protocolo WHERE unidade = :un AND nome = :n", "un", ator.unidade(), "n", nome) > 0) {
            throw HospErro.conflito("Já existe protocolo com esse nome. Para alterar, cadastre uma nova versão (ex.: " + nome + " v2) e desative a anterior.");
        }
        h.inserir("onco_protocolo", p("unidade", ator.unidade(), "nome", nome, "indicacao", e.texto("indicacao", "Indicação", 200), "referencia", e.motivo("referencia", "Referência bibliográfica", 300),
                "intervalo_dias", e.inteiroExigido("intervalo_dias", "Intervalo entre ciclos", 1, 180), "ciclos", e.inteiroExigido("ciclos", "Número de ciclos", 1, 60),
                "itens", HospDb.json(itens), "criado_por", ator.assinatura()));
        h.log(ator, "QUIMIOTERAPIA", "cadastrou o protocolo " + nome, null);
    }

    @Transactional
    public void decidirProtocolo(Ator ator, long id, String acao) {
        Map<String, Object> pr = h.travar("onco_protocolo", id, ator);
        if ("aprovar".equals(acao)) {
            ator.exigir("A aprovação é do médico.", "kmedico");
            if (pr.get("aprovado_por") != null) throw HospErro.conflito("Protocolo já aprovado.");
            if (pr.get("criado_por").equals(ator.assinatura())) throw HospErro.conflito("Quem cadastrou não pode aprovar: peça a outro médico.");
            h.alterar("onco_protocolo", id, p("aprovado_por", ator.assinatura(), "aprovado_em", LocalDateTime.now().withNano(0)));
        } else if ("desativar".equals(acao)) {
            ator.exigir("Ação do médico ou do farmacêutico.", "kmedico", "kfarmaciacentral", "ppharmacia");
            h.alterar("onco_protocolo", id, p("ativo", false));
        } else {
            throw HospErro.invalido("Ação inválida.");
        }
        h.log(ator, "QUIMIOTERAPIA", acao + " o protocolo " + pr.get("nome"), null);
    }

    // ---- Planos ----

    public List<Map<String, Object>> planos(Ator ator) {
        return h.lista("SELECT pl.*, pr.nome AS protocolo, pr.ciclos, pr.intervalo_dias, pr.itens AS itens_protocolo, (SELECT max(numero) FROM onco_ciclo c WHERE c.idplano = pl.id AND c.status <> 'CANCELADO') AS ultimo_ciclo, "
                + "(SELECT max(data_d1) FROM onco_ciclo c WHERE c.idplano = pl.id AND c.status <> 'CANCELADO') AS ultimo_d1 FROM onco_plano pl JOIN onco_protocolo pr ON pr.id = pl.idprotocolo "
                + "WHERE pl.unidade = :un AND (pl.status = 'ATIVO' OR pl.criado_em > now() - interval '365 days') ORDER BY pl.status, pl.paciente", "un", ator.unidade());
    }

    @Transactional
    public void abrirPlano(Ator ator, Entrada e) {
        ator.exigir("O plano de tratamento é do médico.", "kmedico");
        Map<String, Object> pr = h.travar("onco_protocolo", e.id("idprotocolo", "Protocolo"), ator);
        if (!HospDb.sim(pr.get("ativo")) || pr.get("aprovado_por") == null) throw HospErro.conflito("O protocolo precisa estar ativo e aprovado por um segundo médico.");
        if (!e.logico("consentimento")) throw HospErro.invalido("Confirme que o termo de consentimento foi assinado.");
        Map<String, Object> c = h.camposPaciente(e, ator);
        if (h.contar("SELECT count(*) FROM onco_plano WHERE unidade = :un AND idpaciente = :p AND idprotocolo = :pr AND status = 'ATIVO'", "un", ator.unidade(), "p", c.get("idpaciente"), "pr", longo(pr.get("id"))) > 0) {
            throw HospErro.conflito("O paciente já tem plano ativo com este protocolo.");
        }
        c.putAll(p("idprotocolo", longo(pr.get("id")), "cid", e.exigido("cid", "CID", 8).toUpperCase(), "estadiamento", e.texto("estadiamento", "Estadiamento", 40),
                "finalidade", e.opcao("finalidade", "Finalidade", List.of("CURATIVA", "ADJUVANTE", "NEOADJUVANTE", "PALIATIVA", "CONTROLE")), "ecog", e.inteiroExigido("ecog", "ECOG", 0, 4),
                "alergias", e.exigido("alergias", "Alergias (ou \"nega\")", 300), "apac", e.texto("apac", "APAC", 20), "consentimento", true, "criado_por", ator.assinatura()));
        h.inserir("onco_plano", c);
        h.log(ator, "QUIMIOTERAPIA", "abriu plano com o protocolo " + pr.get("nome"), c.get("bam"));
    }

    @Transactional
    public void encerrarPlano(Ator ator, long id, Entrada e) {
        ator.exigir("Encerrar o plano é do médico.", "kmedico");
        Map<String, Object> pl = h.travar("onco_plano", id, ator);
        if (!"ATIVO".equals(pl.get("status"))) throw HospErro.conflito("Plano já encerrado.");
        if (h.contar("SELECT count(*) FROM onco_ciclo WHERE idplano = :id AND status NOT IN ('CONCLUIDO','CANCELADO')", "id", id) > 0) throw HospErro.conflito("Há ciclo em andamento: conclua ou cancele antes.");
        String status = e.opcao("status", "Situação", List.of("CONCLUIDO", "SUSPENSO"));
        h.alterar("onco_plano", id, p("status", status, "motivo", e.motivo("motivo", "Motivo", 300)));
        h.log(ator, "QUIMIOTERAPIA", "encerrou o plano (" + status.toLowerCase() + ")", pl.get("bam"));
    }

    // ---- Ciclos ----

    public List<Map<String, Object>> ciclos(Ator ator) {
        List<Map<String, Object>> l = h.lista("SELECT c.*, pl.paciente, pl.bam, pl.alergias, pl.cid, pr.nome AS protocolo FROM onco_ciclo c JOIN onco_plano pl ON pl.id = c.idplano JOIN onco_protocolo pr ON pr.id = pl.idprotocolo "
                + "WHERE c.unidade = :un AND (c.status NOT IN ('CONCLUIDO','CANCELADO') OR c.data_d1 > current_date - 90) ORDER BY c.data_d1 DESC, c.id DESC", "un", ator.unidade());
        Map<Long, List<Map<String, Object>>> adm = new java.util.HashMap<>();
        h.lista("SELECT a.* FROM onco_administracao a JOIN onco_ciclo c ON c.id = a.idciclo WHERE c.unidade = :un AND (c.status NOT IN ('CONCLUIDO','CANCELADO') OR c.data_d1 > current_date - 90) ORDER BY a.id", "un", ator.unidade())
                .forEach(a -> adm.computeIfAbsent(longo(a.get("idciclo")), k -> new ArrayList<>()).add(a));
        l.forEach(c -> c.put("administracoes", adm.getOrDefault(longo(c.get("id")), List.of())));
        return l;
    }

    static Integer idade(String nascimento, LocalDate hoje) {
        try {
            Matcher m = ISO.matcher(nascimento.trim());
            if (m.find()) return Period.between(LocalDate.of(num(m.group(1)), num(m.group(2)), num(m.group(3))), hoje).getYears();
            m = BR.matcher(nascimento.trim());
            if (m.find()) return Period.between(LocalDate.of(num(m.group(3)), num(m.group(2)), num(m.group(1))), hoje).getYears();
        } catch (java.time.DateTimeException e) {
            return null;
        }
        return null;
    }

    private static int num(String s) {
        return Integer.parseInt(s);
    }

    private static Double dec(Object v) {
        return v == null ? null : ((Number) v).doubleValue();
    }

    /** Monta as doses do ciclo. Com simular=true devolve a conta sem gravar, para o medico conferir e ajustar. */
    @Transactional
    public Map<String, Object> prescrever(Ator ator, Entrada e) {
        ator.exigir("A prescrição é do médico.", "kmedico");
        Map<String, Object> pl = h.travar("onco_plano", e.id("idplano", "Plano"), ator);
        if (!"ATIVO".equals(pl.get("status"))) throw HospErro.conflito("Plano encerrado.");
        Map<String, Object> pr = h.um("SELECT * FROM onco_protocolo WHERE id = :id", "id", longo(pl.get("idprotocolo")));
        Map<String, Object> ult = h.um("SELECT * FROM onco_ciclo WHERE idplano = :id AND status <> 'CANCELADO' ORDER BY numero DESC LIMIT 1", "id", longo(pl.get("id")));
        boolean simular = e.logico("simular");
        if (!simular && ult != null && !"CONCLUIDO".equals(ult.get("status"))) throw HospErro.conflito("O ciclo " + ult.get("numero") + " ainda não foi concluído.");
        double peso = e.numeroExigido("peso", "Peso", "1", "400").doubleValue();
        double altura = e.numeroExigido("altura", "Altura (cm)", "40", "250").doubleValue();
        BigDecimal creat = e.numero("creatinina", "Creatinina", "0.1", "30");
        Integer neut = e.inteiro("neutrofilos", "Neutrófilos", 0, 500000);
        Integer plaq = e.inteiro("plaquetas", "Plaquetas", 0, 3000000);
        LocalDate d1 = e.data("data_d1", "Data do D1");
        if (d1 == null) throw HospErro.invalido("Informe: Data do D1.");
        double sc = QuimioRules.superficie(peso, altura);
        Map<String, Object> pac = h.paciente(inteiro(pl.get("bam")), ator);
        Integer anos = idade(texto(pac.get("nascimento")), LocalDate.now());
        Double dep = creat == null || anos == null ? null : QuimioRules.depuracao(anos, peso, creat.doubleValue(), texto(pac.get("sexo")).toUpperCase().startsWith("F"));
        List<String> avisos = new ArrayList<>(QuimioRules.alertasCiclo(neut, plaq, ult == null ? null : dec(ult.get("peso")), peso, (Integer) pl.get("ecog")));
        int numero = ult == null ? 1 : inteiro(ult.get("numero")) + 1;
        if (numero > inteiro(pr.get("ciclos"))) avisos.add("Ciclo " + numero + ": o protocolo prevê " + pr.get("ciclos") + ".");
        if (ult != null && d1.isBefore(LocalDate.parse(texto(ult.get("data_d1"))).plusDays(inteiro(pr.get("intervalo_dias"))))) avisos.add("Intervalo menor que os " + pr.get("intervalo_dias") + " dias do protocolo.");
        List<Map<String, Object>> itens = new ArrayList<>();
        List<Entrada> ajustes = e.lista("itens");
        for (Object o : (List<?>) pr.get("itens")) {
            Map<?, ?> i = (Map<?, ?>) o;
            String farmaco = texto(i.get("farmaco"));
            Double calc = QuimioRules.dose(texto(i.get("base")), dec(i.get("valor")), sc, peso, dep);
            if (calc == null) throw HospErro.invalido(farmaco + ": a dose por AUC exige creatinina e data de nascimento no cadastro.");
            Entrada aj = ajustes.stream().filter(a -> farmaco.equals(a.texto("farmaco", "Medicamento", 120))).findFirst().orElse(null);
            BigDecimal informada = aj == null ? null : aj.numero("dose", "Dose de " + farmaco, "0", "100000");
            Double max = dec(i.get("maxima"));
            double dose = informada != null ? informada.doubleValue() : arred(max == null ? calc : Math.min(calc, max));
            int dias = ((List<?>) i.get("dias")).size();
            Double acum = dec(i.get("limite_acumulado")) == null ? null : acumulada(longo(inteiro(pl.get("idpaciente"))), farmaco);
            // No acumulado conta o ciclo inteiro (todos os dias).
            avisos.addAll(QuimioRules.alertasDose(farmaco, max == null ? calc : Math.min(calc, max), dose, max, acum == null ? null : acum + dose * (dias - 1) / sc, dec(i.get("limite_acumulado")), sc));
            itens.add(p("farmaco", farmaco, "base", i.get("base"), "valor", i.get("valor"), "calculada", arred(calc), "dose", dose, "via", i.get("via"), "diluente", i.get("diluente"), "minutos", i.get("minutos"),
                    "vesicante", i.get("vesicante"), "dias", i.get("dias"), "limite_acumulado", i.get("limite_acumulado"), "acumulada_antes", acum == null ? null : arred(acum)));
        }
        if (simular) return p("numero", numero, "superficie", sc, "depuracao", dep == null ? null : arred(dep), "itens", itens, "avisos", avisos);
        String assumido = e.assumir(avisos);
        h.inserir("onco_ciclo", p("unidade", ator.unidade(), "idplano", longo(pl.get("id")), "numero", numero, "data_d1", d1, "peso", BigDecimal.valueOf(peso), "altura", BigDecimal.valueOf(altura), "creatinina", creat,
                "neutrofilos", neut, "plaquetas", plaq, "hemoglobina", e.numero("hemoglobina", "Hemoglobina", "1", "25"), "superficie", BigDecimal.valueOf(sc), "itens", HospDb.json(itens),
                "justificativa", assumido, "prescrito_por", ator.assinatura()));
        h.log(ator, "QUIMIOTERAPIA", "prescreveu o ciclo " + numero + " de " + pr.get("nome") + (assumido == null ? "" : ". " + assumido), pl.get("bam"));
        return p("numero", numero);
    }

    /** mg/m2 ja administrados deste medicamento ao paciente, em qualquer plano e unidade do banco. */
    private Double acumulada(long idpaciente, String farmaco) {
        return dec(h.um("SELECT coalesce(sum(CAST(i.item ->> 'dose' AS numeric) / c.superficie), 0) AS v FROM onco_administracao a JOIN onco_ciclo c ON c.id = a.idciclo JOIN onco_plano pl ON pl.id = c.idplano "
                + "CROSS JOIN LATERAL jsonb_array_elements(c.itens) AS i(item) WHERE pl.idpaciente = :p AND upper(a.farmaco) = upper(:f) AND upper(i.item ->> 'farmaco') = upper(a.farmaco)", "p", idpaciente, "f", farmaco).get("v"));
    }

    private static double arred(double v) {
        return BigDecimal.valueOf(v).setScale(v < 10 ? 2 : 1, RoundingMode.HALF_UP).doubleValue();
    }

    @Transactional
    public void agir(Ator ator, long id, String acao, Entrada e) {
        Map<String, Object> c = h.travar("onco_ciclo", id, ator);
        Map<String, Object> pl = h.um("SELECT bam FROM onco_plano WHERE id = :id", "id", longo(c.get("idplano")));
        String status = texto(c.get("status"));
        LocalDateTime agora = LocalDateTime.now().withNano(0);
        String extra = "";
        switch (acao) {
            case "validar" -> {
                ator.exigir("A avaliação da prescrição é do farmacêutico.", "kfarmaciacentral", "ppharmacia");
                exigir(status, "PRESCRITO");
                if (c.get("prescrito_por").equals(ator.assinatura())) throw HospErro.conflito("Quem prescreveu não pode validar.");
                h.alterar("onco_ciclo", id, p("status", "VALIDADO", "validado_em", agora, "validado_por", ator.assinatura()));
            }
            case "preparar" -> {
                ator.exigir("O preparo é do farmacêutico.", "kfarmaciacentral", "ppharmacia");
                exigir(status, "VALIDADO");
                h.alterar("onco_ciclo", id, p("status", "PREPARADO", "preparado_em", agora, "preparado_por", ator.assinatura(), "conferido_por", outro(ator, e)));
            }
            case "administrar" -> {
                ator.exigir("A administração é da enfermagem.", "kenfermagem");
                exigir(status, "PREPARADO", "ADMINISTRACAO");
                if (e.inteiroExigido("bam_conferido", "BAM da pulseira", 1, Integer.MAX_VALUE) != inteiro(pl.get("bam"))) throw HospErro.conflito("PACIENTE ERRADO: o BAM da pulseira não é o desta quimioterapia.");
                String farmaco = e.exigido("farmaco", "Medicamento", 120);
                int dia = e.inteiroExigido("dia", "Dia do ciclo", 1, 180);
                Map<?, ?> item = ((List<?>) c.get("itens")).stream().map(i -> (Map<?, ?>) i).filter(i -> farmaco.equals(i.get("farmaco"))).findFirst().orElse(null);
                if (item == null || ((List<?>) item.get("dias")).stream().noneMatch(d -> inteiro(d) == dia)) throw HospErro.invalido("Esse medicamento não está previsto para o D" + dia + ".");
                if (h.contar("SELECT count(*) FROM onco_administracao WHERE idciclo = :id AND farmaco = :f AND dia = :d", "id", id, "f", farmaco, "d", dia) > 0) throw HospErro.conflito(farmaco + " do D" + dia + " já foi administrado.");
                List<String> avisos = new ArrayList<>();
                LocalDate previsto = LocalDate.parse(texto(c.get("data_d1"))).plusDays(dia - 1L);
                if (!previsto.equals(LocalDate.now())) avisos.add("O D" + dia + " está previsto para " + previsto.format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy")) + ", não para hoje.");
                if (HospDb.sim(item.get("vesicante"))) avisos.addAll(e.logico("retorno_venoso") ? List.of() : List.of(farmaco + " é vesicante: confirme o retorno venoso antes de iniciar."));
                String assumido = e.assumir(avisos);
                h.inserir("onco_administracao", p("idciclo", id, "farmaco", farmaco, "dia", dia, "lote", e.exigido("lote", "Lote", 60), "acesso", e.exigido("acesso", "Acesso venoso", 60), "inicio", agora,
                        "administrado_por", ator.assinatura(), "conferido_por", outro(ator, e)));
                h.alterar("onco_ciclo", id, p("status", "ADMINISTRACAO"));
                extra = ": " + farmaco + " D" + dia + (assumido == null ? "" : ". " + assumido);
            }
            case "finalizar" -> {
                ator.exigir("A administração é da enfermagem.", "kenfermagem");
                exigir(status, "ADMINISTRACAO");
                String inter = e.opcao("intercorrencia", "Intercorrência", List.of("NENHUMA", "EXTRAVASAMENTO", "HIPERSENSIBILIDADE", "OUTRA"));
                String conduta = "NENHUMA".equals(inter) ? null : e.motivo("conduta", "Conduta", 1000);
                if (h.executar("UPDATE onco_administracao SET fim = :fim, intercorrencia = :i, conduta = :c WHERE id = :a AND idciclo = :id AND fim IS NULL",
                        "fim", agora, "i", inter, "c", conduta, "a", e.id("idadministracao", "Administração"), "id", id) != 1) throw HospErro.conflito("Administração já finalizada.");
                extra = "NENHUMA".equals(inter) ? "" : " com " + inter.toLowerCase();
                int previstas = ((List<?>) c.get("itens")).stream().mapToInt(i -> ((List<?>) ((Map<?, ?>) i).get("dias")).size()).sum();
                if (h.contar("SELECT count(*) FROM onco_administracao WHERE idciclo = :id AND fim IS NOT NULL", "id", id) == previstas) h.alterar("onco_ciclo", id, p("status", "CONCLUIDO"));
            }
            case "encerrar" -> {
                ator.exigir("Encerrar o ciclo é do médico.", "kmedico");
                exigir(status, "ADMINISTRACAO");
                if (h.contar("SELECT count(*) FROM onco_administracao WHERE idciclo = :id AND fim IS NULL", "id", id) > 0) throw HospErro.conflito("Há infusão em andamento.");
                h.alterar("onco_ciclo", id, p("status", "CONCLUIDO", "motivo", e.motivo("motivo", "Por que o ciclo não foi completado", 300)));
            }
            case "cancelar" -> {
                ator.exigir("Cancelar é do médico ou do farmacêutico.", "kmedico", "kfarmaciacentral", "ppharmacia");
                exigir(status, "PRESCRITO", "VALIDADO", "PREPARADO");
                h.alterar("onco_ciclo", id, p("status", "CANCELADO", "motivo", e.motivo("motivo", "Motivo", 300)));
            }
            default -> throw HospErro.invalido("Ação inválida.");
        }
        h.log(ator, "QUIMIOTERAPIA", acao + " o ciclo " + c.get("numero") + extra, pl.get("bam"));
    }

    private static String outro(Ator ator, Entrada e) {
        String c = e.exigido("conferido_por", "Segundo profissional que conferiu", 160);
        if (c.contains(ator.matricula())) throw HospErro.invalido("A conferência precisa ser de outro profissional.");
        return c;
    }

    private static void exigir(String atual, String... aceitos) {
        if (!List.of(aceitos).contains(atual)) throw HospErro.conflito("O ciclo mudou de situação. Atualize a tela.");
    }
}
