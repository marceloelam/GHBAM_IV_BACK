-- CCIH: notificacao mensal a ANVISA (NT GVIMS/GGTES/DIRE3/ANVISA 01/2026 e 02/2026).
-- So tabelas novas; nada existente e alterado.

-- Tipo de UTI de cada setor (2026: UTI adulto separada em geral, cirurgica e cardiologica).
CREATE TABLE IF NOT EXISTS ccih_setor_uti (
    id              BIGSERIAL PRIMARY KEY,
    unidade         VARCHAR(25)  NOT NULL,
    setor           VARCHAR(60)  NOT NULL,
    tipo            VARCHAR(30)  NOT NULL,
    atualizado_em   TIMESTAMP    NOT NULL,
    atualizado_por  VARCHAR(120) NOT NULL,
    CONSTRAINT uq_ccih_setor_uti UNIQUE (unidade, setor)
);

-- Foto diaria (mesmo horario todo dia) de cada paciente internado: setor e dispositivos.
-- Paciente com dois cateteres centrais conta uma vez (definicao da NT 01/2026).
CREATE TABLE IF NOT EXISTS ccih_censo_diario (
    id              BIGSERIAL PRIMARY KEY,
    unidade         VARCHAR(25) NOT NULL,
    data            DATE        NOT NULL,
    idbam           INTEGER     NOT NULL,
    setor           VARCHAR(60),
    cateter_central BOOLEAN     NOT NULL DEFAULT FALSE,
    ventilacao      BOOLEAN     NOT NULL DEFAULT FALSE,
    sonda_vesical   BOOLEAN     NOT NULL DEFAULT FALSE,
    registrado_em   TIMESTAMP   NOT NULL,
    CONSTRAINT uq_ccih_censo_diario UNIQUE (unidade, data, idbam)
);
CREATE INDEX IF NOT EXISTS ix_ccih_censo_diario_periodo ON ccih_censo_diario (unidade, data, setor);

-- Correcao manual dos totais de um dia/setor pela CCIH (prevalece sobre a contagem do sistema).
CREATE TABLE IF NOT EXISTS ccih_censo_ajuste (
    id               BIGSERIAL PRIMARY KEY,
    unidade          VARCHAR(25)  NOT NULL,
    data             DATE         NOT NULL,
    setor            VARCHAR(60)  NOT NULL,
    pacientes        INTEGER      NOT NULL,
    cateter_central  INTEGER      NOT NULL,
    ventilacao       INTEGER      NOT NULL,
    sonda_vesical    INTEGER      NOT NULL,
    motivo           VARCHAR(300) NOT NULL,
    ajustado_por     VARCHAR(120) NOT NULL,
    ajustado_em      TIMESTAMP    NOT NULL,
    CONSTRAINT uq_ccih_censo_ajuste UNIQUE (unidade, data, setor)
);

-- Antimicrobianos prioritarios (lista da ANVISA) com a DDD da OMS (editavel pela CCIH).
CREATE TABLE IF NOT EXISTS ccih_ddd_referencia (
    id           BIGSERIAL PRIMARY KEY,
    codigo       VARCHAR(40)   NOT NULL UNIQUE,
    nome         VARCHAR(80)   NOT NULL,
    via          VARCHAR(1)    NOT NULL,
    atc          VARCHAR(10),
    ddd          NUMERIC(12,4) NOT NULL,
    unidade_ddd  VARCHAR(3)    NOT NULL DEFAULT 'g',
    ativo        BOOLEAN       NOT NULL DEFAULT TRUE
);

