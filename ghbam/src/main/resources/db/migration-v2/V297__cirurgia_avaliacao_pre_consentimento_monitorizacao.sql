-- Anestesia documentada na cirurgia: avaliacao pre-anestesica, consentimentos e monitorizacao seriada
-- (Resolucao CFM 2.174/2017). So acrescenta tabelas.

CREATE TABLE IF NOT EXISTS cirurgia_avaliacao_pre (
  idavaliacao    BIGSERIAL PRIMARY KEY,
  idcirurgia     INTEGER NOT NULL UNIQUE,
  asa            VARCHAR(10),
  conclusao      VARCHAR(20),
  dados_json     TEXT,
  assinado       BOOLEAN NOT NULL DEFAULT FALSE,
  assinado_em    TIMESTAMP,
  assinado_por   VARCHAR(160),
  matricula      VARCHAR(40),
  conselho       VARCHAR(40),
  atualizado_em  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS cirurgia_consentimento (
  idconsentimento  BIGSERIAL PRIMARY KEY,
  idcirurgia       INTEGER NOT NULL,
  tipo             VARCHAR(20) NOT NULL,
  situacao         VARCHAR(20) NOT NULL,
  texto            TEXT NOT NULL,
  assinante        VARCHAR(160),
  documento        VARCHAR(30),
  parentesco       VARCHAR(60),
  medico           VARCHAR(160) NOT NULL,
  testemunha       VARCHAR(160),
  assinatura       TEXT,
  motivo           TEXT,
  registrado_em    TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  matricula        VARCHAR(40),
  profissional     VARCHAR(160),
  cancelado_em     TIMESTAMP,
  cancelado_por    VARCHAR(160),
  cancelado_motivo TEXT
);
CREATE INDEX IF NOT EXISTS idx_cirurgia_consentimento ON cirurgia_consentimento (idcirurgia, tipo);

CREATE TABLE IF NOT EXISTS cirurgia_monitorizacao (
  idregistro       BIGSERIAL PRIMARY KEY,
  idcirurgia       INTEGER NOT NULL,
  horario          TIMESTAMP NOT NULL,
  tipo             VARCHAR(20) NOT NULL,
  pas              INTEGER,
  pad              INTEGER,
  fc               INTEGER,
  fr               INTEGER,
  spo2             INTEGER,
  etco2            INTEGER,
  temperatura      NUMERIC(4,1),
  descricao        VARCHAR(200),
  dose             VARCHAR(60),
  via              VARCHAR(40),
  registrado_em    TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  matricula        VARCHAR(40),
  profissional     VARCHAR(160),
  cancelado_em     TIMESTAMP,
  cancelado_por    VARCHAR(160),
  cancelado_motivo TEXT
);
CREATE INDEX IF NOT EXISTS idx_cirurgia_monitorizacao ON cirurgia_monitorizacao (idcirurgia, horario);
