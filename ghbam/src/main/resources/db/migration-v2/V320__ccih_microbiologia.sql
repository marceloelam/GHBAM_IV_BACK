-- Microbiologia da CCIH: culturas e antibiogramas lançados pela CCIH (o laboratório ainda entrega
-- laudo em PDF, sem LIS integrado). Alimenta o antibiograma cumulativo da unidade, a sugestão de
-- perfil multirresistente e o alerta de hemocultura hospitalar sem caso de IRAS.
-- Nada é apagado: cultura lançada por engano é anulada com motivo.

CREATE TABLE IF NOT EXISTS ccih_cultura (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    idbam                    INTEGER       NOT NULL,
    idpaciente               INTEGER       NOT NULL,
    setor                    VARCHAR(120),
    data_coleta              DATE          NOT NULL,
    data_resultado           DATE,
    material                 VARCHAR(30)   NOT NULL,
    resultado                VARCHAR(20)   NOT NULL CHECK (resultado IN ('POSITIVO', 'NEGATIVO')),
    microrganismo            VARCHAR(120),
    contaminante             BOOLEAN       NOT NULL DEFAULT FALSE,
    perfil                   VARCHAR(20),
    aquisicao                VARCHAR(20),
    laboratorio              VARCHAR(120),
    observacao               VARCHAR(500),
    criado_em                TIMESTAMP     NOT NULL,
    criado_por               VARCHAR(120)  NOT NULL,
    criado_por_matricula     VARCHAR(40)   NOT NULL,
    anulado_em               TIMESTAMP,
    anulado_por              VARCHAR(120),
    anulado_por_matricula    VARCHAR(40),
    motivo_anulacao          VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_ccih_cultura_unidade ON ccih_cultura (unidade, data_coleta DESC);
CREATE INDEX IF NOT EXISTS idx_ccih_cultura_paciente ON ccih_cultura (idpaciente);

CREATE TABLE IF NOT EXISTS ccih_cultura_teste (
    id                       BIGSERIAL PRIMARY KEY,
    cultura_id               BIGINT        NOT NULL REFERENCES ccih_cultura (id),
    antimicrobiano           VARCHAR(60)   NOT NULL,
    resultado                VARCHAR(1)    NOT NULL CHECK (resultado IN ('S', 'I', 'R'))
);
CREATE INDEX IF NOT EXISTS idx_ccih_cultura_teste_cultura ON ccih_cultura_teste (cultura_id);
