-- A decisao da vigilancia passa a valer tambem para atendimento do G-PEC. Coluna propria, porque o id do G-PEC
-- pode coincidir com um BAM. Cada linha e de um BAM ou de um atendimento do G-PEC, nunca dos dois.
ALTER TABLE vigilancia_caso_classificacao ADD COLUMN IF NOT EXISTS id_aps_atendimento BIGINT;
ALTER TABLE vigilancia_caso_classificacao ALTER COLUMN idbam DROP NOT NULL;
ALTER TABLE vigilancia_caso_classificacao DROP CONSTRAINT IF EXISTS ck_vigilancia_caso_origem;
ALTER TABLE vigilancia_caso_classificacao ADD CONSTRAINT ck_vigilancia_caso_origem
    CHECK ((idbam IS NULL) <> (id_aps_atendimento IS NULL));

CREATE INDEX IF NOT EXISTS idx_vigilancia_caso_regra_gpec
    ON vigilancia_caso_classificacao (regra_id, id_aps_atendimento, id DESC) WHERE id_aps_atendimento IS NOT NULL;
