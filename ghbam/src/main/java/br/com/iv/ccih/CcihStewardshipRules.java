package br.com.iv.ccih;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stewardship de antimicrobianos (ANVISA, Diretriz nacional para elaboracao de programa de gerenciamento
 * do uso de antimicrobianos, 2023; IDSA/SHEA 2016): time-out de 48-72 h, duracao, troca IV para VO,
 * antimicrobiano de reserva sem cultura e associacao redundante. As regras so sugerem: decide a CCIH.
 */
public final class CcihStewardshipRules {

    public static final int HORAS_TIME_OUT = 48;
    public static final int DIAS_DURACAO = 7;
    public static final int HORAS_IV_VO = 72;
    public static final int HORAS_RESERVA_SEM_CULTURA = 24;

    // Marcadores do catalogo
    static final String BETALACTAMICO = "BL";
    static final String ANAEROBIO = "ANA";
    static final String MRSA = "MRSA";
    static final String ANTIFUNGICO = "FUN";
    static final String RESERVA = "RES";
    static final String VO_ALTA = "VO";

    public record Atb(String codigo, String nome, String classe, Set<String> marcas) {
        public boolean tem(String marca) {
            return marcas.contains(marca);
        }
    }

    /** Ordem importa: combinacoes e nomes mais especificos antes (ex.: ceftazidima-avibactam antes de ceftazidima). */
    public static final List<Atb> CATALOGO = new ArrayList<>();
    private static final Map<String, Atb> POR_CODIGO = new LinkedHashMap<>();
    private static final Map<String, String[]> TERMOS = new LinkedHashMap<>();

    public static final Map<String, String> TIPOS = new LinkedHashMap<>();
    public static final Map<String, String> DESFECHOS = new LinkedHashMap<>();
    public static final Map<String, String> ALERTAS = new LinkedHashMap<>();

    public static final String MANTER = "MANTER";
    public static final String PENDENTE = "PENDENTE";
    public static final String NAO_SE_APLICA = "NAO_SE_APLICA";

