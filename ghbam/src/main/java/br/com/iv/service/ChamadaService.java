package br.com.iv.service;

import java.io.Serializable;
import java.text.Normalizer;
import java.util.List;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import br.com.iv.dto.ChamadaDto;
import br.com.iv.entity.ChamadaPaciente;
import br.com.iv.repository.ChamadaRepository;
import br.com.iv.security.AuthenticatedUser;

@ApplicationScoped
public class ChamadaService implements Serializable {
	private static final long serialVersionUID = 1L;

	@Inject
	EntityManager entityManager;

	@Inject
	ChamadaRepository chamadaRepository;

	public List<ChamadaPaciente> listarultimo(String unidade, String tv) {
		return chamadaRepository.filtarultimo(unidade, tv);
	}

	public List<ChamadaPaciente> listarseisultimos(String unidade, String tv) {
		return chamadaRepository.filtarseisultimos(unidade, tv);
	}
	
	public List<ChamadaPaciente> filtarultimoDireita(String unidade, String tv) {
		return chamadaRepository.filtarultimoDireita(unidade, tv);
	}

	// Salvar
	@Transactional
	public ChamadaPaciente salvarChamada(ChamadaDto dto, AuthenticatedUser usuario) {
		ChamadaPaciente chamada = new ChamadaPaciente();
		if (usuario != null && usuario.nome() != null && !usuario.nome().isBlank()) {
			chamada.setProfissional(limitar(usuario.nome().trim(), 80));
			chamada.setProfissionalprefixo(prefixoProfissional(usuario.cargo()));
		}
		chamada.setNome(dto.getNome());
		chamada.setLocal(dto.getLocal());
		chamada.setChamou(dto.isChamou());
		chamada.setChamou2(dto.isChamou2());
		chamada.setData(dto.getData());
		chamada.setHora(dto.getHora());
		chamada.setSetor(dto.getSetor());
		chamada.setUnidade(dto.getUnidade());
		chamada.setPacienteespecial(dto.getPacienteespecial());

		chamada.setP1(dto.isP1());
		chamada.setP2(dto.isP2());
		chamada.setP3(dto.isP3());
		chamada.setP4(dto.isP4());
		chamada.setP5(dto.isP5());
		chamada.setP6(dto.isP6());
		chamada.setP7(dto.isP7());
		chamada.setP8(dto.isP8());
		chamada.setP9(dto.isP9());
		chamada.setP10(dto.isP10());
		chamada.persist();
		//entityManager.persist(chamada);
		//entityManager.flush();
		return chamada;
	}

	// Mesmo criterio de getAbreviacaoProfissional (frontend services/professionalRegistry.js).
	public static String prefixoProfissional(String cargo) {
		String c = Normalizer.normalize(cargo == null ? "" : cargo, Normalizer.Form.NFD)
				.replaceAll("\\p{M}", "").toUpperCase().trim();
		if (c.contains("MEDICO")) return "Dr(a).";
		if (c.contains("ENFERMEIRO")) return "Enf.";
		if (c.equals("TEC") || c.contains("TECNICO") || c.contains("ENFERMAGEM")) return "Téc.";
		if (c.contains("ASSISTENTE")) return "Ass. Social";
		if (c.contains("FARMACEUTICO")) return "Farm.";
		if (c.contains("FISIOTERAPEUTA")) return "Fisio.";
		if (c.contains("FONOAUDIO")) return "Fono.";
		if (c.contains("NUTRICIONISTA")) return "Nutri.";
		if (c.contains("PSIC")) return "Psi.";
		if (c.contains("DENTISTA") || c.contains("ODONTO")) return "Dr(a).";
		return null;
	}

	private static String limitar(String valor, int max) {
		return valor.length() > max ? valor.substring(0, max) : valor;
	}

	@Transactional
	public void removeChamada(String unidade, String tv) {
		chamadaRepository.removerOprimeiro(unidade, tv);
	}

	@Transactional
	public void atualizarChamada(int idchamada, String tv) {
		chamadaRepository.atualizarChamada(idchamada, tv);
	}
	
}
