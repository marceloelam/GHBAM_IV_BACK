package br.com.iv.pacienteunificacao;

import static br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.decidir;
import static br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.qualFica;
import static org.junit.jupiter.api.Assertions.assertEquals;

import br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.Cadastro;
import br.com.iv.pacienteunificacao.DuplicidadeRecepcaoRules.Decisao;
import br.com.iv.security.RoutePermissionCatalog;
import java.util.List;
import org.junit.jupiter.api.Test;

class DuplicidadeRecepcaoRulesTest {

    private static final List<String> TUDO = List.of("mesmo CPF", "mesmo nome", "mesma mãe", "mesmo nascimento");

    private static Cadastro cad(int id, String nome, String cpf, String prontuario, String bam, boolean obito, boolean ocupado) {
        return new Cadastro(id, nome, cpf, prontuario, bam, obito, ocupado);
    }

    private static Cadastro simples(int id, String nome) {
        return cad(id, nome, "", "0", "2026-01-10", false, false);
    }

    @Test
    void tudoIgualJuntaSozinho() {
        assertEquals(Decisao.CERTEZA, decidir(simples(1, "ANA LIMA"), simples(2, "ANA LIMA"), TUDO));
    }

    @Test
    void semDocumentoOuNomeComErroPergunta() {
        assertEquals(Decisao.PERGUNTAR, decidir(simples(1, "ANA LIMA"), simples(2, "ANA LIMA"),
                List.of("mesmo nome", "mesma mãe", "mesmo nascimento")));
        assertEquals(Decisao.PERGUNTAR, decidir(simples(1, "José Silva"), simples(2, "JOSE DA SILVA"),
                List.of("mesmo CPF", "mesma mãe", "mesmo nascimento")));
    }

    @Test
    void gemeosEFilhoComCpfDaMaeNaoJuntam() {
        assertEquals(Decisao.NAO_JUNTAR, decidir(simples(1, "PEDRO LIMA"), simples(2, "PAULO LIMA"),
                List.of("mesmo CPF", "mesma mãe", "mesmo nascimento")));
        assertEquals(Decisao.NAO_JUNTAR, decidir(simples(1, "ANA LIMA"), simples(2, "ANA LIMA"),
                List.of("mesmo CPF", "mesmo nome")));
    }

    @Test
    void cpfDiferenteObitoProntuarioDuploOuAmbosEmUsoNaoJuntam() {
        Cadastro a = cad(1, "ANA LIMA", "529.982.247-25", "100", "2026-01-10", false, true);
        assertEquals(Decisao.NAO_JUNTAR, decidir(a, cad(2, "ANA LIMA", "11144477735", "0", null, false, false),
                List.of("mesmo CNS", "mesmo nome", "mesma mãe", "mesmo nascimento")));
        assertEquals(Decisao.NAO_JUNTAR, decidir(a, cad(2, "ANA LIMA", "", "0", null, true, false), TUDO));
        assertEquals(Decisao.NAO_JUNTAR, decidir(a, cad(2, "ANA LIMA", "", "200", null, false, false), TUDO));
        assertEquals(Decisao.NAO_JUNTAR, decidir(a, cad(2, "ANA LIMA", "", "0", null, false, true), TUDO));
        // CPF zerado e "nao informado", nao e CPF diferente.
        assertEquals(Decisao.CERTEZA, decidir(a, cad(2, "ANA LIMA", "000.000.000-00", "0", null, false, false),
                List.of("mesmo CNS", "mesmo nome", "mesma mãe", "mesmo nascimento")));
    }

    @Test
    void ficaOCadastroEmUsoDepoisOMaisRecente() {
        Cadastro internado = cad(1, "A", "", "0", "2025-01-01", false, true);
        Cadastro recente = cad(2, "A", "", "0", "2026-05-01", false, false);
        Cadastro semBam = cad(3, "A", "", "55", null, false, false);
        assertEquals(1, qualFica(recente, internado).id());
        assertEquals(2, qualFica(semBam, recente).id());
        assertEquals(3, qualFica(cad(1, "A", "", "0", null, false, false), semBam).id());
    }

    @Test
    void cpfOuCnsSoEmUmCadastroPerguntaEPassaParaOQueFica() {
        assertEquals(Decisao.PERGUNTAR, decidir(cad(1, "ANA LIMA", "529.982.247-25", "0", null, false, false),
                cad(2, "ANA LIMA", "000.000.000-00", "0", null, false, false),
                List.of("mesmo nome", "mesma mãe", "mesmo nascimento")));
        // [id, nome, mae, nascimento, cpf, cns, prontuario, unificado_em]
        Object[] comCpf = {1, "A", "M", "", "529.982.247-25", "", "0", null};
        Object[] comCns = {2, "A", "M", "", "000.000.000-00", "898001160660761", "77", null};
        assertEquals(List.of("cpf"), PacienteUnificacaoService.camposHerdados(comCpf, comCns));
        assertEquals(List.of("prontuario", "cns"), PacienteUnificacaoService.camposHerdados(comCns, comCpf));
        assertEquals(List.of(), PacienteUnificacaoService.camposHerdados(comCpf, comCpf));
    }

    @Test
    void variosRepetidosComparamComOQueJaFoiReunido() {
        Cadastro novo = cad(9, "ANA LIMA", "000.000.000-00", "0", "2026-12-01", false, false);
        Cadastro antigo = cad(3, "ANA LIMA", "529.982.247-25", "100", "2020-01-01", false, false);
        Cadastro juntos = DuplicidadeRecepcaoRules.combinar(novo, antigo);
        assertEquals(cad(9, "ANA LIMA", "529.982.247-25", "100", "2026-12-01", false, false), juntos);
        // O terceiro tem outro prontuario: conflita com o que veio do segundo.
        assertEquals(Decisao.NAO_JUNTAR, decidir(juntos, cad(4, "ANA LIMA", "", "200", null, false, false), TUDO));
    }

    @Test
    void recepcaoSoAcessaARotaPropria() {
        RoutePermissionCatalog rotas = new RoutePermissionCatalog();
        assertEquals(true, rotas.requiredPermissionsFor("paciente-unificacao/recepcao/10").orElseThrow().contains("krecepcao"));
        assertEquals(false, rotas.requiredPermissionsFor("paciente-unificacao/unificar").orElseThrow().contains("krecepcao"));
    }
}
