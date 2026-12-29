-- CCIH: triagem eletronica de IRAS. Guarda a decisao da CCIH sobre um paciente sugerido
-- (descartado como "sem IRAS"); o paciente volta a aparecer se surgir gatilho novo depois. So tabela nova.

CREATE TABLE IF NOT EXISTS ccih_triagem_revisao (
    id                     BIGSERIAL PRIMARY KEY,
    unidade                VARCHAR(25)  NOT NULL,
    idbam                  INTEGER      NOT NULL,
    decisao                VARCHAR(20)  NOT NULL,
    motivo                 VARCHAR(500) NOT NULL,
    revisado_por           VARCHAR(120) NOT NULL,
    revisado_por_matricula VARCHAR(40)  NOT NULL,
    revisado_em            TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_ccih_triagem_revisao_bam ON ccih_triagem_revisao (unidade, idbam, revisado_em);
