package br.com.iv.controller;

import java.util.List;
import java.util.Map;

import org.jboss.logging.Logger;

import br.com.iv.security.SecurityPermissionService;
import br.com.iv.service.ExposicaoEpidemiologicaTriagem;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Exposicao epidemiologica da triagem (V306). Gravada a parte, depois da avaliacao, como a alergia da triagem:
 * falha aqui nao desfaz a triagem. Profissional e unidade vem da sessao, nunca do corpo.
 * Permissao pela entrada "triagem-exposicao" do RoutePermissionCatalog.
 */
@Path("triagem-exposicao")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class TriagemExposicaoResource {

    private static final Logger LOG = Logger.getLogger(TriagemExposicaoResource.class);

    @Inject EntityManager em;
    @Inject SecurityPermissionService securityPermissionService;
    @Context ContainerRequestContext requestContext;

    @POST
    @Path("{bam}")
    @Transactional
    public Response registrar(@PathParam("bam") int bam, Map<String, Object> dto) {
        var usuario = securityPermissionService.resolve(requestContext);
        if (usuario == null || usuario.matricula() == null || usuario.matricula().isBlank()) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("erro", "Profissional não identificado na sessão.")).build();
        }
        ExposicaoEpidemiologicaTriagem.Exposicao exposicao = ExposicaoEpidemiologicaTriagem.ler(dto);
        String invalida = ExposicaoEpidemiologicaTriagem.validar(exposicao);
        if (invalida != null) return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("erro", invalida)).build();
        @SuppressWarnings("unchecked") List<Object[]> atendimento = em.createNativeQuery(
                "SELECT unidade, paciente_idpaciente FROM bam WHERE idbam=:bam").setParameter("bam", bam).getResultList();
        if (atendimento.isEmpty()) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erro", "BAM não encontrado.")).build();
        String unidadeBam = atendimento.get(0)[0] == null ? "" : String.valueOf(atendimento.get(0)[0]).trim();
        String sessao = securityPermissionService.unidadeDaSessao(requestContext);
        String unidadeSessao = sessao == null ? "" : sessao.split(":")[0].trim();
        if (!unidadeSessao.isBlank() && !unidadeSessao.equalsIgnoreCase(unidadeBam)) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("erro", "Este BAM não pertence à unidade da sessão.")).build();
        }
        em.createNativeQuery("""
                INSERT INTO triagem_exposicao (idbam, idpaciente, unidade, viagem, viagem_local, contato_caso, contato_caso_doenca,
                    exposicao_animal, exposicao_animal_qual, texto_busca, matricula, profissional)
                VALUES (:bam, CAST(NULLIF(:paciente, '') AS integer), :unidade, :viagem, :local, :contato, :doenca, :animal, :qual,
                    :busca, :matricula, :profissional)
                """)
                .setParameter("bam", bam)
                .setParameter("paciente", atendimento.get(0)[1] == null ? "" : String.valueOf(atendimento.get(0)[1]))
                .setParameter("unidade", unidadeBam)
                .setParameter("viagem", exposicao.viagem()).setParameter("local", exposicao.viagemLocal())
                .setParameter("contato", exposicao.contatoCaso()).setParameter("doenca", exposicao.contatoCasoDoenca())
                .setParameter("animal", exposicao.exposicaoAnimal()).setParameter("qual", exposicao.exposicaoAnimalQual())
                .setParameter("busca", ExposicaoEpidemiologicaTriagem.textoBusca(exposicao))
                .setParameter("matricula", usuario.matricula())
                .setParameter("profissional", usuario.nome() == null ? "" : usuario.nome())
                .executeUpdate();
        // Rastreabilidade sem dado clinico no log.
        LOG.infof("Exposicao da triagem registrada: bam=%d, unidade=%s, matricula=%s", bam, unidadeBam, usuario.matricula());
        return Response.status(Response.Status.CREATED).entity(Map.of("registrado", true)).build();
    }

    /**
     * Ultima exposicao registrada do BAM, para o Historico Completo (so leitura; 204 quando nao foi registrada).
     * Sem trava de unidade, como o resto do historico do paciente; permissao pela entrada "triagem-exposicao/historico".
     */
    @GET
    @Path("historico/{bam}")
    public Response historico(@PathParam("bam") int bam) {
        @SuppressWarnings("unchecked") List<Object[]> linhas = em.createNativeQuery("""
                SELECT viagem, viagem_local, contato_caso, contato_caso_doenca, exposicao_animal, exposicao_animal_qual,
                       profissional, CAST(criado_em AS text)
                FROM triagem_exposicao WHERE idbam = :bam ORDER BY id DESC LIMIT 1""")
                .setParameter("bam", bam).getResultList();
        if (linhas.isEmpty()) return Response.noContent().build();
        Object[] r = linhas.get(0);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        String[] chaves = {"viagem", "viagemLocal", "contatoCaso", "contatoCasoDoenca", "exposicaoAnimal",
                "exposicaoAnimalQual", "profissional", "registradoEm"};
        for (int i = 0; i < chaves.length - 1; i++) out.put(chaves[i], r[i] == null ? "" : String.valueOf(r[i]));
        out.put("registradoEm", dataHora(r[7]));
        return Response.ok(out).build();
    }

    /**
     * criado_em e TIMESTAMP sem fuso com a hora local do banco. Lido como texto ("aaaa-MM-dd HH:mm:ss...")
     * para nao passar pelo jdbc.timezone=UTC do Hibernate, que deslocava a hora em 3h.
     */
    static String dataHora(Object valor) {
        String s = valor == null ? "" : String.valueOf(valor).trim();
        if (s.length() < 16 || s.charAt(4) != '-' || s.charAt(7) != '-') return "";
        return s.substring(8, 10) + "/" + s.substring(5, 7) + "/" + s.substring(0, 4) + " " + s.substring(11, 16);
    }
}
