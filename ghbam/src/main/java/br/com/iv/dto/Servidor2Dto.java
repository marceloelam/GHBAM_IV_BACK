package br.com.iv.dto;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import lombok.Data;

@Data
public class Servidor2Dto implements Serializable {
	private static final long serialVersionUID = 1L;
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	@Column()
	private int idservidor2;
	@Column(length = 15, nullable = false)
	private String matricula;
	@Column(length = 55)
	private String nome;
	@Column(length = 15)
	private String tel;
	@Column(length = 55)
	private String email;
	@Column(length = 30)
	private String unidade;
	@Column(length = 16)
	private String cns;
	@Column(length = 55)
	private String especialidade;

	// Define as permissões ADMINISTRATIVAS
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean superusuario;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadsalas;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadsetores;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadunidades;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadusuarios;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean caddrives;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean auditoriaclinica;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean listausuarios;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean mapapacientes;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean resumopaciente;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean aguardandoatendimento;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean atendimentoperiodo;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean biometria;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean comunicacaoespecialistas;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean correcaobam;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean enfermariaseleitos;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean imprimirbam;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean limparpainel;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean pacientesematendimento;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean avaliacaopacienteia_adm;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean pendenciaassinatura;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean historicocompleto_adm;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean prontuariocompleto;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean exportardadoslgpd;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean comoestaopaciente;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean verificarassinatura;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean ragprontuario;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean resumoclinicoia;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean personalizacaovisual;
	private Boolean pacs;
	private Boolean pcentrocirurgico;
	private Boolean pcirurgiaagendar;
	private Boolean pcirurgiaexecutar;
	private Boolean pcirurgiadescrever;
	private Boolean pcirurgiaanestesia;
	private Boolean pcirurgiasuspender;
	private Boolean pcirurgiaopme;
	private Boolean pcirurgiasalas;
	private Boolean pcirurgialistaespera;
	private Boolean papoioassistencial;
	private Boolean pcme;
	private Boolean palmoxarifado;
	private Boolean palmoxpedir;
	private Boolean prhponto;
	private Boolean pprotocoloaprovacao;
	private Boolean pfluxopacientes;
	private Boolean pafastamentosacesso;
	private Boolean psuporteremoto;
	private Boolean pdrives;
	private Boolean plistaagendamentos;
	private Boolean plocalizaratendimento;
	private Boolean pprimeiroatendimento;
	private Boolean pvolumepainel;
	private Boolean pvisitapacientes;
	private Boolean pmultiassistencia;
	private Boolean pmultifisioterapia;
	private Boolean pmultifono;
	private Boolean pmultinutricao;
	private Boolean pmultipsicologia;
	private Boolean podontologia;
	private Boolean padmissaorn;
	private Boolean papac;
	private Boolean pbpa;
	private Boolean pccihresumo;
	private Boolean pcdsspreventivo;
	private Boolean pclassificarpaciente;
	private Boolean pcoleta;
	private Boolean pcorrigirresultados;
	private Boolean pfarmaciaatendimento;
	private Boolean pfaturamentosus;
	private Boolean pfaturas;
	private Boolean pfichaanestesica;
	private Boolean pimprimiridentificacao;
	private Boolean pindicadorescirurgicos;
	private Boolean pinternados;
	private Boolean pjornadapa;
	private Boolean plimitesdose;
	private Boolean pmapacirurgico;
	private Boolean pmapaepidemiologico;
	private Boolean pmedicacaomaternidade;
	private Boolean pmedicacaopediatria;
	private Boolean pmedicacaospa;
	private Boolean pmodelosprescricao;
	private Boolean ppainelmunicipal;
	private Boolean ppendenciaspa;
	private Boolean ppepatendimento;
	private Boolean pplantaoenfermagem;
	private Boolean pprocessosinternacao;
	private Boolean pproducaoassistencial;
	private Boolean pprotocolosfluxograma;
	private Boolean praas;
	private Boolean prealizarexames;
	private Boolean preclassificarpaciente;
	private Boolean presumodealta;
	private Boolean psumarioobito;
	private Boolean ptiss;
	private Boolean phemoterapia;
	private Boolean phigienizacao;
	private Boolean phigienizacaogestao;
	private Boolean plabinterface;
	private Boolean phemoagencia;
	private Boolean ppartograma;
	private Boolean pengclinica;
	private Boolean pengchamado;
	private Boolean pregulacaoexterna;
	private Boolean pcustos;
	private Boolean pouvidoria;
	private Boolean pouvidorianotifica;
	private Boolean plavanderia;
	private Boolean presiduos;
	private Boolean pquimioterapia;
	private Boolean phemodialise;
	private Boolean prelatorioshospitalares;
	private Boolean psnd;
	private Boolean prnds;
	private Boolean pnsp;
	private Boolean pnspgestao;
	private Boolean pnspclassificar;
	private Boolean pnspbloqueado;
	private Boolean pfhirsumarioalta;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean logs;
	private Boolean vigilanciaepidemiologica;
	private Boolean configuracaovigilanciaepidemiologica;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean producaomedica;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean integracaosus;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean migracaodados;

