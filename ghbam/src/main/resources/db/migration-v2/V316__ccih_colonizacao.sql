-- CCIH: marcacao permanente de paciente colonizado/infectado por multirresistente.
-- Fica no paciente (nao no BAM): na reinternacao o alerta aparece na recepcao, no NIR e na
-- prescricao, e a precaucao de contato abre sozinha. Nunca se apaga: descolonizar so encerra.
CREATE TABLE IF NOT EXISTS ccih_colonizacao (
    id                       BIGSERIAL PRIMARY KEY,
    idpaciente               INTEGER      NOT NULL,
    unidade                  VARCHAR(25)  NOT NULL,
    idbam                    INTEGER,
    perfil                   VARCHAR(30)  NOT NULL,
    microrganismo            VARCHAR(120),
    material                 VARCHAR(120),
    identificado_em          DATE         NOT NULL,
    observacao               VARCHAR(500),
    registrado_em            TIMESTAMP    NOT NULL,
    registrado_por           VARCHAR(120) NOT NULL,
    registrado_por_matricula VARCHAR(40)  NOT NULL,
    encerrado_em             TIMESTAMP,
    encerrado_por            VARCHAR(120),
    encerrado_por_matricula  VARCHAR(40),
    motivo_encerramento      VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_ccih_colonizacao_paciente ON ccih_colonizacao (idpaciente);
CREATE UNIQUE INDEX IF NOT EXISTS uq_ccih_colonizacao_ativa
    ON ccih_colonizacao (idpaciente, perfil) WHERE encerrado_em IS NULL;
