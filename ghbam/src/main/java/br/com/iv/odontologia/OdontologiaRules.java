package br.com.iv.odontologia;

import java.util.Set;

public final class OdontologiaRules {
    private static final Set<String> FACES = Set.of(
            "DENTE_INTEIRO", "VESTIBULAR", "LINGUAL", "PALATINA",
            "MESIAL", "DISTAL", "OCLUSAL", "INCISAL", "RAIZ");
    private static final Set<String> CONDICOES = Set.of(
            "HIGIDO", "CARIE", "RESTAURACAO", "AUSENTE", "EXTRACAO_INDICADA",
            "FRATURA", "COROA", "IMPLANTE", "ENDODONTIA", "MOBILIDADE", "CALCULO", "OUTRO",
            "MANCHA_BRANCA", "SELANTE", "RESTAURACAO_CARIADA", "RESTO_RADICULAR", "INCLUSO", "PROTESE");

    public static final String CANCELADO = "CANCELADO";
    private static final int MOTIVO_MINIMO = 10;
    // Competencia que ja saiu da mao do operador: tirar producao dela muda total ja fechado.
    private static final Set<String> COMPETENCIAS_ENCERRADAS = Set.of(
            "FECHADA", "EXPORTADA", "TRANSMITIDA", "RETORNO_RECEBIDO");

    private OdontologiaRules() {
    }

    /** So a ficha em aberto pode ser cancelada, por quem a abriu ou pela administracao, com motivo. */
    public static void exigirCancelavel(String status, String matriculaAutor, String matriculaUsuario,
            boolean administrador, String motivo) {
        if (CANCELADO.equalsIgnoreCase(status)) {
            throw new IllegalStateException("Esta ficha odontologica ja esta cancelada.");
        }
        if (!"RASCUNHO".equalsIgnoreCase(status)) {
            throw new IllegalStateException("Ficha finalizada nao pode ser cancelada; registre um adendo.");
        }
        boolean autor = matriculaAutor != null && matriculaUsuario != null && !matriculaAutor.isBlank()
                && matriculaAutor.trim().equalsIgnoreCase(matriculaUsuario.trim());
        if (!autor && !administrador) {
            throw new IllegalStateException("Somente quem abriu a ficha ou a administracao pode cancela-la.");
        }
        if (motivo == null || motivo.trim().length() < MOTIVO_MINIMO) {
            throw new IllegalArgumentException("Informe o motivo do cancelamento (pelo menos "
                    + MOTIVO_MINIMO + " caracteres).");
        }
    }

    public static boolean estornoPermitido(Boolean exportado, Boolean faturado, String numeroRemessa,
            String statusCompetencia) {
        return !Boolean.TRUE.equals(exportado) && !Boolean.TRUE.equals(faturado)
                && (numeroRemessa == null || numeroRemessa.isBlank())
                && (statusCompetencia == null || !COMPETENCIAS_ENCERRADAS.contains(statusCompetencia));
    }

    public static boolean numeroFdiValido(int numero) {
        int quadrante = numero / 10;
        int posicao = numero % 10;
        return ((quadrante >= 1 && quadrante <= 4) && posicao >= 1 && posicao <= 8)
                || ((quadrante >= 5 && quadrante <= 8) && posicao >= 1 && posicao <= 5);
    }

    public static String numeroProntuario(int anoCriacao, int sequencial) {
        if (anoCriacao < 2000 || sequencial <= 0) {
            throw new IllegalArgumentException("Ano e sequencial do prontuario odontologico sao obrigatorios.");
        }
        return String.format("%04d-%06d", anoCriacao, sequencial);
    }

    public static boolean faceValida(String face) {
        return face != null && FACES.contains(face.toUpperCase());
    }

    public static boolean condicaoValida(String condicao) {
        return condicao != null && CONDICOES.contains(condicao.toUpperCase());
    }

    public static void exigirEditavel(String status) {
        if (CANCELADO.equalsIgnoreCase(status)) {
            throw new IllegalStateException("Ficha odontologica cancelada nao pode ser alterada.");
        }
        if (!"RASCUNHO".equalsIgnoreCase(status)) {
            throw new IllegalStateException("Atendimento odontologico assinado nao pode ser alterado; registre um adendo.");
        }
    }
}
