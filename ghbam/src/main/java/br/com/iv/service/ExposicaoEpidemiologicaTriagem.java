package br.com.iv.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Exposicao epidemiologica perguntada na triagem (viagem nos ultimos 14 dias, contato com caso, animal/enchente).
 * Sem acesso a banco, para poder ser testada.
 *
 * O texto de busca alimenta as regras da vigilancia. A doenca do contato fica fora dele: nas definicoes de caso,
 * o nome da doenca escrito conta como hipotese registrada, e "contato com caso de dengue" nao e hipotese de dengue.
 * Ela vai para a segunda leitura da IA, que entende o contexto.
 */
public final class ExposicaoEpidemiologicaTriagem {

    private ExposicaoEpidemiologicaTriagem() {}

    public static final String NAO_PERGUNTADO = "NAO_PERGUNTADO";
    public static final Set<String> RESPOSTAS = Set.of("SIM", "NAO", NAO_PERGUNTADO);
    static final int LIMITE_TEXTO = 200;

    public record Exposicao(String viagem, String viagemLocal, String contatoCaso, String contatoCasoDoenca,
                            String exposicaoAnimal, String exposicaoAnimalQual) {
        public boolean nadaPerguntado() {
            return NAO_PERGUNTADO.equals(viagem) && NAO_PERGUNTADO.equals(contatoCaso) && NAO_PERGUNTADO.equals(exposicaoAnimal);
        }
    }

    /** Le e normaliza o corpo da requisicao. Resposta desconhecida vira "nao perguntado"; detalhe so vale com SIM. */
    public static Exposicao ler(Map<String, Object> dto) {
        String viagem = resposta(dto, "viagem");
        String contato = resposta(dto, "contatoCaso");
        String animal = resposta(dto, "exposicaoAnimal");
        return new Exposicao(viagem, detalhe(dto, "viagemLocal", viagem), contato, detalhe(dto, "contatoCasoDoenca", contato),
                animal, detalhe(dto, "exposicaoAnimalQual", animal));
    }

    /** Mensagem de erro, ou null quando valido. */
    public static String validar(Exposicao e) {
        if (e.nadaPerguntado()) return "Nenhuma pergunta de exposição foi respondida.";
        if ("SIM".equals(e.viagem()) && e.viagemLocal().isBlank()) return "Informe para onde foi a viagem.";
        if ("SIM".equals(e.exposicaoAnimal()) && e.exposicaoAnimalQual().isBlank()) return "Informe qual animal ou exposição.";
        return null;
    }

    /** Frases lidas pelas regras: so o que foi respondido SIM, sem a doenca do contato. */
    public static String textoBusca(Exposicao e) {
        List<String> partes = new ArrayList<>();
        if ("SIM".equals(e.viagem())) partes.add("viagem nos ultimos 14 dias para " + e.viagemLocal());
        if ("SIM".equals(e.contatoCaso())) partes.add("contato com pessoa com sintomas semelhantes");
        if ("SIM".equals(e.exposicaoAnimal())) partes.add("exposicao a " + e.exposicaoAnimalQual());
        return String.join(". ", partes);
    }

    /** Texto completo para a segunda leitura da IA, inclusive respostas NAO (negacao tambem e informacao). */
    public static String textoLeitura(String viagem, String local, String contato, String doenca, String animal, String qual) {
        List<String> partes = new ArrayList<>();
        if ("SIM".equals(viagem)) partes.add("viagem nos últimos 14 dias: sim, " + seguro(local));
        if ("NAO".equals(viagem)) partes.add("viagem nos últimos 14 dias: não");
        if ("SIM".equals(contato)) partes.add("contato com pessoa doente ou caso: sim" + (seguro(doenca).isBlank() ? "" : ", " + seguro(doenca)));
        if ("NAO".equals(contato)) partes.add("contato com pessoa doente ou caso: não");
        if ("SIM".equals(animal)) partes.add("contato com animal/enchente: sim, " + seguro(qual));
        if ("NAO".equals(animal)) partes.add("contato com animal/enchente: não");
        return String.join(" | ", partes);
    }

    private static String resposta(Map<String, Object> dto, String campo) {
        String valor = dto == null || dto.get(campo) == null ? "" : String.valueOf(dto.get(campo)).trim().toUpperCase(Locale.ROOT);
        return RESPOSTAS.contains(valor) ? valor : NAO_PERGUNTADO;
    }

    private static String detalhe(Map<String, Object> dto, String campo, String resposta) {
        if (!"SIM".equals(resposta) || dto == null || dto.get(campo) == null) return "";
        String valor = String.valueOf(dto.get(campo)).replaceAll("<[^>]*>", " ").replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").trim();
        return valor.length() > LIMITE_TEXTO ? valor.substring(0, LIMITE_TEXTO) : valor;
    }

    private static String seguro(String valor) {
        return valor == null ? "" : valor.trim();
    }
}
