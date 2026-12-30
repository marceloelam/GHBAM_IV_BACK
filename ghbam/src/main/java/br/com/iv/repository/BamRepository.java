package br.com.iv.repository;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

import br.com.iv.entity.Bam;
import io.quarkus.hibernate.orm.panache.PanacheRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

@ApplicationScoped
public class BamRepository implements PanacheRepository<Bam> {
	@Inject
	EntityManager entityManager;

	public Bam filtrarPorUnicoBam(int query) {
		return find("idbam = ?1", query).firstResult();
	}

	public Bam filtrarPorUnicoRegistro(int query) {
		return find("registro.idregistro = ?1", query).firstResult();
	}

	public Bam filtrarPorUnicoBamControle(String query) {
		return find("controle = ?1", query).firstResult();
	}

	public List<Bam> filtrarBamPelaUnidade(String query1, LocalDate d1, LocalDate d2) {
		LocalDate data1 = d1;
		LocalDate data2 = d2;
		DateTimeFormatter formatador = DateTimeFormatter.ofPattern("yyyy/MM/dd");
		String dat1 = data1.format(formatador).toString();
		dat1 = dat1.replaceAll("/", "-");
		String dat2 = data2.format(formatador).toString();
		dat2 = dat2.replaceAll("/", "-");

		return find("unidade = ?1 and cast(data as date) BETWEEN cast(?2 as date) and cast(?3 as date) order by idbam",
				query1, dat1, dat2).list();
	}

	public List<Bam> filtrarBamEUnidade(int query1, String query2) {
		return find("idbam = ?1 and unidade = ?2  order by idbam", query1, query2).list();
	}

	public List<Bam> filtrarPorIdDoPciente(int query1) {
		return find("paciente.idpaciente = ?1 order by idbam desc, unidade", query1).list();
	}

	public Bam filtrarPorIdDoPcienteUltimoBam(int query1, String unidade) {
		return find("paciente.idpaciente = ?1 and unidade = ?2 order by idbam desc, unidade", query1, unidade)
				.firstResult();
	}

	public void atualizarCorNoBam(int idbam, int cor, int idservidor) {
		String sql = "";
		// String sql = "UPDATE bam set cor = :cor, servidor_idservidor = :idservidor
		// where idbam = :idbam";
		if (idservidor == 0)
			sql = "UPDATE bam set cor = :cor, transferido = true where idbam = :idbam";
		else
			sql = "UPDATE bam set cor = :cor where idbam = :idbam";

		entityManager.createNativeQuery(sql).setParameter("cor", cor).setParameter("idbam", idbam).executeUpdate();
		// .setParameter("idservidor", idservidor)
	}

	public void atualizarEmAtendimento(int idbam, boolean ematendimento) {

		String sql = "UPDATE bam set ematendimento = :ematendimento where idbam = :idbam";
		entityManager.createNativeQuery(sql).setParameter("ematendimento", ematendimento).setParameter("idbam", idbam)
				.executeUpdate();
		if (ematendimento) {
			// Primeira abertura pelo medico (V216): base do BI da PA, nao e sobrescrita.
			entityManager.createNativeQuery("UPDATE bam set atendimento_medico_em = COALESCE(atendimento_medico_em, :agora) where idbam = :idbam")
					.setParameter("agora", java.time.LocalDateTime.now()).setParameter("idbam", idbam)
					.executeUpdate();
		}
	}

	/** Marca em bam.comentariotranferencia: o transferido ja deu entrada na recepcao do destino. */
	private static final String RECEBIDA = "RECEBIDA";

	/** Forma de transporte gravada em bam.comentariotranferencia; a tela do medico le este texto. */
	public static String textoForma(String forma) {
		if ("ambulancia".equals(forma)) {
			return "Forma: ambulância";
		}
		return "meios".equals(forma) ? "Forma: meios próprios" : "";
	}

	/** Transferidos para a unidade nos ultimos dias, em aberto e sem entrada confirmada na recepcao. */
	@SuppressWarnings("unchecked")
	public List<java.util.Map<String, Object>> transferenciasAguardando(String unidade) {
		List<Object[]> linhas = entityManager.createNativeQuery("SELECT b.idbam, p.idpaciente, p.nome, b.transorigem, b.cor "
				+ "FROM bam b JOIN pacientes p ON p.idpaciente = b.paciente_idpaciente "
				+ "JOIN tratamento t ON t.idtratamento = b.tratamento_idtratamento "
				+ "WHERE b.transferido = true AND COALESCE(TRIM(b.transorigem), '') <> '' AND b.unidade = :unidade "
				+ "AND b.data >= CURRENT_DATE - 2 AND t.tratado = 0 "
				+ "AND COALESCE(b.comentariotranferencia, '') NOT LIKE '" + RECEBIDA + "%' "
				// Sem classificacao pode esconder caso grave: antes do Amarelo, como na fila do medico.
				+ "ORDER BY CASE WHEN COALESCE(b.cor, 0) = 0 THEN 3.5 ELSE b.cor END DESC, b.idbam")
				.setParameter("unidade", unidade).getResultList();
		List<java.util.Map<String, Object>> saida = new java.util.ArrayList<>();
		for (Object[] l : linhas) {
			java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
			m.put("idbam", l[0]);
			m.put("idpaciente", l[1]);
			m.put("nome", l[2]);
			m.put("origem", l[3]);
			m.put("cor", l[4]);
			saida.add(m);
		}
		return saida;
	}

