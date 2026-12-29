-- Investigacao de surto da CCIH (servico de saude), separada do surto comunitario da vigilancia
-- (vigilancia_surto, V241). Quem declara surto e a CCIH, nunca o sistema: o alerta so sugere.
-- Nada e apagado: caso removido fica marcado, e o historico (evento) so recebe INSERT.

CREATE TABLE IF NOT EXISTS ccih_surto (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    titulo                   VARCHAR(160)  NOT NULL,
    agente                   VARCHAR(120)  NOT NULL,
    perfil                   VARCHAR(20),
    setores                  VARCHAR(300),
    definicao_caso           VARCHAR(1000) NOT NULL,
    origem                   VARCHAR(20)   NOT NULL,
    status                   VARCHAR(20)   NOT NULL CHECK (status IN ('EM_INVESTIGACAO', 'CONFIRMADO', 'DESCARTADO', 'ENCERRADO')),
    aberto_em                TIMESTAMP     NOT NULL,
    aberto_por               VARCHAR(120)  NOT NULL,
    aberto_por_matricula     VARCHAR(40)   NOT NULL,
    concluido_em             TIMESTAMP,
    conclusao                VARCHAR(1000),
    notificado_em            DATE,
    notificado_orgao         VARCHAR(120),
    notificado_protocolo     VARCHAR(80)
);
CREATE INDEX IF NOT EXISTS idx_ccih_surto_unidade ON ccih_surto (unidade, id DESC);

CREATE TABLE IF NOT EXISTS ccih_surto_caso (
    id                       BIGSERIAL PRIMARY KEY,
    surto_id                 BIGINT        NOT NULL REFERENCES ccih_surto (id),
    idbam                    INTEGER       NOT NULL,
    idpaciente               INTEGER,
    tipo                     VARCHAR(20)   NOT NULL,
    classificacao            VARCHAR(20)   NOT NULL,
    data_caso                DATE          NOT NULL,
    setor                    VARCHAR(120),
    microrganismo            VARCHAR(120),
    material                 VARCHAR(120),
    ccih_caso_id             BIGINT,
    ccih_colonizacao_id      BIGINT,
    vinculado_em             TIMESTAMP     NOT NULL,
    vinculado_por            VARCHAR(120)  NOT NULL,
    vinculado_por_matricula  VARCHAR(40)   NOT NULL,
    removido_em              TIMESTAMP,
    removido_por_matricula   VARCHAR(40),
    motivo_remocao           VARCHAR(500)
);
-- Um paciente aparece uma vez por surto enquanto o vinculo estiver ativo.
CREATE UNIQUE INDEX IF NOT EXISTS uq_ccih_surto_caso_ativo
    ON ccih_surto_caso (surto_id, idpaciente) WHERE removido_em IS NULL;
CREATE INDEX IF NOT EXISTS idx_ccih_surto_caso_surto ON ccih_surto_caso (surto_id);

CREATE TABLE IF NOT EXISTS ccih_surto_evento (
    id                       BIGSERIAL PRIMARY KEY,
    surto_id                 BIGINT        NOT NULL REFERENCES ccih_surto (id),
    tipo                     VARCHAR(30)   NOT NULL,
    medida                   VARCHAR(30),
    descricao                VARCHAR(2000) NOT NULL,
    criado_em                TIMESTAMP     NOT NULL,
    criado_por               VARCHAR(120)  NOT NULL,
    criado_por_matricula     VARCHAR(40)   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ccih_surto_evento_surto ON ccih_surto_evento (surto_id, id);