    static {
        atb("AMOXICILINA_CLAVULANATO", "Amoxicilina + clavulanato", "Penicilina + inibidor", new String[] {"AMOXICILINA", "CLAVULAN"}, BETALACTAMICO, ANAEROBIO);
        atb("AMPICILINA_SULBACTAM", "Ampicilina + sulbactam", "Penicilina + inibidor", new String[] {"AMPICILINA", "SULBACTAM"}, BETALACTAMICO, ANAEROBIO);
        atb("PIPERACILINA_TAZOBACTAM", "Piperacilina + tazobactam", "Penicilina + inibidor", new String[] {"PIPERACILIN"}, BETALACTAMICO, ANAEROBIO);
        atb("AMOXICILINA", "Amoxicilina", "Penicilina", new String[] {"AMOXICILIN"}, BETALACTAMICO);
        atb("AMPICILINA", "Ampicilina", "Penicilina", new String[] {"AMPICILIN"}, BETALACTAMICO);
        atb("OXACILINA", "Oxacilina", "Penicilina", new String[] {"OXACILIN"}, BETALACTAMICO);
        atb("PENICILINA", "Penicilina", "Penicilina", new String[] {"PENICILIN"}, BETALACTAMICO);
        atb("CEFTAZIDIMA_AVIBACTAM", "Ceftazidima + avibactam", "Cefalosporina + inibidor", new String[] {"AVIBACTAM"}, BETALACTAMICO, RESERVA);
        atb("CEFTOLOZANO_TAZOBACTAM", "Ceftolozano + tazobactam", "Cefalosporina + inibidor", new String[] {"CEFTOLOZAN"}, BETALACTAMICO, RESERVA);
        atb("CEFALEXINA", "Cefalexina", "Cefalosporina 1ª geração", new String[] {"CEFALEXIN"}, BETALACTAMICO);
        atb("CEFAZOLINA", "Cefazolina", "Cefalosporina 1ª geração", new String[] {"CEFAZOLIN"}, BETALACTAMICO);
        atb("CEFALOTINA", "Cefalotina", "Cefalosporina 1ª geração", new String[] {"CEFALOTIN"}, BETALACTAMICO);
        atb("CEFUROXIMA", "Cefuroxima", "Cefalosporina 2ª geração", new String[] {"CEFUROXIM"}, BETALACTAMICO);
        atb("CEFTRIAXONA", "Ceftriaxona", "Cefalosporina 3ª geração", new String[] {"CEFTRIAX"}, BETALACTAMICO);
        atb("CEFOTAXIMA", "Cefotaxima", "Cefalosporina 3ª geração", new String[] {"CEFOTAXIM"}, BETALACTAMICO);
        atb("CEFTAZIDIMA", "Ceftazidima", "Cefalosporina 3ª geração", new String[] {"CEFTAZIDIM"}, BETALACTAMICO);
        atb("CEFEPIMA", "Cefepima", "Cefalosporina 4ª geração", new String[] {"CEFEPIM"}, BETALACTAMICO);
        atb("ERTAPENEM", "Ertapenem", "Carbapenêmico", new String[] {"ERTAPENEM"}, BETALACTAMICO, ANAEROBIO, RESERVA);
        atb("MEROPENEM", "Meropenem", "Carbapenêmico", new String[] {"MEROPENEM"}, BETALACTAMICO, ANAEROBIO, RESERVA);
        atb("IMIPENEM", "Imipenem", "Carbapenêmico", new String[] {"IMIPENEM"}, BETALACTAMICO, ANAEROBIO, RESERVA);
        atb("AZTREONAM", "Aztreonam", "Monobactâmico", new String[] {"AZTREONAM"}, BETALACTAMICO);
        atb("VANCOMICINA", "Vancomicina", "Glicopeptídeo", new String[] {"VANCOMICIN"}, MRSA);
        atb("TEICOPLANINA", "Teicoplanina", "Glicopeptídeo", new String[] {"TEICOPLANIN"}, MRSA);
        atb("LINEZOLIDA", "Linezolida", "Oxazolidinona", new String[] {"LINEZOLID"}, MRSA, VO_ALTA);
        atb("DAPTOMICINA", "Daptomicina", "Lipopeptídeo", new String[] {"DAPTOMICIN"}, MRSA);
        atb("SULFAMETOXAZOL_TRIMETOPRIMA", "Sulfametoxazol + trimetoprima", "Sulfonamida", new String[] {"SULFAMETOXAZOL"}, VO_ALTA);
        atb("CIPROFLOXACINO", "Ciprofloxacino", "Fluoroquinolona", new String[] {"CIPROFLOXAC"}, VO_ALTA);
        atb("LEVOFLOXACINO", "Levofloxacino", "Fluoroquinolona", new String[] {"LEVOFLOXAC"}, VO_ALTA);
        atb("MOXIFLOXACINO", "Moxifloxacino", "Fluoroquinolona", new String[] {"MOXIFLOXAC"}, VO_ALTA, ANAEROBIO);
        atb("METRONIDAZOL", "Metronidazol", "Nitroimidazol", new String[] {"METRONIDAZOL"}, VO_ALTA, ANAEROBIO);
        atb("CLINDAMICINA", "Clindamicina", "Lincosamida", new String[] {"CLINDAMICIN"}, VO_ALTA, ANAEROBIO);
        atb("AZITROMICINA", "Azitromicina", "Macrolídeo", new String[] {"AZITROMICIN"});
        atb("CLARITROMICINA", "Claritromicina", "Macrolídeo", new String[] {"CLARITROMICIN"});
        atb("DOXICICLINA", "Doxiciclina", "Tetraciclina", new String[] {"DOXICICLIN"}, VO_ALTA);
        atb("TIGECICLINA", "Tigeciclina", "Glicilciclina", new String[] {"TIGECICLIN"}, RESERVA, ANAEROBIO);
        atb("GENTAMICINA", "Gentamicina", "Aminoglicosídeo", new String[] {"GENTAMICIN"});
        atb("AMICACINA", "Amicacina", "Aminoglicosídeo", new String[] {"AMICACIN"});
        atb("POLIMIXINA_E", "Polimixina E (colistina)", "Polimixina", new String[] {"COLISTI"}, RESERVA);
        atb("POLIMIXINA_B", "Polimixina B", "Polimixina", new String[] {"POLIMIXIN"}, RESERVA);
        atb("NITROFURANTOINA", "Nitrofurantoína", "Nitrofurano", new String[] {"NITROFURANT"});
        atb("FOSFOMICINA", "Fosfomicina", "Fosfonato", new String[] {"FOSFOMICIN"});
        atb("FLUCONAZOL", "Fluconazol", "Antifúngico azólico", new String[] {"FLUCONAZOL"}, ANTIFUNGICO, VO_ALTA);
        atb("VORICONAZOL", "Voriconazol", "Antifúngico azólico", new String[] {"VORICONAZOL"}, ANTIFUNGICO, VO_ALTA);
        atb("ANFOTERICINA_B", "Anfotericina B", "Antifúngico poliênico", new String[] {"ANFOTERICIN"}, ANTIFUNGICO);
        atb("CASPOFUNGINA", "Caspofungina", "Equinocandina", new String[] {"CASPOFUNGIN"}, ANTIFUNGICO);
        atb("MICAFUNGINA", "Micafungina", "Equinocandina", new String[] {"MICAFUNGIN"}, ANTIFUNGICO);
        atb("ANIDULAFUNGINA", "Anidulafungina", "Equinocandina", new String[] {"ANIDULAFUNGIN"}, ANTIFUNGICO);

        TIPOS.put(MANTER, "Revisado: manter o esquema");
        TIPOS.put("SUSPENDER", "Suspender");
        TIPOS.put("DESCALONAR", "Descalonar (reduzir espectro)");
        TIPOS.put("ESCALONAR", "Escalonar (ampliar espectro)");
        TIPOS.put("TROCAR_VO", "Trocar para via oral");
        TIPOS.put("AJUSTAR_DOSE", "Ajustar dose (função renal, peso, nível sérico)");
        TIPOS.put("DEFINIR_DURACAO", "Definir data de término");
        TIPOS.put("COLHER_CULTURA", "Colher culturas");
        TIPOS.put("TROCAR_ESQUEMA", "Trocar o esquema");

        DESFECHOS.put(PENDENTE, "Aguardando a equipe");
        DESFECHOS.put("ACEITA", "Aceita");
        DESFECHOS.put("NAO_ACEITA", "Não aceita");
        DESFECHOS.put(NAO_SE_APLICA, "Sem mudança");

        ALERTAS.put("TIME_OUT", "Time-out de 48–72 h");
        ALERTAS.put("DURACAO", "Mais de 7 dias");
        ALERTAS.put("IV_VO", "Candidato a via oral");
        ALERTAS.put("RESERVA_SEM_CULTURA", "Reserva sem cultura");
        ALERTAS.put("REDUNDANCIA", "Associação redundante");
    }