	public boolean receberTransferencia(int idbam, String unidade, String quem) {
		String marca = RECEBIDA + " em "
				+ java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
				+ " por " + (quem == null ? "" : quem.trim());
		int n = entityManager.createNativeQuery("UPDATE bam SET comentariotranferencia = :marca "
				+ "|| COALESCE(' | ' || substring(comentariotranferencia from 'Forma. [^|]+'), '') "
				+ "WHERE idbam = :idbam AND unidade = :unidade AND transferido = true")
				.setParameter("marca", marca).setParameter("idbam", idbam).setParameter("unidade", unidade).executeUpdate();
		if (n == 0) {
			return false;
		}
		ajustarAvaliadoAoSetor(idbam);
		return true;
	}

	/** Setor sem triagem so mostra avaliado=0 na fila do medico; com avaliado=1 o paciente sumiria. */
	private void ajustarAvaliadoAoSetor(int idbam) {
		entityManager.createNativeQuery("UPDATE avaliacao a SET avaliado = 0 FROM bam b, registro r "
				+ "WHERE b.idbam = :idbam AND a.idavaliacao = b.avaliacao_idavaliacao AND r.idregistro = b.registro_idregistro "
				+ "AND NOT EXISTS (SELECT 1 FROM setoresunidade s WHERE s.siglaunidade = b.unidade "
				+ "AND s.setor = r.setor AND s.triar = true)")
				.setParameter("idbam", idbam).executeUpdate();
	}

	public void atualizarOrigemDestinoTransferencia(int idbam, String origem, String destino, String setor,
			String forma) {
		String sql = "UPDATE bam set transorigem = :origem, unidade = :destino, transferido = true, comentariotranferencia = :forma where idbam = :idbam";
		entityManager.createNativeQuery(sql).setParameter("origem", origem).setParameter("destino", destino)
				.setParameter("idbam", idbam).setParameter("forma", textoForma(forma)).executeUpdate();
		atualizarUnidadeAvaliacao(idbam, destino);
		atualizarPedidosPendentesUnidade(idbam, destino);
		if (setor != null && !setor.isBlank()) {
			// So grava setor que existe na unidade de destino.
			int n = entityManager.createNativeQuery("UPDATE registro r SET setor = s.setor FROM bam b, setoresunidade s "
					+ "WHERE b.idbam = :idbam AND r.idregistro = b.registro_idregistro "
					+ "AND s.siglaunidade = b.unidade AND trim(s.setor) = :setor")
					.setParameter("idbam", idbam).setParameter("setor", setor.trim()).executeUpdate();
			if (n > 0) {
				ajustarAvaliadoAoSetor(idbam);
			}
		}
	}

    
	//Mudar unidade do bam
	public void atualizarUnidadeAvaliacao(int idbam, String destino) {
		String sql = "UPDATE avaliacao set unidade = :destino where idavaliacao in (select avaliacao_idavaliacao from bam where idbam = :idbam )";
		entityManager.createNativeQuery(sql).setParameter("destino", destino).setParameter("idbam", idbam)
				.executeUpdate();
	}

	/**
	 * A fila operacional de exames e medicações é filtrada pela unidade do pedido.
	 * Somente itens ainda não executados acompanham o BAM transferido; os já
	 * realizados permanecem identificados na unidade onde ocorreram.
	 */
	void atualizarPedidosPendentesUnidade(int idbam, String destino) {
		String sql = "UPDATE pedidomedico2 set unidade = :destino where bam = :idbam and efetuado = false";
		entityManager.createNativeQuery(sql).setParameter("destino", destino).setParameter("idbam", idbam)
				.executeUpdate();
	}

	public void atualizarMarcadorTransferencia(int idbam, boolean transferido) {
		String sql = "UPDATE bam set transferido = :transferido where idbam = :idbam";
		entityManager.createNativeQuery(sql).setParameter("transferido", transferido).setParameter("idbam", idbam)
				.executeUpdate();
	}
	
	@SuppressWarnings("unchecked")
	public List<Bam> filtarMapaGrafico(LocalDate d1, LocalDate d2, String unidade) {
		String sql = "SELECT DISTINCT (p.nome), b.* FROM bam b "
				+ "INNER JOIN pacientes p ON b.paciente_idpaciente = p.idpaciente "
				+ "INNER JOIN avaliacao a ON b.avaliacao_idavaliacao = a.idavaliacao "
				+ "INNER JOIN registro r ON b.registro_idregistro = r.idregistro "
				+ "WHERE " + br.com.iv.util.DataTextoSql.entre("a.data", "cast(:dataInicio as date)", "cast(:dataFim as date)") + " "
				+ "AND b.unidade = :unidade";
		return getEntityManager().createNativeQuery(sql, Bam.class)
				.setParameter("dataInicio", d1)
				.setParameter("dataFim", d2)
				.setParameter("unidade", unidade)
				.getResultList();

		// return find("replace(nome, ' ', '') like ?1", n_nome +
		// "%").page(Page.ofSize(10)).list();
	}


}
