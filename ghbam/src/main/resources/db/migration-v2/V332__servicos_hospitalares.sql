-- Servicos hospitalares: higienizacao de leito, interfaceamento de laboratorio, hemoterapia, partograma,
-- engenharia clinica, regulacao externa, custos, ouvidoria, lavanderia, residuos, quimioterapia e hemodialise.
-- So cria tabelas novas; nenhuma tabela existente e alterada. Horas sempre locais (gravadas por JDBC puro, ApsDb).

-- ===== Higienizacao de leito =====
CREATE TABLE IF NOT EXISTS hig_config (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL UNIQUE,
    ativo BOOLEAN NOT NULL DEFAULT FALSE,
    meta_minutos INTEGER NOT NULL DEFAULT 60 CHECK (meta_minutos BETWEEN 10 AND 720),
    exige_vistoria BOOLEAN NOT NULL DEFAULT TRUE,
    atualizado_em TIMESTAMP,
    atualizado_por VARCHAR(160)
);
-- Retrato de quem ocupa cada leito: a diferenca para o censo atual e o que abre a limpeza (alta, obito, troca de leito).
CREATE TABLE IF NOT EXISTS hig_ocupacao (
    idninternado BIGINT PRIMARY KEY,
    idleito BIGINT NOT NULL,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER
);
CREATE INDEX IF NOT EXISTS ix_hig_ocupacao_unidade ON hig_ocupacao (unidade);
CREATE TABLE IF NOT EXISTS hig_limpeza (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idleito BIGINT NOT NULL,
    leito VARCHAR(60) NOT NULL,
    setor VARCHAR(60),
    tipo VARCHAR(15) NOT NULL CHECK (tipo IN ('TERMINAL','CONCORRENTE')),
    origem VARCHAR(15) NOT NULL CHECK (origem IN ('ALTA','OBITO','TROCA_LEITO','MANUAL')),
    bam INTEGER,
    precaucao VARCHAR(200),
    prioridade BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(15) NOT NULL DEFAULT 'PENDENTE' CHECK (status IN ('PENDENTE','EM_LIMPEZA','VISTORIA','LIBERADO','CANCELADO','OCUPADO_ANTES')),
    solicitado_em TIMESTAMP NOT NULL DEFAULT now(),
    solicitado_por VARCHAR(160),
    iniciado_em TIMESTAMP,
    iniciado_por VARCHAR(160),
    concluido_em TIMESTAMP,
    concluido_por VARCHAR(160),
    liberado_em TIMESTAMP,
    liberado_por VARCHAR(160),
    checklist JSONB,
    observacao VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS ix_hig_limpeza_unidade ON hig_limpeza (unidade, status, solicitado_em);
-- Um leito so tem uma limpeza aberta por vez.
CREATE UNIQUE INDEX IF NOT EXISTS ux_hig_limpeza_aberta ON hig_limpeza (idleito) WHERE status IN ('PENDENTE','EM_LIMPEZA','VISTORIA');

-- ===== Laboratorio: aparelhos =====
CREATE TABLE IF NOT EXISTS labi_aparelho (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    nome VARCHAR(80) NOT NULL,
    fabricante VARCHAR(80),
    modelo VARCHAR(80),
    protocolo VARCHAR(5) NOT NULL CHECK (protocolo IN ('HL7','ASTM')),
    chave_hash VARCHAR(64) NOT NULL UNIQUE,
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    ultimo_contato TIMESTAMP,
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160)
);
CREATE TABLE IF NOT EXISTS labi_exame (
    id BIGSERIAL PRIMARY KEY,
    idaparelho BIGINT NOT NULL REFERENCES labi_aparelho(id),
    codigo VARCHAR(60) NOT NULL,
    nome_exame VARCHAR(120) NOT NULL,
    loinc VARCHAR(30),
    unidade_medida VARCHAR(50),
    referencia VARCHAR(120),
    critico_min NUMERIC(14,4),
    critico_max NUMERIC(14,4),
    fator NUMERIC(14,6) NOT NULL DEFAULT 1 CHECK (fator > 0),
    casas INTEGER CHECK (casas BETWEEN 0 AND 6),
    UNIQUE (idaparelho, codigo)
);
CREATE TABLE IF NOT EXISTS labi_amostra (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    codigo VARCHAR(20) UNIQUE,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    material VARCHAR(60) NOT NULL,
    setor VARCHAR(25),
    medico VARCHAR(65),
    crm VARCHAR(25),
    coletado_em TIMESTAMP NOT NULL,
    coletado_por VARCHAR(160) NOT NULL,
    recusada_motivo VARCHAR(300)
);
CREATE INDEX IF NOT EXISTS ix_labi_amostra_bam ON labi_amostra (bam);
CREATE TABLE IF NOT EXISTS labi_mensagem (
    id BIGSERIAL PRIMARY KEY,
    idaparelho BIGINT NOT NULL REFERENCES labi_aparelho(id),
    hash VARCHAR(64) NOT NULL,
    bruto TEXT NOT NULL,
    recebido_em TIMESTAMP NOT NULL DEFAULT now(),
    resultados INTEGER NOT NULL DEFAULT 0,
    UNIQUE (idaparelho, hash)
);
CREATE TABLE IF NOT EXISTS labi_resultado (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idmensagem BIGINT NOT NULL REFERENCES labi_mensagem(id),
    idaparelho BIGINT NOT NULL REFERENCES labi_aparelho(id),
    idamostra BIGINT REFERENCES labi_amostra(id),
    codigo_amostra VARCHAR(60),
    codigo_exame VARCHAR(60) NOT NULL,
    nome_exame VARCHAR(120),
    loinc VARCHAR(30),
    valor VARCHAR(60) NOT NULL,
    valor_bruto VARCHAR(120) NOT NULL,
    unidade_medida VARCHAR(50),
    referencia VARCHAR(120),
    sinal VARCHAR(20),
    critico BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(12) NOT NULL DEFAULT 'RECEBIDO' CHECK (status IN ('RECEBIDO','LIBERADO','REJEITADO')),
    recebido_em TIMESTAMP NOT NULL DEFAULT now(),
    decidido_em TIMESTAMP,
    decidido_por VARCHAR(160),
    motivo VARCHAR(300),
    idpedidoresultado INTEGER
);
CREATE INDEX IF NOT EXISTS ix_labi_resultado_fila ON labi_resultado (unidade, status, recebido_em);
CREATE INDEX IF NOT EXISTS ix_labi_resultado_amostra ON labi_resultado (idamostra);

