-- CCIH: higiene das maos. Observacao direta (OMS, 5 momentos) e consumo de preparacao alcoolica por setor/mes.
-- O paciente-dia vem do censo da CCIH (ccih_censo_diario); aqui ficam so as observacoes e o consumo lancado.
CREATE TABLE IF NOT EXISTS ccih_higiene_observacao (
  id                   BIGSERIAL PRIMARY KEY,
  unidade              VARCHAR(25)  NOT NULL,
  setor                VARCHAR(60)  NOT NULL,
  data                 DATE         NOT NULL,
  duracao_min          INTEGER,
  observacao           TEXT,
  observador           VARCHAR(120),
  observador_matricula VARCHAR(40),
  registrado_em        TIMESTAMP    NOT NULL,
  ativo                BOOLEAN      NOT NULL DEFAULT TRUE,
  excluido_por         VARCHAR(40),
  excluido_em          TIMESTAMP,
  motivo_exclusao      TEXT
);
CREATE INDEX IF NOT EXISTS ix_ccih_higiene_obs_periodo ON ccih_higiene_observacao (unidade, data);

CREATE TABLE IF NOT EXISTS ccih_higiene_oportunidade (
  id             BIGSERIAL PRIMARY KEY,
  observacao_id  BIGINT      NOT NULL REFERENCES ccih_higiene_observacao (id),
  categoria      VARCHAR(30) NOT NULL,
  momento        SMALLINT    NOT NULL,
  acao           VARCHAR(20) NOT NULL,
  luvas          BOOLEAN     NOT NULL DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS ix_ccih_higiene_oport_obs ON ccih_higiene_oportunidade (observacao_id);

CREATE TABLE IF NOT EXISTS ccih_higiene_consumo (
  id                       BIGSERIAL PRIMARY KEY,
  unidade                  VARCHAR(25)   NOT NULL,
  setor                    VARCHAR(60)   NOT NULL,
  competencia              VARCHAR(7)    NOT NULL,
  ml                       NUMERIC(12,1) NOT NULL,
  origem                   VARCHAR(20)   NOT NULL DEFAULT 'MANUAL',
  observacao               TEXT,
  registrado_por           VARCHAR(120),
  registrado_por_matricula VARCHAR(40),
  registrado_em            TIMESTAMP     NOT NULL,
  CONSTRAINT uq_ccih_higiene_consumo UNIQUE (unidade, setor, competencia)
);