    private CcihStewardshipRules() {
    }

    private static void atb(String codigo, String nome, String classe, String[] termos, String... marcas) {
        Atb a = new Atb(codigo, nome, classe, Set.of(marcas));
        CATALOGO.add(a);
        POR_CODIGO.put(codigo, a);
        TERMOS.put(codigo, termos);
    }

    public static Atb porCodigo(String codigo) {
        return POR_CODIGO.get(codigo);
    }

    /** Antimicrobiano pelo nome do medicamento (texto livre ou generico), ou null. */
    public static Atb identificar(String texto) {
        String n = CcihRules.normalizar(texto);
        if (n.isEmpty()) return null;
        if (n.matches(".*POLIMIXINA E\\b.*")) return POR_CODIGO.get("POLIMIXINA_E");
        for (Atb a : CATALOGO) {
            boolean todos = true;
            for (String t : TERMOS.get(a.codigo())) {
                if (!n.contains(t)) {
                    todos = false;
                    break;
                }
            }
            if (todos) return a;
        }
        return null;
    }

    /** Via parenteral pelo campo via (ou pelo texto da prescricao). Sem informacao: parenteral (internacao). */
    public static boolean parenteral(String via) {
        String v = " " + CcihRules.normalizar(via).replaceAll("[^A-Z]", " ") + " ";
        if (v.isBlank()) return true;
        if (v.contains(" VO ") || v.contains(" ORAL") || v.contains(" SNE ") || v.contains(" SNG ") || v.contains(" GTT ")
                || v.contains("SONDA")) {
            return v.contains(" EV ") || v.contains(" IV ") || v.contains("ENDOVEN") || v.contains("INTRAVEN");
        }
        return true;
    }

