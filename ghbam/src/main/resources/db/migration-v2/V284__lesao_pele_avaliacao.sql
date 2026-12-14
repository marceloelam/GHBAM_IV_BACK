-- Feridas e lesao por pressao. Cada avaliacao e uma linha nova; as linhas de uma
-- mesma ferida compartilham a coluna lesao. Nada e alterado nem apagado.
CREATE TABLE IF NOT EXISTS lesao_pele_avaliacao (
    id                      BIGSERIAL PRIMARY KEY,
    lesao                   VARCHAR(36)  NOT NULL,
    unidade                 VARCHAR(25)  NOT NULL,
    idbam                   INTEGER      NOT NULL,
    idpaciente              INTEGER,
    tipo                    VARCHAR(30)  NOT NULL,
    local_corpo             VARCHAR(80)  NOT NULL,
    presente_admissao       BOOLEAN      NOT NULL DEFAULT false,
    estagio                 VARCHAR(30),
    comprimento_cm          NUMERIC(5,1),
    largura_cm              NUMERIC(5,1),
    profundidade_cm         NUMERIC(5,1),
    cobertura               VARCHAR(120),
    observacao              VARCHAR(1000),
    resolvida               BOOLEAN      NOT NULL DEFAULT false,
    avaliado_por            VARCHAR(120) NOT NULL,
    avaliado_por_matricula  VARCHAR(40)  NOT NULL,
    avaliado_em             TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_lesao_pele_bam ON lesao_pele_avaliacao (idbam, lesao, id);
