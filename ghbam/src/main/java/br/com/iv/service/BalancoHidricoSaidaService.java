package br.com.iv.service;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;

import br.com.iv.dto.BalancoHibricoSaidaDto;
import br.com.iv.entity.BalancoHidricoSaida;
import br.com.iv.repository.BalancoHidricoSaidaRepository;
import br.com.iv.security.AuthenticatedUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

@ApplicationScoped
public class BalancoHidricoSaidaService implements Serializable {
	private static final long serialVersionUID = 1L;

	@Inject
	BalancoHidricoSaidaRepository balancoHidricoSaidaRepository;

	@Inject
	BalancoHidricoRegraService regras;

	@Transactional
	public List<BalancoHidricoSaida> filtarPorBamData(String bam, String data) {

		List<BalancoHidricoSaida> balancohidrigoSaida = balancoHidricoSaidaRepository.filtrarPorBamData(bam, data);
		if (balancohidrigoSaida.isEmpty()) {
			System.out.println("Esse balanço de Saida não foi encontrado...");
		}
		return balancohidrigoSaida;
	}

	@Transactional
	public BalancoHidricoSaida salvarBalancoHidricoSaida(BalancoHibricoSaidaDto dto, AuthenticatedUser user) {
		regras.validar(dto.getBam(), dto.getTipo(), dto.getVolumeMl());
		LocalDate hoje = LocalDate.now();
		LocalDate folha = BalancoHidricoDia.parse(dto.getData());
		regras.exigirNaoFuturo(folha);
		String dataRegistro = BalancoHidricoDia.dataRegistro(folha == null ? hoje : folha, dto.getHora(), hoje);
		LocalDate competencia = BalancoHidricoDia.competencia(dataRegistro, dto.getHora());
		regras.exigirAberto(dto.getBam(), competencia);
		BalancoHidricoSaida balancoHidricoSaida = new BalancoHidricoSaida();

		balancoHidricoSaida.setUuid(dto.getUuid());
		balancoHidricoSaida.setHora(dto.getHora());
		balancoHidricoSaida.setVolumeMl(dto.getVolumeMl());
		balancoHidricoSaida.setObservacao(dto.getObservacao());
		balancoHidricoSaida.setBam(dto.getBam());
		balancoHidricoSaida.setTipo(dto.getTipo().toUpperCase());
		balancoHidricoSaida.setProfissional(dto.getProfissional());
		balancoHidricoSaida.setTurno(dto.getTurno());
		balancoHidricoSaida.setDataRegistro(dataRegistro);
		balancoHidricoSaida.persist();
		regras.auditar(user, dto.getBam(), competencia, "SAIDA_GRAVADA",
				BalancoHidricoRegraService.descrever(balancoHidricoSaida.getTipo(), balancoHidricoSaida.getVolumeMl(), balancoHidricoSaida.getHora(), balancoHidricoSaida.getObservacao()));
		return balancoHidricoSaida;
	}

	// Alterar
	@Transactional
	public BalancoHidricoSaida alterarBalancoHidricoSaida(String id, BalancoHibricoSaidaDto dto, AuthenticatedUser user) {
		BalancoHidricoSaida balancoHidricoSaida = balancoHidricoSaidaRepository.findByUuid(id);
		
		if (balancoHidricoSaida == null) {
			throw BalancoHidricoRegraService.erro(Response.Status.NOT_FOUND, "Lançamento não encontrado.");
		}
		regras.validar(dto.getBam(), dto.getTipo(), dto.getVolumeMl());
		LocalDate competenciaAnterior = BalancoHidricoDia.competencia(balancoHidricoSaida.getDataRegistro(), balancoHidricoSaida.getHora());
		regras.exigirAberto(balancoHidricoSaida.getBam(), competenciaAnterior);
		LocalDate folha = BalancoHidricoDia.parse(dto.getData());
		regras.exigirNaoFuturo(folha);
		if (folha == null) folha = competenciaAnterior;
		String dataRegistro = folha == null ? balancoHidricoSaida.getDataRegistro()
				: BalancoHidricoDia.dataRegistro(folha, dto.getHora(), LocalDate.now());
		LocalDate competencia = BalancoHidricoDia.competencia(dataRegistro, dto.getHora());
		regras.exigirAberto(dto.getBam(), competencia);
		String antes = BalancoHidricoRegraService.descrever(balancoHidricoSaida.getTipo(), balancoHidricoSaida.getVolumeMl(), balancoHidricoSaida.getHora(), balancoHidricoSaida.getObservacao());

		// Atualiza os campos simples
		balancoHidricoSaida.setHora(dto.getHora());
		balancoHidricoSaida.setVolumeMl(dto.getVolumeMl());
		balancoHidricoSaida.setObservacao(dto.getObservacao());
		balancoHidricoSaida.setBam(dto.getBam());
		balancoHidricoSaida.setTipo(dto.getTipo().toUpperCase());
		balancoHidricoSaida.setProfissional(dto.getProfissional());
		balancoHidricoSaida.setTurno(dto.getTurno());
	
		balancoHidricoSaida.setDataRegistro(dataRegistro);
		balancoHidricoSaida.persist();
		regras.auditar(user, dto.getBam(), competencia, "SAIDA_ALTERADA", antes + " → "
				+ BalancoHidricoRegraService.descrever(balancoHidricoSaida.getTipo(), balancoHidricoSaida.getVolumeMl(), balancoHidricoSaida.getHora(), balancoHidricoSaida.getObservacao()));
		return balancoHidricoSaida;
		
	}
	
	//Deletar
	@Transactional
	public void deletarBalancoHidricoSaida(String id, AuthenticatedUser user) {
		BalancoHidricoSaida balancoHidricoSaida = balancoHidricoSaidaRepository.findByUuid(id);
		if (balancoHidricoSaida == null) {
			throw BalancoHidricoRegraService.erro(Response.Status.NOT_FOUND, "Lançamento não encontrado.");
		}
		LocalDate competencia = BalancoHidricoDia.competencia(balancoHidricoSaida.getDataRegistro(), balancoHidricoSaida.getHora());
		regras.exigirAberto(balancoHidricoSaida.getBam(), competencia);
		regras.auditar(user, balancoHidricoSaida.getBam(), competencia, "SAIDA_REMOVIDA",
				BalancoHidricoRegraService.descrever(balancoHidricoSaida.getTipo(), balancoHidricoSaida.getVolumeMl(), balancoHidricoSaida.getHora(), balancoHidricoSaida.getObservacao())
						+ " · lançado por " + balancoHidricoSaida.getProfissional());
		balancoHidricoSaida.delete();
	}

}
