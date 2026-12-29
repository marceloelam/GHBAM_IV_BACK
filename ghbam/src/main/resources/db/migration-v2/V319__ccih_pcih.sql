-- PCIH - Programa de Controle de Infeccao Hospitalar (Portaria MS 2.616/1998): composicao da CCIH
-- (membros consultores e executores), plano anual de acoes e reunioes com ata. Tudo por unidade.
-- Nada e apagado: membro sai com data de desligamento, acao cancelada fica com justificativa e
-- ata registrada nao se altera.

CREATE TABLE IF NOT EXISTS ccih_pcih_membro (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    nome                     VARCHAR(160)  NOT NULL,
    matricula                VARCHAR(40),
    categoria                VARCHAR(20)   NOT NULL,
    funcao                   VARCHAR(20)   NOT NULL CHECK (funcao IN ('CONSULTOR', 'EXECUTOR')),
    papel                    VARCHAR(20)   NOT NULL,
    carga_horaria            INTEGER,
    ato_nomeacao             VARCHAR(160),
    inicio                   DATE          NOT NULL,
    fim                      DATE,
    motivo_fim               VARCHAR(500),
    criado_em                TIMESTAMP     NOT NULL,
    criado_por               VARCHAR(120)  NOT NULL,
    criado_por_matricula     VARCHAR(40)   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ccih_pcih_membro_unidade ON ccih_pcih_membro (unidade, fim);

CREATE TABLE IF NOT EXISTS ccih_pcih_acao (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    ano                      INTEGER       NOT NULL,
    eixo                     VARCHAR(20)   NOT NULL,
    titulo                   VARCHAR(200)  NOT NULL,
    meta                     VARCHAR(500),
    responsavel              VARCHAR(160)  NOT NULL,
    prazo                    DATE          NOT NULL,
    status                   VARCHAR(20)   NOT NULL CHECK (status IN ('PLANEJADA', 'EM_ANDAMENTO', 'CONCLUIDA', 'CANCELADA')),
    resultado                VARCHAR(1000),
    criado_em                TIMESTAMP     NOT NULL,
    criado_por               VARCHAR(120)  NOT NULL,
    criado_por_matricula     VARCHAR(40)   NOT NULL,
    atualizado_em            TIMESTAMP,
    atualizado_por           VARCHAR(120),
    atualizado_por_matricula VARCHAR(40)
);
CREATE INDEX IF NOT EXISTS idx_ccih_pcih_acao_unidade ON ccih_pcih_acao (unidade, ano);

CREATE TABLE IF NOT EXISTS ccih_pcih_reuniao (
    id                       BIGSERIAL PRIMARY KEY,
    unidade                  VARCHAR(25)   NOT NULL,
    data                     DATE          NOT NULL,
    tipo                     VARCHAR(20)   NOT NULL CHECK (tipo IN ('ORDINARIA', 'EXTRAORDINARIA')),
    participantes            VARCHAR(1000) NOT NULL,
    pauta                    VARCHAR(2000) NOT NULL,
    deliberacoes             VARCHAR(4000) NOT NULL,
    criado_em                TIMESTAMP     NOT NULL,
    criado_por               VARCHAR(120)  NOT NULL,
    criado_por_matricula     VARCHAR(40)   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ccih_pcih_reuniao_unidade ON ccih_pcih_reuniao (unidade, data DESC);