	// Define as permissões NIR
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadleitos;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cadsetor;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean restaurarpaciente;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean biexecutivo;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nirrestaurarinternacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean ged;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean gedremover;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean gedconsulta;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean cautela;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciaprodutos;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciaestoque;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciadispensacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciapermutas;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciaoperacoes;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciaavaliacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean farmaciarelatorios;
	private Boolean regrasdose;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nirlaudointernacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nirenfermariaseleitos;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nirhistoricocompleto;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nir;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean painelnir;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean localcenso;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean pesquisanir;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean nirrelatorio;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean setorcenso;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean internadosvisitaimp;
	
	//Define as permissões Enfermagem
	private Boolean ccih;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean balancohidrico;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean driveenfermagem;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean escalaenfermagem;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean evolucaomultidisciplinar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean pedidosexame;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean minhasassinaturas;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean avaliacaopacienteia;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean bulario;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean bulariomedico;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean ciclomedicacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean historicocompleto;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean anotacoesenfermagem;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean saeenfermagem;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean classificacaoghbam;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean classificacaoghbam_revisar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean classificacaoghbam_aprovar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean classificacaoghbam_admin;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean classificacaoghbam_auditar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean controleassistencial;
	private Boolean sinan;
	private Boolean documentosassistenciais;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean painelenfermagem;
	private Boolean painelspa;
	private Boolean painelmaternidade;
	private Boolean painelpediatria;
	private Boolean ultrassonografia;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean modeloevolucaoenf;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean modeloprescricaoenf;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean resumopacientes;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean consultorioadmin;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean consultoriorecepcao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean consultoriomedico;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean consultoriofinanceiro;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean chatprofissionais;

	// Define as permissões Monitoramento e RH
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean monitoramento;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean controleplantoes;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean produtividaderh;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean treinamentocertificacao;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean rh;

	// Define permissões de Certificados Digitais
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean gerenciarcertificados;

	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosuslancar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosuscorrigir;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosusauditar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosusfechar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosusreabrir;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean sigtapimportar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean bpaexportar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean apacautorizar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean aihauditar;
	@Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
	private Boolean faturamentosusimportarretorno;
	// GHBAM APS (Atencao Primaria)
	private Boolean aps;
	private Boolean apsacs;
	private Boolean apsvacina;
	private Boolean apsgestao;
	// G-PEC: partes do modulo
	private Boolean gpecatendimentos;
	private Boolean gpeccidadaos;
	private Boolean gpecagenda;
	private Boolean gpecvacinacao;
	private Boolean gpecterritorio;
	private Boolean gpecregistros;
	private Boolean gpecacompanhamento;
	private Boolean gpecrelatorios;
	private Boolean gpectransmissao;
	private Boolean gpecconfiguracao;
	private Boolean gpecappacs;

}
