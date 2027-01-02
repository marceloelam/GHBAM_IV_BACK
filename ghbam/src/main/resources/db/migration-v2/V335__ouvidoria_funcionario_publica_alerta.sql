-- Ouvidoria: manifestacao pelo funcionario (SISTEMA) e pela pagina publica (PORTAL), chave de acompanhamento e alerta. Aditiva.
ALTER TABLE servidor2 ADD COLUMN IF NOT EXISTS pouvidorianotifica BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE ouv_manifestacao ADD COLUMN IF NOT EXISTS matricula VARCHAR(40);
ALTER TABLE ouv_manifestacao ADD COLUMN IF NOT EXISTS chave_hash VARCHAR(64);
-- So amplia a lista de canais aceitos.
ALTER TABLE ouv_manifestacao DROP CONSTRAINT IF EXISTS ouv_manifestacao_canal_check;
ALTER TABLE ouv_manifestacao ADD CONSTRAINT ouv_manifestacao_canal_check CHECK (canal IN ('PRESENCIAL','TELEFONE','EMAIL','URNA','OUVSUS','SISTEMA','PORTAL'));
CREATE INDEX IF NOT EXISTS ix_ouv_matricula ON ouv_manifestacao (matricula) WHERE matricula IS NOT NULL;
CREATE TABLE IF NOT EXISTS ouv_ciencia (
    id BIGSERIAL PRIMARY KEY,
    idmanifestacao BIGINT NOT NULL REFERENCES ouv_manifestacao(id),
    matricula VARCHAR(40) NOT NULL,
    motivo VARCHAR(10) NOT NULL,
    em TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_ouv_ciencia ON ouv_ciencia (idmanifestacao, matricula);