INSERT INTO ccih_ddd_referencia (codigo, nome, via, atc, ddd, unidade_ddd) VALUES
 ('AMPICILINA_SULBACTAM_P', 'Ampicilina-sulbactam', 'P', 'J01CR01', 6, 'g'),
 ('ANFOTERICINA_B_P', 'Anfotericina B', 'P', 'J02AA01', 0.035, 'g'),
 ('ANFOTERICINA_B_LIPOSSOMAL_P', 'Anfotericina B lipossomal', 'P', 'J02AA01', 0.035, 'g'),
 ('ANIDULAFUNGINA_P', 'Anidulafungina', 'P', 'J02AX06', 0.1, 'g'),
 ('CASPOFUNGINA_P', 'Caspofungina', 'P', 'J02AX04', 0.05, 'g'),
 ('CEFEPIMA_P', 'Cefepima', 'P', 'J01DE01', 4, 'g'),
 ('CEFOTAXIMA_P', 'Cefotaxima', 'P', 'J01DD01', 4, 'g'),
 ('CEFTAZIDIMA_P', 'Ceftazidima', 'P', 'J01DD02', 4, 'g'),
 ('CEFTRIAXONA_P', 'Ceftriaxona', 'P', 'J01DD04', 2, 'g'),
 ('CIPROFLOXACINO_P', 'Ciprofloxacino parenteral', 'P', 'J01MA02', 0.8, 'g'),
 ('CIPROFLOXACINO_O', 'Ciprofloxacino oral', 'O', 'J01MA02', 1, 'g'),
 ('DAPTOMICINA_P', 'Daptomicina', 'P', 'J01XX09', 0.28, 'g'),
 ('ERTAPENEM_P', 'Ertapenem', 'P', 'J01DH03', 1, 'g'),
 ('FLUCONAZOL_P', 'Fluconazol parenteral', 'P', 'J02AC01', 0.2, 'g'),
 ('IMIPENEM_P', 'Imipenem', 'P', 'J01DH51', 2, 'g'),
 ('LEVOFLOXACINO_P', 'Levofloxacino parenteral', 'P', 'J01MA12', 0.5, 'g'),
 ('LEVOFLOXACINO_O', 'Levofloxacino oral', 'O', 'J01MA12', 0.5, 'g'),
 ('LINEZOLIDA_P', 'Linezolida parenteral', 'P', 'J01XX08', 1.2, 'g'),
 ('LINEZOLIDA_O', 'Linezolida oral', 'O', 'J01XX08', 1.2, 'g'),
 ('MEROPENEM_P', 'Meropenem', 'P', 'J01DH02', 3, 'g'),
 ('MOXIFLOXACINO_P', 'Moxifloxacino parenteral', 'P', 'J01MA14', 0.4, 'g'),
 ('MOXIFLOXACINO_O', 'Moxifloxacino oral', 'O', 'J01MA14', 0.4, 'g'),
 ('MICAFUNGINA_P', 'Micafungina', 'P', 'J02AX05', 0.1, 'g'),
 ('PIPERACILINA_TAZOBACTAM_P', 'Piperacilina-tazobactam', 'P', 'J01CR05', 14, 'g'),
 ('POLIMIXINA_B_P', 'Sulfato de polimixina B', 'P', 'J01XB02', 0.15, 'g'),
 ('POLIMIXINA_E_P', 'Sulfato de polimixina E (colistina)', 'P', 'J01XB01', 9, 'MU'),
 ('TEICOPLANINA_P', 'Teicoplanina', 'P', 'J01XA02', 0.4, 'g'),
 ('TIGECICLINA_P', 'Tigeciclina', 'P', 'J01AA12', 0.1, 'g'),
 ('VANCOMICINA_P', 'Vancomicina', 'P', 'J01XA01', 2, 'g'),
 ('VORICONAZOL_P', 'Voriconazol', 'P', 'J02AC03', 0.4, 'g')
ON CONFLICT (codigo) DO NOTHING;

-- Produto da farmacia -> antimicrobiano prioritario e quantidade por apresentacao
-- (quando a CCIH corrige ou o sistema nao consegue ler a concentracao).
CREATE TABLE IF NOT EXISTS ccih_atm_produto (
    id            BIGSERIAL PRIMARY KEY,
    unidade       VARCHAR(25)   NOT NULL,
    produto_id    BIGINT        NOT NULL,
    codigo_ddd    VARCHAR(40),
    quantidade    NUMERIC(14,6),
    ignorar       BOOLEAN       NOT NULL DEFAULT FALSE,
    definido_por  VARCHAR(120)  NOT NULL,
    definido_em   TIMESTAMP     NOT NULL,
    CONSTRAINT uq_ccih_atm_produto UNIQUE (unidade, produto_id)
);

-- Registro de envio de cada formulario mensal (o envio em si e no LimeSurvey da ANVISA).
CREATE TABLE IF NOT EXISTS ccih_notificacao_envio (
    id           BIGSERIAL PRIMARY KEY,
    unidade      VARCHAR(25)  NOT NULL,
    competencia  VARCHAR(7)   NOT NULL,
    formulario   VARCHAR(40)  NOT NULL,
    enviado_em   TIMESTAMP    NOT NULL,
    enviado_por  VARCHAR(120) NOT NULL,
    observacao   VARCHAR(500),
    dados        TEXT
);
CREATE INDEX IF NOT EXISTS ix_ccih_notificacao_envio ON ccih_notificacao_envio (unidade, competencia);