-- ===== Hemoterapia =====
CREATE TABLE IF NOT EXISTS hemo_bolsa (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    numero VARCHAR(40) NOT NULL,
    produto VARCHAR(12) NOT NULL CHECK (produto IN ('HEMACIAS','PLAQUETAS','PLASMA','CRIO')),
    abo VARCHAR(2) NOT NULL CHECK (abo IN ('A','B','AB','O')),
    rh VARCHAR(1) NOT NULL CHECK (rh IN ('+','-')),
    volume_ml INTEGER,
    validade TIMESTAMP NOT NULL,
    fornecedor VARCHAR(120) NOT NULL,
    temperatura NUMERIC(4,1),
    irradiada BOOLEAN NOT NULL DEFAULT FALSE,
    filtrada BOOLEAN NOT NULL DEFAULT FALSE,
    fenotipo VARCHAR(120),
    status VARCHAR(14) NOT NULL DEFAULT 'DISPONIVEL' CHECK (status IN ('DISPONIVEL','RESERVADA','ENTREGUE','TRANSFUNDIDA','DEVOLVIDA','DESCARTADA')),
    motivo VARCHAR(300),
    recebida_em TIMESTAMP NOT NULL,
    recebida_por VARCHAR(160) NOT NULL,
    UNIQUE (unidade, numero, produto)
);
CREATE TABLE IF NOT EXISTS hemo_requisicao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    produto VARCHAR(12) NOT NULL CHECK (produto IN ('HEMACIAS','PLAQUETAS','PLASMA','CRIO')),
    quantidade INTEGER NOT NULL CHECK (quantidade BETWEEN 1 AND 30),
    modalidade VARCHAR(18) NOT NULL CHECK (modalidade IN ('PROGRAMADA','ROTINA','URGENCIA','EXTREMA_URGENCIA')),
    data_programada TIMESTAMP,
    indicacao VARCHAR(500) NOT NULL,
    hemoglobina NUMERIC(4,1),
    plaquetas INTEGER,
    rni NUMERIC(4,2),
    peso NUMERIC(6,3),
    transfusao_previa BOOLEAN NOT NULL DEFAULT FALSE,
    reacao_previa VARCHAR(300),
    gestante BOOLEAN NOT NULL DEFAULT FALSE,
    abo VARCHAR(2),
    rh VARCHAR(1),
    pai VARCHAR(10) CHECK (pai IN ('NEGATIVA','POSITIVA')),
    amostra_em TIMESTAMP,
    amostra_por VARCHAR(160),
    tipagem_em TIMESTAMP,
    tipagem_por VARCHAR(160),
    status VARCHAR(12) NOT NULL DEFAULT 'ABERTA' CHECK (status IN ('ABERTA','ATENDIDA','CANCELADA')),
    motivo VARCHAR(300),
    solicitado_em TIMESTAMP NOT NULL DEFAULT now(),
    solicitado_por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_hemo_requisicao ON hemo_requisicao (unidade, status);
