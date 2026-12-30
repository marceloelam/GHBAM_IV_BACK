package br.com.iv.pacienteunificacao;

import java.text.Normalizer;
import java.util.List;

/**
 * Quando a recepcao pode juntar dois cadastros. Unir duas pessoas diferentes mistura
 * prontuarios, entao: CERTEZA o sistema junta sozinho, PERGUNTAR depende de o atendente
 * confirmar com a pessoa presente, e NAO_JUNTAR so pela Correcao de BAM.
 */
final class DuplicidadeRecepcaoRules {

    enum Decisao { CERTEZA, PERGUNTAR, NAO_JUNTAR }

    /** ocupado = internado ou com BAM de hoje/ontem: outra tela pode estar gravando neste cadastro. */
    record Cadastro(int id, String nome, String cpf, String prontuario, String ultimoBam, boolean obito, boolean ocupado) {
    }

    private DuplicidadeRecepcaoRules() {
    }

    /** motivos: semelhancas calculadas em PacienteUnificacaoService.candidatos. */
    static Decisao decidir(Cadastro a, Cadastro b, List<String> motivos) {
        if (a.obito() || b.obito() || (a.ocupado() && b.ocupado())) return Decisao.NAO_JUNTAR;
        // Dois prontuarios fisicos: alguem precisa juntar as pastas.
        if (temProntuario(a) && temProntuario(b) && !a.prontuario().trim().equals(b.prontuario().trim())) {
            return Decisao.NAO_JUNTAR;
        }
        String cpfA = cpf(a);
        String cpfB = cpf(b);
        if (!cpfA.isEmpty() && !cpfB.isEmpty() && !cpfA.equals(cpfB)) return Decisao.NAO_JUNTAR;
        if (!motivos.contains("mesmo nascimento")) return Decisao.NAO_JUNTAR;

        boolean documento = motivos.contains("mesmo CPF") || motivos.contains("mesmo CNS");
        boolean nomeEMae = motivos.contains("mesmo nome") && motivos.contains("mesma mãe");
        if (documento && nomeEMae) return Decisao.CERTEZA;
        // Gemeos cadastrados com o CPF da mae tem primeiro nome diferente.
        if (nomeEMae || (documento && primeiroNome(a.nome()).equals(primeiroNome(b.nome())))) return Decisao.PERGUNTAR;
        return Decisao.NAO_JUNTAR;
    }

    /** Fica o cadastro em uso; depois o de BAM mais recente, o que tem prontuario e o mais antigo. */
    static Cadastro qualFica(Cadastro a, Cadastro b) {
        if (a.ocupado() != b.ocupado()) return a.ocupado() ? a : b;
        int data = texto(a.ultimoBam()).compareTo(texto(b.ultimoBam()));
        if (data != 0) return data > 0 ? a : b;
        if (temProntuario(a) != temProntuario(b)) return temProntuario(a) ? a : b;
        return a.id() < b.id() ? a : b;
    }

    /** Os dois ja como um so, para comparar com o proximo repetido: id de quem fica e o que cada um tinha. */
    static Cadastro combinar(Cadastro a, Cadastro b) {
        Cadastro fica = qualFica(a, b);
        Cadastro sai = fica == a ? b : a;
        return new Cadastro(fica.id(), fica.nome(),
                documentoInformado(fica.cpf(), 11) ? fica.cpf() : sai.cpf(),
                temProntuario(fica) ? fica.prontuario() : sai.prontuario(),
                texto(a.ultimoBam()).compareTo(texto(b.ultimoBam())) >= 0 ? a.ultimoBam() : b.ultimoBam(),
                a.obito() || b.obito(), a.ocupado() || b.ocupado());
    }

    /** Sem CPF a recepcao grava 000.000.000-00: documento incompleto ou de digito repetido nao foi informado. */
    static boolean documentoInformado(Object valor, int tamanho) {
        String d = valor == null ? "" : String.valueOf(valor).replaceAll("\\D", "");
        return d.length() == tamanho && d.chars().distinct().count() > 1;
    }

    private static boolean temProntuario(Cadastro c) {
        String p = texto(c.prontuario()).trim();
        return !p.isEmpty() && !p.matches("[0-]+");
    }

    private static String cpf(Cadastro c) {
        return documentoInformado(c.cpf(), 11) ? c.cpf().replaceAll("\\D", "") : "";
    }

    private static String primeiroNome(String nome) {
        String s = Normalizer.normalize(texto(nome), Normalizer.Form.NFD).replaceAll("\\p{M}", "").trim().toUpperCase();
        return s.split("\\s+")[0];
    }

    private static String texto(String v) {
        return v == null ? "" : v;
    }
}
