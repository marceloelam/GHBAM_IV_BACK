package br.com.iv.controller;

import java.util.List;

import br.com.iv.entity.Bulario;
import br.com.iv.service.BularioInternetService;
import br.com.iv.service.BularioService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("bulario")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class BularioController {

	@Inject
	BularioService bularioService;
	
	
	@Inject
	BularioInternetService bularioInternetService;

	/** Apoio ao cadastro de produto: usado so quando o bulario local nao tem o medicamento. */
	@GET
	@Path("/internet/{nome}")
	public Response internet(@PathParam("nome") String nome) {
		if (nome == null || nome.trim().length() < 3) return Response.status(Response.Status.BAD_REQUEST).build();
		return bularioInternetService.buscar(nome.trim())
				.map(r -> Response.ok(r).build())
				.orElseGet(() -> Response.status(Response.Status.NOT_FOUND).build());
	}

	@GET
	@Path("/busca/{nome}")
	public Response xlistarCBO(@PathParam("nome") String ynome) {
		List<Bulario> bula = bularioService.filtarBulario(ynome);
		return Response.ok(bula).build();
	}
	
	
	}
