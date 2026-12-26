-- Exposicao epidemiologica perguntada na triagem: viagem nos ultimos 14 dias, contato com caso e contato com animal/enchente.
-- Opcional para o profissional. So insercao: a ultima linha do BAM vale, as anteriores ficam como historico.
-- texto_busca entra no texto que as regras da vigilancia leem (viagem e animal); a doenca do contato fica fora
-- dele de proposito, porque o nome da doenca contaria como hipotese registrada.
CREATE TABLE IF NOT EXISTS triagem_exposicao (
    id                    BIGSERIAL PRIMARY KEY,
    idbam                 INTEGER      NOT NULL,
    idpaciente            INTEGER,
    unidade               VARCHAR(80),
    viagem                VARCHAR(15)  NOT NULL DEFAULT 'NAO_PERGUNTADO',
    viagem_local          VARCHAR(200),
    contato_caso          VARCHAR(15)  NOT NULL DEFAULT 'NAO_PERGUNTADO',
    contato_caso_doenca   VARCHAR(200),
    exposicao_animal      VARCHAR(15)  NOT NULL DEFAULT 'NAO_PERGUNTADO',
    exposicao_animal_qual VARCHAR(200),
    texto_busca           TEXT,
    matricula             VARCHAR(30),
    profissional          VARCHAR(150),
    criado_em             TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS ix_triagem_exposicao_bam ON triagem_exposicao (idbam, id DESC);
