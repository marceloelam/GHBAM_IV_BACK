package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.p;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Residuos de servicos de saude por grupo (RDC 222/2018): pesagem, coleta externa e manifesto. */
@ApplicationScoped
public class ResiduosService {

    private static final List<String> GRUPOS = List.of("A1", "A2", "A3", "A4", "A5", "B", "C", "D", "D_RECICLAVEL", "E");

    @Inject
    HospDb h;

    public Map<String, Object> painel(Ator ator, LocalDate de, LocalDate ate) {
        Object[] x = { "un", ator.unidade(), "de", de, "ate", ate };
        String filtro = " FROM res_pesagem WHERE unidade = :un AND data BETWEEN :de AND :ate ";
        return p("grupos", h.lista("SELECT g.grupo, g.gerado, coalesce((SELECT sum(c.peso_kg) FROM res_coleta c WHERE c.unidade = :un AND c.grupo = g.grupo AND c.data BETWEEN :de AND :ate), 0) AS coletado "
                        + "FROM (SELECT grupo, sum(peso_kg) AS gerado" + filtro + "GROUP BY 1) g ORDER BY g.grupo", x),
                "setores", h.lista("SELECT setor, sum(peso_kg) AS total, sum(peso_kg) FILTER (WHERE left(grupo, 1) IN ('A','E')) AS infectante, count(nao_conforme) AS nao_conformes" + filtro + "GROUP BY 1 ORDER BY 2 DESC", x),
                "pesagens", h.lista("SELECT *" + filtro + "ORDER BY data DESC, id DESC LIMIT 1000", x),
                "coletas", h.lista("SELECT *, certificado IS NULL AND data < current_date - 30 AS sem_certificado, licenca_validade < data AS licenca_vencida FROM res_coleta WHERE unidade = :un AND data BETWEEN :de AND :ate ORDER BY data DESC, id DESC", x));
    }

    private static LocalDate passada(Entrada e) {
        LocalDate d = e.data("data", "Data");
        if (d == null) return LocalDate.now();
        if (d.isAfter(LocalDate.now())) throw HospErro.invalido("Data: não pode ser no futuro.");
        return d;
    }

    @Transactional
    public void pesar(Ator ator, Entrada e) {
        String grupo = e.opcao("grupo", "Grupo", GRUPOS);
        String setor = e.exigido("setor", "Setor", 80);
        h.inserir("res_pesagem", p("unidade", ator.unidade(), "data", passada(e), "setor", setor, "grupo", grupo, "peso_kg", e.numeroExigido("peso_kg", "Peso", "0.01", "99999"),
                "recipiente", e.texto("recipiente", "Recipiente", 60), "nao_conforme", e.texto("nao_conforme", "Não conformidade", 300), "por", ator.assinatura()));
        h.log(ator, "RESIDUOS", "pesou resíduo do grupo " + grupo + " do setor " + setor, null);
    }

    @Transactional
    public void coletar(Ator ator, Entrada e) {
        LocalDate data = passada(e);
        String mtr = e.exigido("mtr", "Número do MTR", 40);
        String grupo = e.opcao("grupo", "Grupo", GRUPOS);
        if (h.contar("SELECT count(*) FROM res_coleta WHERE unidade = :un AND mtr = :m AND grupo = :g", "un", ator.unidade(), "m", mtr, "g", grupo) > 0) {
            throw HospErro.conflito("Esse MTR já foi lançado para o grupo " + grupo + ".");
        }
        LocalDate validade = e.data("licenca_validade", "Validade da licença");
        List<String> avisos = new ArrayList<>();
        if (validade != null && validade.isBefore(data)) avisos.add("A licença ambiental da empresa está vencida.");
        String assumido = e.assumir(avisos);
        h.inserir("res_coleta", p("unidade", ator.unidade(), "data", data, "empresa", e.exigido("empresa", "Empresa", 160), "licenca", e.texto("licenca", "Licença ambiental", 60),
                "licenca_validade", validade, "mtr", mtr, "grupo", grupo, "peso_kg", e.numeroExigido("peso_kg", "Peso", "0.01", "999999"), "destino", e.exigido("destino", "Destinação final", 160),
                "certificado", e.texto("certificado", "Certificado de destinação", 60), "por", ator.assinatura()));
        h.log(ator, "RESIDUOS", "registrou a coleta do MTR " + mtr + (assumido == null ? "" : ". " + assumido), null);
    }

    @Transactional
    public void certificado(Ator ator, long id, Entrada e) {
        Map<String, Object> c = h.travar("res_coleta", id, ator);
        String cert = e.exigido("certificado", "Certificado de destinação", 60);
        h.alterar("res_coleta", id, p("certificado", cert));
        h.log(ator, "RESIDUOS", "informou o certificado " + cert + " do MTR " + c.get("mtr"), null);
    }
}
