-- Registros de enfermagem a beira do leito: execucao de cuidados aprazados,
-- hemotransfusao e contencao mecanica. Somente inclusao; nada e alterado.
CREATE TABLE IF NOT EXISTS registro_beira_leito (
    id                        BIGSERIAL PRIMARY KEY,
    tipo                      VARCHAR(20)  NOT NULL,
    grupo                     VARCHAR(80)  NOT NULL,
    etapa                     VARCHAR(20)  NOT NULL,
    unidade                   VARCHAR(25)  NOT NULL,
    idbam                     INTEGER      NOT NULL,
    idpaciente                INTEGER,
    dados                     TEXT         NOT NULL,
    registrado_por            VARCHAR(120) NOT NULL,
    registrado_por_matricula  VARCHAR(40)  NOT NULL,
    registrado_em             TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_registro_beira_leito_bam ON registro_beira_leito (idbam, tipo, id);