    /** Dia de terapia (D1 = dia do inicio). */
    public static int diaTerapia(LocalDateTime inicio, LocalDateTime agora) {
        return (int) ChronoUnit.DAYS.between(inicio.toLocalDate(), agora.toLocalDate()) + 1;
    }

    /** Curso em uso de um antimicrobiano no BAM; ultimaRevisao = ultimo parecer da CCIH para ele (ou null). */
    public record Curso(String codigo, LocalDateTime inicio, boolean parenteral, LocalDateTime ultimaRevisao) {
    }

    /**
     * Alertas de um curso em uso. temCultura = cultura pedida desde 48 h antes do inicio.
     * Cada alerta silencia quando a CCIH registra parecer depois do ponto em que ele passou a valer.
     */
    public static List<String> alertas(Curso c, LocalDateTime agora, boolean temCultura) {
        List<String> r = new ArrayList<>();
        Atb a = porCodigo(c.codigo());
        if (a == null || c.inicio() == null) return r;
        long horas = Duration.between(c.inicio(), agora).toHours();
        LocalDateTime rev = c.ultimaRevisao();
        if (horas >= HORAS_TIME_OUT && !revisadoDepois(rev, c.inicio().plusHours(24))) r.add("TIME_OUT");
        if (diaTerapia(c.inicio(), agora) > DIAS_DURACAO && !revisadoDepois(rev, c.inicio().plusDays(DIAS_DURACAO))) {
            r.add("DURACAO");
        }
        if (c.parenteral() && a.tem(VO_ALTA) && horas >= HORAS_IV_VO && !revisadoDepois(rev, c.inicio().plusHours(HORAS_IV_VO))) {
            r.add("IV_VO");
        }
        if (a.tem(RESERVA) && !temCultura && horas >= HORAS_RESERVA_SEM_CULTURA) r.add("RESERVA_SEM_CULTURA");
        return r;
    }

    private static boolean revisadoDepois(LocalDateTime revisao, LocalDateTime marco) {
        return revisao != null && !revisao.isBefore(marco);
    }

    /** Sobreposicoes que costumam ser redundantes entre os antimicrobianos em uso juntos. */
    public static List<String> redundancias(List<String> codigos) {
        List<String> r = new ArrayList<>();
        conta(codigos, ANAEROBIO, "Dupla cobertura anaeróbia", r);
        conta(codigos, BETALACTAMICO, "Dois betalactâmicos", r);
        conta(codigos, MRSA, "Dupla cobertura para MRSA", r);
        conta(codigos, ANTIFUNGICO, "Dois antifúngicos", r);
        return r;
    }

    private static void conta(List<String> codigos, String marca, String rotulo, List<String> r) {
        List<String> nomes = codigos.stream().distinct().map(POR_CODIGO::get)
                .filter(a -> a != null && a.tem(marca)).map(Atb::nome).toList();
        if (nomes.size() >= 2) r.add(rotulo + ": " + String.join(" + ", nomes));
    }

    /** DOT por 1.000 pacientes-dia (null sem paciente-dia). */
    public static Double dotPorMil(long dot, long pacientesDia) {
        if (pacientesDia <= 0) return null;
        return Math.round(dot * 10000.0 / pacientesDia) / 10.0;
    }

    /** Taxa de aceitacao (%) entre as recomendacoes com desfecho (aceita + nao aceita). */
    public static Double aceitacao(long aceitas, long naoAceitas) {
        long total = aceitas + naoAceitas;
        if (total == 0) return null;
        return Math.round(aceitas * 1000.0 / total) / 10.0;
    }
}
