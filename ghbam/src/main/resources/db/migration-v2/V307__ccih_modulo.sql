-- Modulo da CCIH (Portaria MS 2.616/1998): casos de IRAS, precaucoes e
-- isolamentos, e liberacao de antimicrobiano de uso restrito.
-- Nada e apagado: descarte, encerramento e decisao ficam no historico.

CREATE TABLE IF NOT EXISTS ccih_caso (
    id                      BIGSERIAL PRIMARY KEY,
    unidade                 VARCHAR(25)  NOT NULL,
    idbam                   INTEGER      NOT NULL,
    idpaciente              INTEGER,
    setor                   VARCHAR(120),
    leito                   VARCHAR(80),
    sitio                   VARCHAR(30)  NOT NULL,
    criterio                VARCHAR(20)  NOT NULL,
    data_diagnostico        DATE         NOT NULL,
    microrganismo           VARCHAR(120),
    perfil_resistencia      VARCHAR(40),
    material                VARCHAR(80),
    descricao               VARCHAR(2000),
    status                  VARCHAR(20)  NOT NULL,
    notificado_por          VARCHAR(120) NOT NULL,
    notificado_por_matricula VARCHAR(40) NOT NULL,
    notificado_em           TIMESTAMP    NOT NULL,
    avaliado_por            VARCHAR(120),
    avaliado_por_matricula  VARCHAR(40),
    avaliado_em             TIMESTAMP,
    motivo_descarte         VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_ccih_caso_unidade_data ON ccih_caso (unidade, data_diagnostico);
CREATE INDEX IF NOT EXISTS idx_ccih_caso_bam ON ccih_caso (idbam);

CREATE TABLE IF NOT EXISTS ccih_isolamento (
    id                      BIGSERIAL PRIMARY KEY,
    unidade                 VARCHAR(25)  NOT NULL,
    idbam                   INTEGER      NOT NULL,
    idpaciente              INTEGER,
    setor                   VARCHAR(120),
    leito                   VARCHAR(80),
    tipo                    VARCHAR(30)  NOT NULL,
    motivo                  VARCHAR(500) NOT NULL,
    microrganismo           VARCHAR(120),
    iniciado_em             TIMESTAMP    NOT NULL,
    iniciado_por            VARCHAR(120) NOT NULL,
    iniciado_por_matricula  VARCHAR(40)  NOT NULL,
    encerrado_em            TIMESTAMP,
    encerrado_por           VARCHAR(120),
    encerrado_por_matricula VARCHAR(40),
    motivo_encerramento     VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_ccih_isolamento_bam ON ccih_isolamento (idbam);
CREATE INDEX IF NOT EXISTS idx_ccih_isolamento_ativos
    ON ccih_isolamento (unidade) WHERE encerrado_em IS NULL;

CREATE TABLE IF NOT EXISTS ccih_antimicrobiano (
    id                      BIGSERIAL PRIMARY KEY,
    unidade                 VARCHAR(25)  NOT NULL,
    idbam                   INTEGER      NOT NULL,
    idpaciente              INTEGER,
    setor                   VARCHAR(120),
    leito                   VARCHAR(80),
    medicamento             VARCHAR(200) NOT NULL,
    dose                    VARCHAR(80),
    via                     VARCHAR(30),
    frequencia              VARCHAR(80),
    indicacao               VARCHAR(30)  NOT NULL,
    cultura_colhida         BOOLEAN      NOT NULL DEFAULT false,
    justificativa           VARCHAR(2000) NOT NULL,
    dias_solicitados        INTEGER      NOT NULL,
    status                  VARCHAR(20)  NOT NULL,
    solicitado_por          VARCHAR(120) NOT NULL,
    solicitado_por_matricula VARCHAR(40) NOT NULL,
    solicitado_em           TIMESTAMP    NOT NULL,
    dias_liberados          INTEGER,
    liberado_ate            DATE,
    parecer                 VARCHAR(2000),
    avaliado_por            VARCHAR(120),
    avaliado_por_matricula  VARCHAR(40),
    avaliado_em             TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_ccih_atm_bam ON ccih_antimicrobiano (idbam);
CREATE INDEX IF NOT EXISTS idx_ccih_atm_unidade_status ON ccih_antimicrobiano (unidade, status);
