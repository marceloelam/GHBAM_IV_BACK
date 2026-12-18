package br.com.iv.repository;

import java.util.List;

import br.com.iv.entity.Bulario;
import io.quarkus.hibernate.orm.panache.PanacheRepository;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class BularioRepository implements PanacheRepository<Bulario> {

	// Indice leve (id, nome, principio ativo) de todas as bulas, recarregado a cada hora.
	// filtarBulario faz LIKE em 11 colunas de texto longo: 3,6 a 6 s por chamada mesmo sem
	// resultado, e 8 MB para um remedio comum. Quem so precisa escolher a bula pelo nome
	// (BulaCasamento olha apenas nome + principio ativo) usa este indice e depois carrega
	// so a bula escolhida (16/12: o RAG levava ~110 s montando a ficha do paciente).
	private static final long VALIDADE_INDICE_MS = 60L * 60L * 1000L;
	private volatile List<Bulario> indiceNomePrincipio;
	private volatile long indiceCarregadoEm;

	public List<Bulario> indiceNomePrincipio() {
		List<Bulario> atual = indiceNomePrincipio;
		if (atual != null && System.currentTimeMillis() - indiceCarregadoEm < VALIDADE_INDICE_MS) {
			return atual;
		}
		List<Object[]> linhas = getEntityManager()
				.createQuery("select b.id, b.nome, b.principioAtivo from Bulario b", Object[].class)
				.getResultList();
		List<Bulario> novo = new java.util.ArrayList<>(linhas.size());
		for (Object[] l : linhas) {
			Bulario leve = new Bulario();
			leve.setId(((Number) l[0]).intValue());
			leve.setNome((String) l[1]);
			leve.setPrincipioAtivo((String) l[2]);
			novo.add(leve);
		}
		indiceNomePrincipio = java.util.Collections.unmodifiableList(novo);
		indiceCarregadoEm = System.currentTimeMillis();
		return indiceNomePrincipio;
	}

	public Bulario porId(int id) {
		return find("id", id).firstResult();
	}

	public List<Bulario> filtarBulario(String ynome) {
				
		return find("upper(nome) like ?1 or upper(principioAtivo) like ?2  or upper(principioAtivo) like ?2 "
				+ " or upper(resumo) like ?3  or upper(indicacoes) like ?4  or upper(posologia) like ?5 "
				+ " or upper(contraindicacoes) like ?6  or upper(efeitosAdversos) like ?7  or upper(interacoes) like ?8 "
				+ "  or upper(precaucoes) like ?9   or upper(fonte) like ?10   or upper(tarja) like ?11 ", "%" + ynome.toUpperCase() + "%",  
				"%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", 
				"%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%", 
				"%" + ynome.toUpperCase() + "%", "%" + ynome.toUpperCase() + "%").list();
	}

}
