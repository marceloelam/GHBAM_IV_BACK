-- Centro cirurgico: preparo pre-operatorio, recuperacao pos-anestesica (SRPA), cartao de preferencia
-- do cirurgiao e trilha de tudo o que foi feito em cada cirurgia. So acrescenta tabelas.

CREATE TABLE IF NOT EXISTS cirurgia_evento (
  idevento       BIGSERIAL PRIMARY KEY,
  idcirurgia     INTEGER,
  idespera       INTEGER,
  idpaciente     INTEGER,
  nomepaciente   VARCHAR(160),
  unidade        VARCHAR(25),
  acao           VARCHAR(80)  NOT NULL,
  detalhes       TEXT,
  justificativa  TEXT,
  matricula      VARCHAR(40),
  profissional   VARCHAR(160),
  cargo          VARCHAR(80),
  registrado_em  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_cirurgia_evento_cirurgia ON cirurgia_evento (idcirurgia, idevento);
CREATE INDEX IF NOT EXISTS idx_cirurgia_evento_paciente ON cirurgia_evento (idpaciente);

CREATE TABLE IF NOT EXISTS cirurgia_preparo (
  idpreparo            BIGSERIAL PRIMARY KEY,
  idcirurgia           INTEGER NOT NULL UNIQUE,
  itens_json           TEXT,
  ultimo_alimento_em   TIMESTAMP,
  ultimo_alimento_tipo VARCHAR(20),
  ultimo_liquido_em    TIMESTAMP,
  antibiotico_indicado BOOLEAN,
  antibiotico_nome     VARCHAR(120),
  antibiotico_em       TIMESTAMP,
  leito_uti            VARCHAR(60),
  observacao           TEXT,
  atualizado_em        TIMESTAMP,
  usuario_registro     VARCHAR(40)
);

CREATE TABLE IF NOT EXISTS cirurgia_srpa (
  idsrpa            BIGSERIAL PRIMARY KEY,
  idcirurgia        INTEGER NOT NULL UNIQUE,
  unidade           VARCHAR(25),
  leito             VARCHAR(40),
  entrada_em        TIMESTAMP NOT NULL,
  saida_em          TIMESTAMP,
  destino           VARCHAR(30),
  alta_por          VARCHAR(160),
  alta_matricula    VARCHAR(40),
  alta_conselho     VARCHAR(40),
  justificativa     TEXT,
  orientacoes       TEXT,
  usuario_registro  VARCHAR(40)
);
CREATE INDEX IF NOT EXISTS idx_cirurgia_srpa_aberta ON cirurgia_srpa (unidade) WHERE saida_em IS NULL;

CREATE TABLE IF NOT EXISTS cirurgia_srpa_avaliacao (
  idavaliacao    BIGSERIAL PRIMARY KEY,
  idcirurgia     INTEGER NOT NULL,
  atividade      INTEGER NOT NULL CHECK (atividade BETWEEN 0 AND 2),
  respiracao     INTEGER NOT NULL CHECK (respiracao BETWEEN 0 AND 2),
  circulacao     INTEGER NOT NULL CHECK (circulacao BETWEEN 0 AND 2),
  consciencia    INTEGER NOT NULL CHECK (consciencia BETWEEN 0 AND 2),
  saturacao      INTEGER NOT NULL CHECK (saturacao BETWEEN 0 AND 2),
  aldrete        INTEGER NOT NULL CHECK (aldrete BETWEEN 0 AND 10),
  dor            INTEGER CHECK (dor BETWEEN 0 AND 10),
  pa             VARCHAR(10),
  fc             INTEGER,
  fr             INTEGER,
  spo2           INTEGER,
  temperatura    NUMERIC(4,1),
  nausea         BOOLEAN NOT NULL DEFAULT FALSE,
  sangramento    BOOLEAN NOT NULL DEFAULT FALSE,
  observacao     TEXT,
  registrado_em  TIMESTAMP NOT NULL,
  matricula      VARCHAR(40),
  profissional   VARCHAR(160)
);
CREATE INDEX IF NOT EXISTS idx_cirurgia_srpa_aval ON cirurgia_srpa_avaliacao (idcirurgia, idavaliacao);

CREATE TABLE IF NOT EXISTS cirurgia_cartao_preferencia (
  idcartao               BIGSERIAL PRIMARY KEY,
  unidade                VARCHAR(25)  NOT NULL,
  cirurgiao              VARCHAR(80)  NOT NULL DEFAULT '',
  procedimento_codigo    VARCHAR(15)  NOT NULL,
  procedimento_descricao VARCHAR(200) NOT NULL,
  posicao                VARCHAR(120),
  caixas                 TEXT,
  materiais              TEXT,
  equipamentos           TEXT,
  antibiotico            VARCHAR(120),
  duracao_min            INTEGER,
  observacao             TEXT,
  ativo                  BOOLEAN NOT NULL DEFAULT TRUE,
  atualizado_em          TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  usuario_registro       VARCHAR(40)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_cirurgia_cartao
  ON cirurgia_cartao_preferencia (unidade, cirurgiao, procedimento_codigo) WHERE ativo;
