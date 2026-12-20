package br.com.iv.service;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;

import br.com.iv.dto.BalancoHibricoEntradaDto;
import br.com.iv.entity.BalancoHidricoEntrada;
import br.com.iv.repository.BalancoHidricoEntradaRepository;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

@ApplicationScoped
public class BalancoHidricoEntradaService implements Serializable {
	private static final long serialVersionUID = 1L;

	@Inject
	BalancoHidricoEntradaRepository balancoHidricoEntradaRepository;

	@Inject
	BalancoHidricoRegraService regras;

	@Transactional
	public List<BalancoHidricoEntrada> filtarPorBamData(String bam, String data) {

		List<BalancoHidricoEntrada> balancohidrigoentrada = balancoHidricoEntradaRepository.filtrarPorBamData(bam, data);
		if (balancohidrigoentrada.isEmpty()) {
			System.out.println("Esse balanço de entrada não foi encontrado...");
		}
		return balancohidrigoentrada;
	}

	@Transactional
	public BalancoHidricoEntrada salvarBalancoHidricoEntrada(BalancoHibricoEntradaDto dto, AuthenticatedUser user) {
		regras.validar(dto.getBam(), dto.getTipo(), dto.getVolumeMl());
		LocalDate hoje = LocalDate.now();
		LocalDate folha = BalancoHidricoDia.parse(dto.getData());
		regras.exigirNaoFuturo(folha);
		String dataRegistro = BalancoHidricoDia.dataRegistro(folha == null ? hoje : folha, dto.getHora(), hoje);
		LocalDate competencia = BalancoHidricoDia.competencia(dataRegistro, dto.getHora());
		regras.exigirAberto(dto.getBam(), competencia);
		BalancoHidricoEntrada balancoHidricoEntrada = new BalancoHidricoEntrada();

		balancoHidricoEntrada.setUuid(dto.getUuid());
		balancoHidricoEntrada.setHora(dto.getHora());
		balancoHidricoEntrada.setVolumeMl(dto.getVolumeMl());
		balancoHidricoEntrada.setObservacao(dto.getObservacao());
		balancoHidricoEntrada.setBam(dto.getBam());
		balancoHidricoEntrada.setTipo(dto.getTipo().toUpperCase());
		balancoHidricoEntrada.setSubtipo(dto.getSubtipo());
		balancoHidricoEntrada.setProfissional(dto.getProfissional());
		balancoHidricoEntrada.setTurno(dto.getTurno());
		balancoHidricoEntrada.setDataRegistro(dataRegistro);
		balancoHidricoEntrada.persist();
		regras.auditar(user, dto.getBam(), competencia, "ENTRADA_GRAVADA",
				BalancoHidricoRegraService.descrever(balancoHidricoEntrada.getTipo(), balancoHidricoEntrada.getVolumeMl(), balancoHidricoEntrada.getHora(), balancoHidricoEntrada.getObservacao()));
		return balancoHidricoEntrada;
	}

	// Alterar
	@Transactional
	public BalancoHidricoEntrada alterarBalancoHidricoEntrada(String id, BalancoHibricoEntradaDto dto, AuthenticatedUser user) {
		BalancoHidricoEntrada balancoHidricoEntrada = balancoHidricoEntradaRepository.findByUuid(id);
		//BalancoHidricoEntrada balancoHidricoEntrada = new BalancoHidricoEntrada();
		//Optional<BalancoHidricoEntrada> balancohidrientOp = balancoHidricoEntradaRepository.findByUuid(id);
		//if (balancohidrientOp.isEmpty()) {
		//	System.out.println("Balanço hídrico não foi encontrado...");
		//}


		if (balancoHidricoEntrada == null) {
			throw BalancoHidricoRegraService.erro(Response.Status.NOT_FOUND, "Lançamento não encontrado.");
		}
		regras.validar(dto.getBam(), dto.getTipo(), dto.getVolumeMl());
		LocalDate competenciaAnterior = BalancoHidricoDia.competencia(balancoHidricoEntrada.getDataRegistro(), balancoHidricoEntrada.getHora());
		regras.exigirAberto(balancoHidricoEntrada.getBam(), competenciaAnterior);
		LocalDate folha = BalancoHidricoDia.parse(dto.getData());
		regras.exigirNaoFuturo(folha);
		if (folha == null) folha = competenciaAnterior;
		String dataRegistro = folha == null ? balancoHidricoEntrada.getDataRegistro()
				: BalancoHidricoDia.dataRegistro(folha, dto.getHora(), LocalDate.now());
		LocalDate competencia = BalancoHidricoDia.competencia(dataRegistro, dto.getHora());
		regras.exigirAberto(dto.getBam(), competencia);
		String antes = BalancoHidricoRegraService.descrever(balancoHidricoEntrada.getTipo(), balancoHidricoEntrada.getVolumeMl(), balancoHidricoEntrada.getHora(), balancoHidricoEntrada.getObservacao());

		// Atualiza os campos simples
		balancoHidricoEntrada.setHora(dto.getHora());
		balancoHidricoEntrada.setVolumeMl(dto.getVolumeMl());
		balancoHidricoEntrada.setObservacao(dto.getObservacao());
		balancoHidricoEntrada.setBam(dto.getBam());
		balancoHidricoEntrada.setTipo(dto.getTipo().toUpperCase());
		balancoHidricoEntrada.setSubtipo(dto.getSubtipo());
		balancoHidricoEntrada.setProfissional(dto.getProfissional());
		balancoHidricoEntrada.setTurno(dto.getTurno());
	
		balancoHidricoEntrada.setDataRegistro(dataRegistro);
		balancoHidricoEntrada.persist();
		regras.auditar(user, dto.getBam(), competencia, "ENTRADA_ALTERADA", antes + " → "
				+ BalancoHidricoRegraService.descrever(balancoHidricoEntrada.getTipo(), balancoHidricoEntrada.getVolumeMl(), balancoHidricoEntrada.getHora(), balancoHidricoEntrada.getObservacao()));
		return balancoHidricoEntrada;
		
	}
	
	//Deletar
	@Transactional
	public void deletarBalancoHidricoEntrada(String id, AuthenticatedUser user) {
		BalancoHidricoEntrada balancoHidricoEntrada = balancoHidricoEntradaRepository.findByUuid(id);
		if (balancoHidricoEntrada == null) {
			throw BalancoHidricoRegraService.erro(Response.Status.NOT_FOUND, "Lançamento não encontrado.");
		}
		LocalDate competencia = BalancoHidricoDia.competencia(balancoHidricoEntrada.getDataRegistro(), balancoHidricoEntrada.getHora());
		regras.exigirAberto(balancoHidricoEntrada.getBam(), competencia);
		regras.auditar(user, balancoHidricoEntrada.getBam(), competencia, "ENTRADA_REMOVIDA",
				BalancoHidricoRegraService.descrever(balancoHidricoEntrada.getTipo(), balancoHidricoEntrada.getVolumeMl(), balancoHidricoEntrada.getHora(), balancoHidricoEntrada.getObservacao())
						+ " · lançado por " + balancoHidricoEntrada.getProfissional());
		balancoHidricoEntrada.delete();
	}

}
