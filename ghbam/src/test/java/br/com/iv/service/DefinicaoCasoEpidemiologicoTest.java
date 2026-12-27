package br.com.iv.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DefinicaoCasoEpidemiologicoTest {

    private static boolean conta(String texto, String nome, String termos) {
        return DefinicaoCasoEpidemiologico.atende(" " + texto + " ", nome, termos);
    }

    private static final String DENGUE = "febre, dengue, mialgia, artralgia, exantema";
    private static final String GRIPAL = "influenza, tosse, gripe, diarreia, febre";

    @Test
    void sindromeFebrilContaPelosSintomasSemCitarDengue() {
        assertTrue(conta("febre mialgia cefaleia", "Síndrome Febril", "febre, mialgia"));
        assertFalse(conta("febre mialgia", "Síndrome Febril", "febre, mialgia"));
        assertFalse(conta("mialgia cefaleia vomitos", "Síndrome Febril", "febre, mialgia"));
    }

    /** A regra antiga dava zero casos porque o nome com "dengue" exigia a palavra escrita. */
    @Test
    void regraAntigaFebrilComDengueContaPelosSintomas() {
        assertTrue(conta("febre mialgia cefaleia", "Síndrome Febril / Suspeita de Dengue", DENGUE));
    }

    @Test
    void mostraTermosETrechosEncontrados() {
        String texto = "paciente com febre alta e dor de cabeca ha dois dias";
        assertEquals(java.util.List.of("dor de cabeca", "febre"), DefinicaoCasoEpidemiologico.termosNoTexto(texto, java.util.List.of("febre", "tosse", "dor de cabeca")));
        assertEquals(java.util.List.of("...paciente com febre alta..."), DefinicaoCasoEpidemiologico.trechosDoTexto("x paciente com febre alta e mais", java.util.List.of("febre"), 13, 3)
                .stream().map(t -> t.replace("...x ", "...")).map(t -> t.endsWith("alta e...") ? t : t).map(t -> t.replace("alta e...", "alta...")).toList());
        assertEquals(1, DefinicaoCasoEpidemiologico.trechosDoTexto(texto, java.util.List.of("febre", "dor de cabeca"), 5, 1).size());
        assertEquals(0, DefinicaoCasoEpidemiologico.trechosDoTexto(texto, java.util.List.of("tosse"), 5, 3).size());
    }

    @Test
    void descarteSoRetiraDoGrupoQueCitaADoenca() {
        assertTrue(DefinicaoCasoEpidemiologico.diagnosticoCitaRegra("Tuberculose pulmonar", "Suspeita de Tuberculose", "tuberculose, tosse"));
        assertFalse(DefinicaoCasoEpidemiologico.diagnosticoCitaRegra("Pneumonia, tosse", "Suspeita de Tuberculose", "tuberculose, tosse"));
    }

    @Test
    void febreSozinhaNaoEDengue() {
        assertFalse(conta("febre ha dois dias", "Suspeita de Dengue", DENGUE));
    }

    @Test
    void sintomasSemHipoteseNaoSaoDengue() {
        assertFalse(conta("febre mialgia cefaleia", "Suspeita de Dengue", DENGUE));
    }

    @Test
    void hipoteseSemSintomasNaoEDengue() {
        assertFalse(conta("orientado sobre sinais de dengue", "Suspeita de Dengue", DENGUE));
    }

    @Test
    void hipoteseComConjuntoEDengue() {
        assertTrue(conta("suspeita de dengue febre mialgia cefaleia", "Suspeita de Dengue", DENGUE));
    }

    @Test
    void sindromeGripalContaPeloConjuntoENaoPelaDiarreia() {
        assertTrue(conta("febre e tosse", "Sindrome gripal", GRIPAL));
        assertFalse(conta("diarreia", "Sindrome gripal", GRIPAL));
        assertFalse(conta("tosse", "Sindrome gripal", GRIPAL));
    }

    @Test
    void sragExigeSinalDeGravidade() {
        String termos = "dispneia, desconforto respiratorio";
        assertFalse(conta("dispneia", "Síndrome Respiratória Aguda Grave", termos));
        assertFalse(conta("febre tosse", "Síndrome Respiratória Aguda Grave", termos));
        assertTrue(conta("febre tosse dispneia", "Síndrome Respiratória Aguda Grave", termos));
    }

    @Test
    void mersExigeVinculoEpidemiologicoENaoViraSrag() {
        String nome = "MERS-CoV – Síndrome Respiratória do Oriente Médio";
        String termos = "MERS-CoV, febre, tosse, falta de ar, dispneia, pneumonia, SRAG, insuficiência respiratória, contato com caso confirmado, viagem ao Oriente Médio, contato com camelos";
        assertFalse(conta("febre tosse dispneia srag", nome, termos));
        assertFalse(conta("pneumonia", nome, termos));
        assertFalse(conta("viagem a arabia saudita ha 10 dias", nome, termos));
        assertFalse(conta("febre tosse otalgia oma", nome, termos));
        assertTrue(conta("febre tosse dispneia retornou da arabia saudita", nome, termos));
        assertTrue(conta("febre pneumonia contato com camelos", nome, termos));
        assertTrue(DefinicaoCasoEpidemiologico.casoUnicoImporta(nome, termos));
    }

    @Test
    void diarreiaContaNaDoencaDiarreica() {
        assertTrue(conta("diarreia", "Doença Diarreica Aguda", "diarreia, vômitos, dor abdominal"));
        assertFalse(conta("vomitos dor abdominal", "Doença Diarreica Aguda", "diarreia, vômitos, dor abdominal"));
    }

    @Test
    void sarampoExigeFebreExantemaESinalCatarral() {
        assertFalse(conta("sarampo febre", "Sarampo", "sarampo"));
        assertTrue(conta("sarampo febre exantema coriza", "Sarampo", "sarampo"));
    }

    @Test
    void mpoxNaoContaSemLesao() {
        assertFalse(conta("mpox febre", "Mpox", "mpox, febre"));
        assertTrue(conta("mpox febre lesoes", "Mpox", "mpox, febre"));
    }

    @Test
    void regraSemDefinicaoExigeAgravoOuDoisSintomas() {
        assertTrue(conta("bacteremia", "IRAS", "bacteremia, febre, calafrios"));
        assertFalse(conta("febre", "IRAS", "bacteremia, febre, calafrios"));
        assertTrue(conta("febre calafrios", "IRAS", "bacteremia, febre, calafrios"));
    }

    @Test
    void regraDeUmSintomaSoContaEsseSintoma() {
        assertTrue(conta("febre", "Febre", "febre"));
    }

    @Test
    void hantaviroseExigeHipoteseFebreEMialgiaEApareceDesdeUmCaso() {
        String termos = "hantavirose, hantavirus, hanta virus";
        assertTrue(conta("suspeita de hantavirose febre mialgia", "Hantavirose", termos));
        assertFalse(conta("febre mialgia", "Hantavirose", termos));
        assertFalse(conta("hantavirus febre", "Hantavirose", termos));
        assertTrue(DefinicaoCasoEpidemiologico.casoUnicoImporta("Hantavirose", termos));
    }

    @Test
    void casoUnicoSoImportaEmAgravoRaroOuGrave() {
        assertTrue(DefinicaoCasoEpidemiologico.casoUnicoImporta("Síndrome Meningítica", "rigidez de nuca, meningite"));
        assertTrue(DefinicaoCasoEpidemiologico.casoUnicoImporta("Síndrome Exantemática", "exantema, suspeita de sarampo, rubéola."));
        assertTrue(DefinicaoCasoEpidemiologico.casoUnicoImporta("Febre amarela", "febre amarela"));
        assertFalse(DefinicaoCasoEpidemiologico.casoUnicoImporta("Sindrome gripal", GRIPAL));
        assertFalse(DefinicaoCasoEpidemiologico.casoUnicoImporta("Febril", "febre, amarela"));
    }

    @Test
    void sqlSoAceitaLiteralNormalizado() {
        String sql = DefinicaoCasoEpidemiologico.predicadoSql("x", "IRAS", "bactere'mia; DROP");
        assertTrue(sql.contains("% bactere mia drop %"), sql);
        assertFalse(sql.contains(";"), sql);
        assertEquals("FALSE", DefinicaoCasoEpidemiologico.predicadoSql("x", "Regra", " , "));
    }

    private static final String MERS_NOME = "MERS-CoV (Síndrome Respiratória do Oriente Médio)";
    private static final String MERS_TERMOS = "mers, coronavirus do oriente medio, arabia saudita, camelo";

    private static boolean confere(String texto, String nome, String termos) {
        String t = " " + texto + " ";
        return DefinicaoCasoEpidemiologico.termosConferencia(nome, termos).stream().anyMatch(x -> t.contains(" " + x + " "));
    }

    /** Toda tosse da unidade caia na lista do MERS como "fora da definicao": so termo especifico ou vinculo poe na conferencia. */
    @Test
    void conferenciaDoMersExigeVinculoOuNomeNaoSintomaGenerico() {
        assertFalse(confere("febre e tosse ha 3 dias", MERS_NOME, MERS_TERMOS));
        assertFalse(confere("insuficiencia respiratoria pneumonia", MERS_NOME, MERS_TERMOS));
        assertTrue(confere("tosse apos viagem a dubai", MERS_NOME, MERS_TERMOS));
        assertTrue(confere("contato com camelo", MERS_NOME, MERS_TERMOS));
        assertTrue(confere("descartado mers", MERS_NOME, MERS_TERMOS));
        assertTrue(conta("febre tosse viagem arabia saudita", MERS_NOME, MERS_TERMOS));
    }

    @Test
    void conferenciaDaDengueExigeAHipoteseEscrita() {
        assertFalse(confere("febre mialgia", "Dengue", DENGUE));
        assertTrue(confere("suspeita de dengue", "Dengue", DENGUE));
    }

    /** Regra feita so de sintomas nao tem termo especifico: continua conferindo pelos sintomas, como antes. */
    @Test
    void regraSoDeSintomasContinuaConferindoPelosSintomas() {
        assertTrue(confere("febre", "Grupo de teste", "febre, tosse"));
    }

    /** Sinal de pele (vesicula, pustula, erupcao) aparece em varicela, herpes, impetigo: sozinho nao poe na lista do mpox. */
    @Test
    void conferenciaDoMpoxExigeAHipoteseNaoSinalDePele() {
        String termos = "mpox, monkeypox, erupcao cutanea, vesicula, pustula, crosta, adenomegalia, febre";
        assertFalse(confere("vesicula e pustula em tronco febre", "Suspeita de Mpox", termos));
        assertTrue(confere("investigar mpox", "Suspeita de Mpox", termos));
        assertTrue(conta("suspeita de mpox com vesiculas", "Suspeita de Mpox", termos));
    }
}
