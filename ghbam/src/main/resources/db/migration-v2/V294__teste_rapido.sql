-- Teste rapido feito na unidade durante o atendimento. Nunca e apagado: erro de digitacao e cancelado com motivo.
-- Reagente vira evidencia para a vigilancia, que continua decidindo sobre o caso.
CREATE TABLE IF NOT EXISTS teste_rapido (
    id                  BIGSERIAL PRIMARY KEY,
    idbam               INTEGER      NOT NULL,
    idpaciente          INTEGER,
    unidade             VARCHAR(60)  NOT NULL,
    teste               VARCHAR(80)  NOT NULL,
    resultado           VARCHAR(20)  NOT NULL CHECK (resultado IN ('REAGENTE', 'NAO_REAGENTE', 'INVALIDO')),
    realizado_em        DATE         NOT NULL,
    lote                VARCHAR(40)  NOT NULL DEFAULT '',
    matricula           VARCHAR(30)  NOT NULL,
    profissional        VARCHAR(200) NOT NULL DEFAULT '',
    criado_em           TIMESTAMP    NOT NULL DEFAULT now(),
    cancelado_em        TIMESTAMP,
    cancelado_por       VARCHAR(200),
    motivo_cancelamento TEXT
);

CREATE INDEX IF NOT EXISTS idx_teste_rapido_bam ON teste_rapido (idbam);