CREATE INDEX IF NOT EXISTS ix_hemo_requisicao_pac ON hemo_requisicao (idpaciente);
CREATE TABLE IF NOT EXISTS hemo_transfusao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idrequisicao BIGINT NOT NULL REFERENCES hemo_requisicao(id),
    idbolsa BIGINT NOT NULL REFERENCES hemo_bolsa(id),
    compatibilidade VARCHAR(14) NOT NULL CHECK (compatibilidade IN ('COMPATIVEL','INCOMPATIVEL','NAO_REALIZADA','NAO_SE_APLICA')),
    reservada_em TIMESTAMP NOT NULL DEFAULT now(),
    reservada_por VARCHAR(160) NOT NULL,
    entregue_em TIMESTAMP,
    entregue_por VARCHAR(160),
    recebida_por VARCHAR(160),
    inicio TIMESTAMP,
    instalada_por VARCHAR(160),
    conferida_por VARCHAR(160),
    fim TIMESTAMP,
    encerrada_por VARCHAR(160),
    volume_ml INTEGER,
    sinais JSONB NOT NULL DEFAULT '[]',
    status VARCHAR(12) NOT NULL DEFAULT 'RESERVADA' CHECK (status IN ('RESERVADA','ENTREGUE','EM_CURSO','CONCLUIDA','INTERROMPIDA','CANCELADA')),
    justificativa TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_hemo_transfusao_bolsa ON hemo_transfusao (idbolsa) WHERE status <> 'CANCELADA';
CREATE INDEX IF NOT EXISTS ix_hemo_transfusao_req ON hemo_transfusao (idrequisicao);
CREATE TABLE IF NOT EXISTS hemo_reacao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idtransfusao BIGINT NOT NULL REFERENCES hemo_transfusao(id),
    ocorrida_em TIMESTAMP NOT NULL,
    sinais VARCHAR(500) NOT NULL,
    tipo VARCHAR(40) NOT NULL,
    gravidade VARCHAR(10) NOT NULL CHECK (gravidade IN ('LEVE','MODERADA','GRAVE','OBITO')),
    conduta VARCHAR(1000) NOT NULL,
    notivisa VARCHAR(40),
    registrado_em TIMESTAMP NOT NULL DEFAULT now(),
    registrado_por VARCHAR(160) NOT NULL
);

-- ===== Partograma (OMS, Labour Care Guide) =====
CREATE TABLE IF NOT EXISTS parto_trabalho (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    gestacoes INTEGER NOT NULL,
    partos INTEGER NOT NULL,
    ig_semanas INTEGER NOT NULL CHECK (ig_semanas BETWEEN 20 AND 45),
    ig_dias INTEGER NOT NULL DEFAULT 0 CHECK (ig_dias BETWEEN 0 AND 6),
    inicio VARCHAR(12) NOT NULL CHECK (inicio IN ('ESPONTANEO','INDUZIDO')),
    inicio_fase_ativa TIMESTAMP NOT NULL,
    bolsa_rota_em TIMESTAMP,
    riscos VARCHAR(500),
    expulsivo_em TIMESTAMP,
    status VARCHAR(10) NOT NULL DEFAULT 'ATIVO' CHECK (status IN ('ATIVO','ENCERRADO')),
    desfecho VARCHAR(20),
    nascimento_em TIMESTAMP,
    sexo_rn VARCHAR(12),
    peso_rn INTEGER,
    apgar1 INTEGER,
    apgar5 INTEGER,
    perda_sanguinea INTEGER,
    desfecho_obs VARCHAR(1000),
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160) NOT NULL,
    encerrado_em TIMESTAMP,
    encerrado_por VARCHAR(160)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_parto_trabalho_ativo ON parto_trabalho (bam) WHERE status = 'ATIVO';
