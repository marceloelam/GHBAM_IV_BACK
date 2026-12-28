-- CCIH: vigilancia de infeccao de sitio cirurgico (ISC) apos a alta.
-- Criterios Diagnosticos de IRAS (ANVISA): ISC ate 30 dias da cirurgia, ou ate 90 dias
-- quando ha implante (incisional profunda e orgao/cavidade). Busca ativa por contato.

-- Uma linha por cirurgia encerrada no centro cirurgico (cirurgia_agendamento status ENCERRADA).
CREATE TABLE IF NOT EXISTS ccih_isc_vigilancia (
  id            BIGSERIAL PRIMARY KEY,
  unidade       VARCHAR(25)  NOT NULL,
  idcirurgia    INTEGER      NOT NULL,
  numero        VARCHAR(30),
  idbam         INTEGER,
  idpaciente    INTEGER,
  nomepaciente  VARCHAR(80),
  data_cirurgia DATE         NOT NULL,
  procedimento  VARCHAR(200),
  categoria     VARCHAR(40)  NOT NULL,
  implante      BOOLEAN      NOT NULL DEFAULT FALSE,
  prazo_dias    INTEGER      NOT NULL,
  situacao      VARCHAR(30)  NOT NULL DEFAULT 'EM_VIGILANCIA',
  caso_id       BIGINT,
  encerrada_em  TIMESTAMP,
  encerrada_por VARCHAR(120),
  motivo        VARCHAR(500),
  criado_em     TIMESTAMP    NOT NULL,
  CONSTRAINT uk_ccih_isc_vigilancia UNIQUE (idcirurgia)
);
CREATE INDEX IF NOT EXISTS idx_ccih_isc_vig_unidade ON ccih_isc_vigilancia (unidade, data_cirurgia);
CREATE INDEX IF NOT EXISTS idx_ccih_isc_vig_situacao ON ccih_isc_vigilancia (unidade, situacao);

-- Cada tentativa de contato (telefone, retorno, visita...) e o que foi perguntado.
CREATE TABLE IF NOT EXISTS ccih_isc_contato (
  id              BIGSERIAL PRIMARY KEY,
  vigilancia_id   BIGINT       NOT NULL REFERENCES ccih_isc_vigilancia (id),
  data            DATE         NOT NULL,
  meio            VARCHAR(30)  NOT NULL,
  resultado       VARCHAR(30)  NOT NULL,
  sinais          VARCHAR(300),
  observacao      VARCHAR(1000),
  registrado_por  VARCHAR(120) NOT NULL,
  registrado_por_matricula VARCHAR(40) NOT NULL,
  registrado_em   TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ccih_isc_contato_vig ON ccih_isc_contato (vigilancia_id);
