package br.com.iv.hospital;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Regras da hemodialise (RDC 11/2014) e adequacao (Daugirdas de segunda geracao). */
public final class DialiseRules {

    private DialiseRules() {
    }

    /** Kt/V = -ln(R - 0,008 t) + (4 - 3,5 R) x UF / P; t em horas, UF em litros, P = peso pos em kg. */
    public static Double ktv(double ureiaPre, double ureiaPos, double horas, double pesoPre, double pesoPos) {
        if (ureiaPre <= 0 || ureiaPos <= 0 || horas <= 0 || pesoPos <= 0 || ureiaPos >= ureiaPre) return null;
        double r = ureiaPos / ureiaPre;
        double base = r - 0.008 * horas;
        if (base <= 0) return null;
        return -Math.log(base) + (4 - 3.5 * r) * Math.max(0, pesoPre - pesoPos) / pesoPos;
    }

    public static Double urr(double ureiaPre, double ureiaPos) {
        return ureiaPre <= 0 || ureiaPos >= ureiaPre ? null : (1 - ureiaPos / ureiaPre) * 100;
    }

    public static List<String> alertasInicio(String hbsag, String hcv, String hiv, LocalDate sorologia, int uso,
            Integer volumeInicial, Integer volumeAtual, Boolean residualOk, int minutos, Integer uf, double pesoPre, LocalDate hoje) {
        List<String> a = new ArrayList<>();
        if (uso > 1) {
            if ("POSITIVO".equals(hbsag) || "POSITIVO".equals(hcv) || "POSITIVO".equals(hiv)) {
                a.add("Sorologia positiva: o dialisador não pode ser reutilizado.");
            }
            if ("DESCONHECIDO".equals(hbsag) || "DESCONHECIDO".equals(hcv) || "DESCONHECIDO".equals(hiv)) {
                a.add("Sorologia desconhecida: o dialisador não pode ser reutilizado.");
            }
            if (uso > 20) a.add("Uso nº " + uso + ": o limite é de 20 usos por dialisador.");
            if (volumeInicial == null || volumeAtual == null) {
                a.add("Sem a medida do volume interno das fibras, obrigatória no reuso.");
            } else if (volumeAtual < volumeInicial * 0.8) {
                a.add("Volume das fibras caiu mais de 20%: descarte o dialisador.");
            }
            if (!Boolean.TRUE.equals(residualOk)) a.add("Teste de resíduo do esterilizante não confirmado.");
        }
        if ("POSITIVO".equals(hbsag)) a.add("HBsAg positivo: use máquina e sala exclusivas.");
        if ("DESCONHECIDO".equals(hbsag)) a.add("Hepatite B desconhecida: profissional exclusivo durante toda a sessão.");
        if (sorologia != null && sorologia.isBefore(hoje.minusMonths(6))) a.add("Sorologia com mais de 6 meses.");
        if (uf != null && uf / pesoPre / (minutos / 60.0) > 13) a.add("Ultrafiltração acima de 13 ml/kg/h: risco de hipotensão.");
        return a;
    }

    public static List<String> alertasMonitor(Integer pasInicial, Integer pas) {
        List<String> a = new ArrayList<>();
        if (pas != null && (pas < 90 || (pasInicial != null && pasInicial - pas >= 20))) a.add("Hipotensão intradialítica: reduza a ultrafiltração e avalie o paciente.");
        return a;
    }

    /** O que esta fora do padrao na agua ou no dialisato. */
    public static List<String> agua(BigDecimal cloro, BigDecimal condutividade, Integer bacterias, BigDecimal endotoxina, Boolean coliformes, boolean dialisato) {
        List<String> a = new ArrayList<>();
        if (cloro != null && cloro.compareTo(new BigDecimal("0.1")) > 0) a.add("Cloro total acima de 0,1 mg/l.");
        if (condutividade != null && condutividade.compareTo(BigDecimal.TEN) > 0) a.add("Condutividade acima de 10 µS/cm.");
        int maximo = dialisato ? 200 : 100;
        if (bacterias != null && bacterias > maximo) a.add("Bactérias acima de " + maximo + " UFC/ml.");
        else if (bacterias != null && bacterias >= 50) a.add("Bactérias no nível de ação (50 UFC/ml): corrija antes de passar do limite.");
        if (!dialisato && endotoxina != null && endotoxina.compareTo(new BigDecimal("0.25")) > 0) a.add("Endotoxina acima de 0,25 EU/ml.");
        if (Boolean.TRUE.equals(coliformes)) a.add("Presença de coliformes.");
        return a;
    }
}