CREATE TABLE IF NOT EXISTS parto_registro (
    id BIGSERIAL PRIMARY KEY,
    idtrabalho BIGINT NOT NULL REFERENCES parto_trabalho(id),
    momento TIMESTAMP NOT NULL,
    dilatacao NUMERIC(3,1),
    descida INTEGER CHECK (descida BETWEEN 0 AND 5),
    posicao_fetal VARCHAR(1),
    bossa VARCHAR(3),
    moldagem VARCHAR(3),
    fcf INTEGER,
    desaceleracao VARCHAR(1),
    liquido VARCHAR(3),
    contracoes INTEGER,
    duracao INTEGER,
    pulso INTEGER,
    pas INTEGER,
    pad INTEGER,
    temperatura NUMERIC(3,1),
    proteinuria VARCHAR(3),
    cetonuria VARCHAR(4),
    acompanhante BOOLEAN,
    alivio_dor BOOLEAN,
    liquido_oral BOOLEAN,
    postura VARCHAR(2),
    ocitocina VARCHAR(60),
    medicacao VARCHAR(300),
    avaliacao VARCHAR(1000),
    plano VARCHAR(1000),
    alertas JSONB NOT NULL DEFAULT '[]',
    registrado_em TIMESTAMP NOT NULL DEFAULT now(),
    registrado_por VARCHAR(160) NOT NULL,
    anulado_motivo VARCHAR(300),
    anulado_por VARCHAR(160)
);
CREATE INDEX IF NOT EXISTS ix_parto_registro ON parto_registro (idtrabalho, momento);

