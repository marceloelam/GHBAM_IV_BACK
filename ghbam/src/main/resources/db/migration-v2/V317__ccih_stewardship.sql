-- CCIH: stewardship de antimicrobianos (auditoria prospectiva com retorno ao prescritor).
-- Cada linha e um parecer da CCIH sobre um antimicrobiano em uso no BAM, com o desfecho
-- (aceita / nao aceita). Nao se apaga: o desfecho e que muda.
CREATE TABLE IF NOT EXISTS ccih_stewardship_intervencao (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    idbam                    INTEGER       NOT NULL,
    idpaciente               INTEGER,
    setor                    VARCHAR(120),
    antimicrobiano           VARCHAR(40)   NOT NULL,
    dia_terapia              INTEGER,
    tipo                     VARCHAR(30)   NOT NULL,
    recomendacao             VARCHAR(1000),
    registrado_em            TIMESTAMP     NOT NULL,
    registrado_por           VARCHAR(120)  NOT NULL,
    registrado_por_matricula VARCHAR(40)   NOT NULL,
    desfecho                 VARCHAR(20)   NOT NULL,
    desfecho_em              TIMESTAMP,
    desfecho_por             VARCHAR(120),
    desfecho_por_matricula   VARCHAR(40),
    desfecho_obs             VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_ccih_stewardship_bam ON ccih_stewardship_intervencao (idbam);
CREATE INDEX IF NOT EXISTS idx_ccih_stewardship_unidade_data ON ccih_stewardship_intervencao (unidade, registrado_em);
