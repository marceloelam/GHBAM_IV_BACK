package br.com.iv.ccih;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bundles de prevencao de IRAS associadas a dispositivo (ANVISA, Medidas de Prevencao de IRAS, 2017;
 * IHI): insercao e manutencao de cateter central e de sonda vesical, e prevencao de pneumonia associada
 * a ventilacao. Adesao "tudo ou nada": a auditoria so e conforme sem nenhum item NAO.
 */
final class CcihBundleRules {

    private CcihBundleRules() {
    }

    static final String SIM = "SIM";
    static final String NAO = "NAO";
    static final String NA = "NA";

    /** Auditoria de insercao aceita ate 7 dias depois da insercao; manutencao ate 7 dias para tras. */
    static final int DIAS_RETROATIVOS = 7;
    /** Insercao recente sem auditoria aparece como pendente por 48 horas. */
    static final int HORAS_INSERCAO_PENDENTE = 48;

    record Item(String codigo, String rotulo, boolean permiteNa) {
    }

    record Bundle(String codigo, String rotulo, String curto, List<String> dispositivos, boolean insercao, List<Item> itens) {
    }

    static final Map<String, Bundle> BUNDLES = new LinkedHashMap<>();

    private static void add(Bundle b) {
        BUNDLES.put(b.codigo(), b);
    }

    static {
        add(new Bundle("CVC_INSERCAO", "Inserção de cateter venoso central", "Inserção CVC", List.of("CVC", "PICC"), true, List.of(
                new Item("HIGIENE_MAOS", "Higiene das mãos antes do procedimento", false),
                new Item("BARREIRA_MAXIMA", "Barreira máxima: gorro, máscara, avental e luvas estéreis e campo amplo", false),
                new Item("CLOREXIDINA", "Antissepsia da pele com clorexidina alcoólica > 0,5%, aguardando secar", false),
                new Item("SITIO", "Sítio adequado (evitar femoral no adulto); punção guiada por ultrassom quando disponível", false),
                new Item("CHECKLIST", "Checklist acompanhado por observador com autonomia para interromper", false),
                new Item("CURATIVO", "Curativo estéril e datado ao final", false))));
        add(new Bundle("CVC_MANUTENCAO", "Manutenção de cateter venoso central", "Manutenção CVC", List.of("CVC", "PICC"), false, List.of(
                new Item("NECESSIDADE", "Necessidade do cateter reavaliada hoje", false),
                new Item("CURATIVO", "Curativo limpo, seco, íntegro e na validade (gaze 48 h; transparente 7 dias)", false),
                new Item("CONECTORES", "Desinfecção de conectores com álcool 70% (5 a 15 s) antes de cada acesso", false),
                new Item("EQUIPOS", "Equipos e conectores datados e trocados no prazo", false),
                new Item("HIGIENE_MAOS", "Higiene das mãos antes do manuseio", false))));
        add(new Bundle("SVD_INSERCAO", "Inserção de sonda vesical de demora", "Inserção SVD", List.of("SVD"), true, List.of(
                new Item("INDICACAO", "Indicação documentada, sem alternativa (cateterismo intermitente, dispositivo externo)", false),
                new Item("TECNICA", "Técnica asséptica, material estéril e antissepsia do meato", false),
                new Item("SISTEMA", "Sistema de drenagem fechado conectado antes da inserção", false),
                new Item("FIXACAO", "Fixação adequada (coxa na mulher, hipogástrio no homem)", false))));
        add(new Bundle("SVD_MANUTENCAO", "Manutenção de sonda vesical de demora", "Manutenção SVD", List.of("SVD"), false, List.of(
                new Item("NECESSIDADE", "Necessidade da sonda reavaliada hoje", false),
                new Item("SISTEMA_FECHADO", "Sistema fechado, sem desconexões", false),
                new Item("BOLSA", "Bolsa abaixo do nível da bexiga e sem contato com o chão", false),
                new Item("FLUXO", "Fluxo livre e bolsa esvaziada antes de 2/3 da capacidade", false),
                new Item("FIXACAO", "Sonda fixada", false),
                new Item("HIGIENE_MEATO", "Higiene do meato uretral com água e sabão", false))));
        add(new Bundle("PAV", "Prevenção de pneumonia associada à ventilação", "PAV", List.of("TOT", "TQT"), false, List.of(
                new Item("CABECEIRA", "Cabeceira elevada entre 30 e 45 graus", false),
                new Item("SEDACAO", "Interrupção diária da sedação e avaliação de extubação", true),
                new Item("HIGIENE_ORAL", "Higiene oral com antisséptico conforme protocolo", false),
                new Item("CUFF", "Pressão do cuff entre 25 e 30 cmH2O", true),
                new Item("CIRCUITO", "Circuito sem condensado, trocado só se sujo ou com defeito", false))));
    }

    /** Bundles que se aplicam ao tipo de dispositivo (manutencao primeiro). */
    static List<Bundle> doDispositivo(String tipo) {
        return BUNDLES.values().stream().filter(b -> b.dispositivos().contains(tipo))
                .sorted((a, b) -> Boolean.compare(a.insercao(), b.insercao())).toList();
    }

    /**
     * Valida as respostas (todos os itens, SIM/NAO/NA, NA so onde permitido) e devolve se a auditoria e
     * conforme: nenhum NAO e ao menos um SIM.
     */
    static boolean conforme(Bundle b, Map<String, String> respostas) {
        if (respostas == null) throw new IllegalArgumentException("Responda os itens do bundle.");
        int sim = 0;
        boolean falha = false;
        for (Item i : b.itens()) {
            String r = respostas.get(i.codigo());
            if (r == null) throw new IllegalArgumentException("Responda o item: " + i.rotulo());
            switch (r) {
                case SIM -> sim++;
                case NAO -> falha = true;
                case NA -> {
                    if (!i.permiteNa()) throw new IllegalArgumentException("O item nao aceita 'nao se aplica': " + i.rotulo());
                }
                default -> throw new IllegalArgumentException("Resposta invalida no item: " + i.rotulo());
            }
        }
        for (String k : respostas.keySet()) {
            if (b.itens().stream().noneMatch(i -> i.codigo().equals(k))) throw new IllegalArgumentException("Item desconhecido: " + k);
        }
        return !falha && sim > 0;
    }

    static Double percentual(long parte, long total) {
        return total == 0 ? null : Math.round(parte * 1000.0 / total) / 10.0;
    }
}