-- ===== Engenharia clinica =====
CREATE TABLE IF NOT EXISTS engc_equipamento (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idpatrimonio BIGINT,
    tombamento VARCHAR(40) NOT NULL,
    descricao VARCHAR(160) NOT NULL,
    marca VARCHAR(80),
    modelo VARCHAR(80),
    serie VARCHAR(80),
    registro_anvisa VARCHAR(40),
    setor VARCHAR(80),
    criticidade VARCHAR(5) NOT NULL CHECK (criticidade IN ('ALTA','MEDIA','BAIXA')),
    meses_preventiva INTEGER CHECK (meses_preventiva BETWEEN 1 AND 60),
    meses_calibracao INTEGER CHECK (meses_calibracao BETWEEN 1 AND 60),
    ultima_preventiva DATE,
    ultima_calibracao DATE,
    garantia_ate DATE,
    contrato VARCHAR(120),
    em_uso_desde DATE,
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    motivo_inativo VARCHAR(300),
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160),
    UNIQUE (unidade, tombamento)
);
CREATE TABLE IF NOT EXISTS engc_ordem (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idequipamento BIGINT NOT NULL REFERENCES engc_equipamento(id),
    tipo VARCHAR(12) NOT NULL CHECK (tipo IN ('CORRETIVA','PREVENTIVA','CALIBRACAO','SEGURANCA','INSTALACAO','TREINAMENTO')),
    prioridade VARCHAR(8) NOT NULL DEFAULT 'NORMAL' CHECK (prioridade IN ('URGENTE','NORMAL')),
    descricao VARCHAR(1000) NOT NULL,
    parado BOOLEAN NOT NULL DEFAULT FALSE,
    risco_paciente BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(16) NOT NULL DEFAULT 'ABERTA' CHECK (status IN ('ABERTA','EM_ANDAMENTO','AGUARDANDO_PECA','CONCLUIDA','CANCELADA')),
    aberta_em TIMESTAMP NOT NULL DEFAULT now(),
    aberta_por VARCHAR(160) NOT NULL,
    iniciada_em TIMESTAMP,
    tecnico VARCHAR(160),
    concluida_em TIMESTAMP,
    concluida_por VARCHAR(160),
    servico VARCHAR(2000),
    resultado VARCHAR(12) CHECK (resultado IN ('APROVADO','RESTRICAO','REPROVADO')),
    certificado VARCHAR(80),
    custo_pecas NUMERIC(14,2) NOT NULL DEFAULT 0,
    custo_servico NUMERIC(14,2) NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS ix_engc_ordem ON engc_ordem (unidade, status);
CREATE INDEX IF NOT EXISTS ix_engc_ordem_equip ON engc_ordem (idequipamento);

-- ===== Regulacao externa (SISREG, SER, central estadual) =====
CREATE TABLE IF NOT EXISTS regx_solicitacao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    tipo VARCHAR(14) NOT NULL CHECK (tipo IN ('INTERNACAO','TRANSFERENCIA','CONSULTA','EXAME','PROCEDIMENTO')),
    sistema VARCHAR(20) NOT NULL,
    codigo_externo VARCHAR(40),
    procedimento VARCHAR(200) NOT NULL,
    sigtap VARCHAR(10),
    cid VARCHAR(8) NOT NULL,
    prioridade VARCHAR(8) NOT NULL CHECK (prioridade IN ('VERMELHO','AMARELO','VERDE','AZUL')),
    justificativa VARCHAR(2000) NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'A_ENVIAR' CHECK (status IN ('A_ENVIAR','ENVIADA','DEVOLVIDA','AUTORIZADA','AGENDADA','NEGADA','REALIZADA','FALTOU','CANCELADA')),
    agendado_para TIMESTAMP,
    local_execucao VARCHAR(160),
    chave VARCHAR(40),
    atualizado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_regx ON regx_solicitacao (unidade, status);
CREATE UNIQUE INDEX IF NOT EXISTS ux_regx_codigo ON regx_solicitacao (unidade, sistema, codigo_externo) WHERE codigo_externo IS NOT NULL;
CREATE TABLE IF NOT EXISTS regx_evento (
    id BIGSERIAL PRIMARY KEY,
    idsolicitacao BIGINT NOT NULL REFERENCES regx_solicitacao(id),
    status VARCHAR(12) NOT NULL,
    texto VARCHAR(1000),
    em TIMESTAMP NOT NULL DEFAULT now(),
    por VARCHAR(160) NOT NULL
);

-- ===== Custos por centro (custeio por absorcao) =====
CREATE TABLE IF NOT EXISTS custo_centro (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    codigo VARCHAR(20) NOT NULL,
    nome VARCHAR(80) NOT NULL,
    tipo VARCHAR(14) NOT NULL CHECK (tipo IN ('ADMINISTRATIVO','AUXILIAR','FINAL')),
    ordem_rateio INTEGER NOT NULL DEFAULT 1,
    setor_almox VARCHAR(80),
    setor_censo BIGINT,
    unidade_producao VARCHAR(40) NOT NULL DEFAULT 'atendimento',
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE (unidade, codigo)
);
CREATE TABLE IF NOT EXISTS custo_lancamento (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idcentro BIGINT NOT NULL REFERENCES custo_centro(id),
    competencia VARCHAR(7) NOT NULL,
    grupo VARCHAR(14) NOT NULL CHECK (grupo IN ('PESSOAL','MATERIAL','MEDICAMENTO','TERCEIROS','UTILIDADES','MANUTENCAO','OUTROS')),
    descricao VARCHAR(200),
    valor NUMERIC(14,2) NOT NULL,
    lancado_em TIMESTAMP NOT NULL DEFAULT now(),
    lancado_por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_custo_lancamento ON custo_lancamento (unidade, competencia);
CREATE TABLE IF NOT EXISTS custo_producao (
    idcentro BIGINT NOT NULL REFERENCES custo_centro(id),
    competencia VARCHAR(7) NOT NULL,
    quantidade NUMERIC(14,2) NOT NULL CHECK (quantidade >= 0),
    PRIMARY KEY (idcentro, competencia)
);
CREATE TABLE IF NOT EXISTS custo_rateio (
    idorigem BIGINT NOT NULL REFERENCES custo_centro(id),
    iddestino BIGINT NOT NULL REFERENCES custo_centro(id),
    percentual NUMERIC(6,3) NOT NULL CHECK (percentual > 0 AND percentual <= 100),
    PRIMARY KEY (idorigem, iddestino)
);

-- ===== Ouvidoria (Lei 13.460/2017) =====
CREATE TABLE IF NOT EXISTS ouv_manifestacao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    protocolo VARCHAR(20) UNIQUE,
    tipo VARCHAR(12) NOT NULL CHECK (tipo IN ('RECLAMACAO','DENUNCIA','SUGESTAO','ELOGIO','SOLICITACAO')),
    canal VARCHAR(12) NOT NULL CHECK (canal IN ('PRESENCIAL','TELEFONE','EMAIL','URNA','OUVSUS')),
    anonima BOOLEAN NOT NULL DEFAULT FALSE,
    sigilosa BOOLEAN NOT NULL DEFAULT FALSE,
    nome VARCHAR(160),
    contato VARCHAR(160),
    bam INTEGER,
    setor VARCHAR(80),
    assunto VARCHAR(160) NOT NULL,
    relato TEXT NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'RECEBIDA' CHECK (status IN ('RECEBIDA','ENCAMINHADA','RESPONDIDA','ARQUIVADA')),
    prazo DATE NOT NULL,
    prorrogada_motivo VARCHAR(500),
    encaminhada_para VARCHAR(160),
    prazo_area DATE,
    resposta TEXT,
    procedente BOOLEAN,
    satisfacao INTEGER CHECK (satisfacao BETWEEN 1 AND 5),
    recebida_em TIMESTAMP NOT NULL DEFAULT now(),
    recebida_por VARCHAR(160) NOT NULL,
    respondida_em TIMESTAMP,
    respondida_por VARCHAR(160)
);
CREATE INDEX IF NOT EXISTS ix_ouv ON ouv_manifestacao (unidade, status);
CREATE TABLE IF NOT EXISTS ouv_tramite (
    id BIGSERIAL PRIMARY KEY,
    idmanifestacao BIGINT NOT NULL REFERENCES ouv_manifestacao(id),
    texto TEXT NOT NULL,
    em TIMESTAMP NOT NULL DEFAULT now(),
    por VARCHAR(160) NOT NULL
);
CREATE TABLE IF NOT EXISTS ouv_pesquisa (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    nota INTEGER NOT NULL CHECK (nota BETWEEN 0 AND 10),
    setor VARCHAR(80),
    comentario VARCHAR(500),
    em TIMESTAMP NOT NULL DEFAULT now(),
    por VARCHAR(160) NOT NULL
);

-- ===== Lavanderia =====
CREATE TABLE IF NOT EXISTS lav_peca (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    nome VARCHAR(80) NOT NULL,
    total INTEGER NOT NULL DEFAULT 0 CHECK (total >= 0),
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE (unidade, nome)
);
CREATE TABLE IF NOT EXISTS lav_movimento (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    tipo VARCHAR(10) NOT NULL CHECK (tipo IN ('SUJA','LIMPA','RELAVE','BAIXA','COMPRA')),
    setor VARCHAR(80),
    infectante BOOLEAN NOT NULL DEFAULT FALSE,
    peso_kg NUMERIC(10,2) CHECK (peso_kg >= 0),
    idpeca BIGINT REFERENCES lav_peca(id),
    quantidade INTEGER CHECK (quantidade > 0),
    observacao VARCHAR(300),
    em TIMESTAMP NOT NULL,
    por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_lav_movimento ON lav_movimento (unidade, em);

-- ===== Residuos (RDC 222/2018) =====
CREATE TABLE IF NOT EXISTS res_pesagem (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    data DATE NOT NULL,
    setor VARCHAR(80) NOT NULL,
    grupo VARCHAR(12) NOT NULL CHECK (grupo IN ('A1','A2','A3','A4','A5','B','C','D','D_RECICLAVEL','E')),
    peso_kg NUMERIC(10,2) NOT NULL CHECK (peso_kg > 0),
    recipiente VARCHAR(60),
    nao_conforme VARCHAR(300),
    em TIMESTAMP NOT NULL DEFAULT now(),
    por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_res_pesagem ON res_pesagem (unidade, data);
CREATE TABLE IF NOT EXISTS res_coleta (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    data DATE NOT NULL,
    empresa VARCHAR(160) NOT NULL,
    licenca VARCHAR(60),
    licenca_validade DATE,
    mtr VARCHAR(40) NOT NULL,
    grupo VARCHAR(12) NOT NULL,
    peso_kg NUMERIC(10,2) NOT NULL CHECK (peso_kg > 0),
    destino VARCHAR(160) NOT NULL,
    certificado VARCHAR(60),
    em TIMESTAMP NOT NULL DEFAULT now(),
    por VARCHAR(160) NOT NULL,
    UNIQUE (unidade, mtr, grupo)
);

-- ===== Quimioterapia (RDC 220/2004) =====
CREATE TABLE IF NOT EXISTS onco_protocolo (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    nome VARCHAR(80) NOT NULL,
    indicacao VARCHAR(200),
    referencia VARCHAR(300) NOT NULL,
    intervalo_dias INTEGER NOT NULL CHECK (intervalo_dias BETWEEN 1 AND 180),
    ciclos INTEGER NOT NULL CHECK (ciclos BETWEEN 1 AND 60),
    itens JSONB NOT NULL,
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160) NOT NULL,
    aprovado_por VARCHAR(160),
    aprovado_em TIMESTAMP,
    UNIQUE (unidade, nome)
);
CREATE TABLE IF NOT EXISTS onco_plano (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    idprotocolo BIGINT NOT NULL REFERENCES onco_protocolo(id),
    cid VARCHAR(8) NOT NULL,
    estadiamento VARCHAR(40),
    finalidade VARCHAR(20) NOT NULL CHECK (finalidade IN ('CURATIVA','ADJUVANTE','NEOADJUVANTE','PALIATIVA','CONTROLE')),
    ecog INTEGER CHECK (ecog BETWEEN 0 AND 4),
    alergias VARCHAR(300),
    apac VARCHAR(20),
    consentimento BOOLEAN NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'ATIVO' CHECK (status IN ('ATIVO','CONCLUIDO','SUSPENSO')),
    motivo VARCHAR(300),
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160) NOT NULL
);
CREATE TABLE IF NOT EXISTS onco_ciclo (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    idplano BIGINT NOT NULL REFERENCES onco_plano(id),
    numero INTEGER NOT NULL,
    data_d1 DATE NOT NULL,
    peso NUMERIC(6,3) NOT NULL,
    altura NUMERIC(5,1) NOT NULL,
    creatinina NUMERIC(5,2),
    neutrofilos INTEGER,
    plaquetas INTEGER,
    hemoglobina NUMERIC(4,1),
    superficie NUMERIC(4,2) NOT NULL,
    itens JSONB NOT NULL,
    justificativa TEXT,
    status VARCHAR(14) NOT NULL DEFAULT 'PRESCRITO' CHECK (status IN ('PRESCRITO','VALIDADO','PREPARADO','ADMINISTRACAO','CONCLUIDO','CANCELADO')),
    prescrito_em TIMESTAMP NOT NULL DEFAULT now(),
    prescrito_por VARCHAR(160) NOT NULL,
    validado_em TIMESTAMP,
    validado_por VARCHAR(160),
    preparado_em TIMESTAMP,
    preparado_por VARCHAR(160),
    conferido_por VARCHAR(160),
    motivo VARCHAR(300)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_onco_ciclo ON onco_ciclo (idplano, numero) WHERE status <> 'CANCELADO';
CREATE TABLE IF NOT EXISTS onco_administracao (
    id BIGSERIAL PRIMARY KEY,
    idciclo BIGINT NOT NULL REFERENCES onco_ciclo(id),
    farmaco VARCHAR(120) NOT NULL,
    dia INTEGER NOT NULL,
    lote VARCHAR(60),
    acesso VARCHAR(60),
    inicio TIMESTAMP NOT NULL,
    fim TIMESTAMP,
    administrado_por VARCHAR(160) NOT NULL,
    conferido_por VARCHAR(160) NOT NULL,
    intercorrencia VARCHAR(20) CHECK (intercorrencia IN ('NENHUMA','EXTRAVASAMENTO','HIPERSENSIBILIDADE','OUTRA')),
    conduta VARCHAR(1000),
    UNIQUE (idciclo, farmaco, dia)
);

-- ===== Hemodialise (RDC 11/2014) =====
CREATE TABLE IF NOT EXISTS dial_paciente (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    bam INTEGER NOT NULL,
    idpaciente INTEGER NOT NULL,
    paciente VARCHAR(200) NOT NULL,
    tipo VARCHAR(8) NOT NULL CHECK (tipo IN ('AGUDO','CRONICO')),
    acesso VARCHAR(20) NOT NULL CHECK (acesso IN ('FAV','PROTESE','CATETER_LONGO','CATETER_CURTO')),
    acesso_local VARCHAR(80),
    acesso_data DATE,
    peso_seco NUMERIC(6,2),
    turno VARCHAR(20),
    hbsag VARCHAR(12) NOT NULL DEFAULT 'DESCONHECIDO' CHECK (hbsag IN ('NEGATIVO','POSITIVO','DESCONHECIDO')),
    hcv VARCHAR(12) NOT NULL DEFAULT 'DESCONHECIDO' CHECK (hcv IN ('NEGATIVO','POSITIVO','DESCONHECIDO')),
    hiv VARCHAR(12) NOT NULL DEFAULT 'DESCONHECIDO' CHECK (hiv IN ('NEGATIVO','POSITIVO','DESCONHECIDO')),
    sorologia_em DATE,
    ativo BOOLEAN NOT NULL DEFAULT TRUE,
    motivo_saida VARCHAR(300),
    criado_em TIMESTAMP NOT NULL DEFAULT now(),
    criado_por VARCHAR(160) NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_dial_paciente ON dial_paciente (unidade, idpaciente) WHERE ativo;
CREATE TABLE IF NOT EXISTS dial_sessao (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    iddial BIGINT NOT NULL REFERENCES dial_paciente(id),
    maquina VARCHAR(40) NOT NULL,
    minutos_previstos INTEGER NOT NULL CHECK (minutos_previstos BETWEEN 30 AND 1440),
    qb INTEGER,
    qd INTEGER,
    uf_prescrita INTEGER,
    heparina VARCHAR(80),
    dialisador VARCHAR(80) NOT NULL,
    uso_numero INTEGER NOT NULL DEFAULT 1 CHECK (uso_numero >= 1),
    volume_inicial INTEGER,
    volume_atual INTEGER,
    residual_ok BOOLEAN,
    peso_pre NUMERIC(6,2) NOT NULL,
    peso_pos NUMERIC(6,2),
    pas_pre INTEGER,
    pad_pre INTEGER,
    pas_pos INTEGER,
    pad_pos INTEGER,
    ureia_pre NUMERIC(6,1),
    ureia_pos NUMERIC(6,1),
    ktv NUMERIC(4,2),
    urr NUMERIC(5,1),
    inicio TIMESTAMP NOT NULL,
    fim TIMESTAMP,
    monitor JSONB NOT NULL DEFAULT '[]',
    justificativa TEXT,
    observacao VARCHAR(1000),
    status VARCHAR(12) NOT NULL DEFAULT 'EM_CURSO' CHECK (status IN ('EM_CURSO','CONCLUIDA','INTERROMPIDA')),
    iniciada_por VARCHAR(160) NOT NULL,
    encerrada_por VARCHAR(160)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_dial_sessao_curso ON dial_sessao (iddial) WHERE status = 'EM_CURSO';
CREATE INDEX IF NOT EXISTS ix_dial_sessao ON dial_sessao (unidade, inicio);
CREATE TABLE IF NOT EXISTS dial_agua (
    id BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    coletada_em TIMESTAMP NOT NULL,
    tipo VARCHAR(16) NOT NULL CHECK (tipo IN ('DIARIA','MICROBIOLOGICA')),
    ponto VARCHAR(80) NOT NULL,
    cloro NUMERIC(6,3),
    ph NUMERIC(4,2),
    condutividade NUMERIC(8,2),
    bacterias INTEGER,
    endotoxina NUMERIC(8,3),
    coliformes BOOLEAN,
    conforme BOOLEAN NOT NULL,
    conduta VARCHAR(1000),
    por VARCHAR(160) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_dial_agua ON dial_agua (unidade, coletada_em);
