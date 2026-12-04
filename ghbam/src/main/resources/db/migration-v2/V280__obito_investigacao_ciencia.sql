-- Ciencia da vigilancia sobre obito com investigacao obrigatoria (materno, mulher em idade
-- fertil, infantil). A lista em si e calculada a partir dos obitos; aqui so fica quem viu e quando.
-- Somente cria tabela nova: nao altera nenhuma existente.
CREATE TABLE IF NOT EXISTS obito_investigacao_ciencia (
    id          SERIAL PRIMARY KEY,
    unidade     VARCHAR(80)  NOT NULL,
    bam         VARCHAR(15)  NOT NULL,
    tipo        VARCHAR(30),
    ciente_por  VARCHAR(160) NOT NULL,
    ciente_em   TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uq_obito_investigacao_ciencia UNIQUE (unidade, bam)
);
