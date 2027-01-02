package br.com.iv.hospital;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import java.util.List;
import java.util.Map;

/** Confere de quem e o BAM digitado antes de requisitar, colher ou prescrever. So do atendimento da unidade da sessao. */
@Path("servicos-hospitalares")
public class HospPacienteController extends HospControle {

    static final List<String> ACESSO = List.of("kmedico", "kenfermagem", "ktcenfermagem", "klaboratorio", "pcoleta", "plabinterface", "phemoterapia",
            "phemoagencia", "ppartograma", "pregulacaoexterna", "pouvidoria", "pquimioterapia", "phemodialise", "kadm");

    @Inject
    HospDb h;

    @GET
    @Path("paciente/{bam}")
    public Map<String, Object> paciente(@PathParam("bam") int bam) {
        Map<String, Object> p = h.paciente(bam, ator(ACESSO));
        return HospDb.p("bam", p.get("bam"), "paciente", p.get("paciente"), "nascimento", p.get("nascimento"), "mae", p.get("mae"), "sexo", p.get("sexo"));
    }
}
