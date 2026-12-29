-- CCIH: auditoria dos bundles de prevencao de IRAS associadas a dispositivo
-- (insercao e manutencao de CVC e SVD, prevencao de PAV). So tabelas novas.

CREATE TABLE IF NOT EXISTS ccih_bundle_auditoria (
    id                  BIGSERIAL PRIMARY KEY,
    unidade             VARCHAR(25)  NOT NULL,
    dispositivo_id      BIGINT       NOT NULL REFERENCES dispositivo_invasivo (id),
    idbam               INTEGER      NOT NULL,
    idpaciente          INTEGER,
    setor               VARCHAR(60),
    bundle              VARCHAR(30)  NOT NULL,
    data                DATE         NOT NULL,
    conforme            BOOLEAN      NOT NULL,
    observacao          VARCHAR(1000),
    auditor             VARCHAR(120) NOT NULL,
    auditor_matricula   VARCHAR(40)  NOT NULL,
    registrado_em       TIMESTAMP    NOT NULL,
    ativo               BOOLEAN      NOT NULL DEFAULT TRUE,
    excluido_por        VARCHAR(40),
    excluido_em         TIMESTAMP,
    motivo_exclusao     VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS ix_ccih_bundle_auditoria_periodo ON ccih_bundle_auditoria (unidade, data);
-- Manutencao: uma auditoria valida por dispositivo e dia; insercao: uma por dispositivo.
CREATE UNIQUE INDEX IF NOT EXISTS uq_ccih_bundle_auditoria_dia
    ON ccih_bundle_auditoria (dispositivo_id, bundle, data) WHERE ativo;
CREATE UNIQUE INDEX IF NOT EXISTS uq_ccih_bundle_auditoria_insercao
    ON ccih_bundle_auditoria (dispositivo_id, bundle) WHERE ativo AND bundle LIKE '%_INSERCAO';

CREATE TABLE IF NOT EXISTS ccih_bundle_resposta (
    id            BIGSERIAL PRIMARY KEY,
    auditoria_id  BIGINT      NOT NULL REFERENCES ccih_bundle_auditoria (id),
    item          VARCHAR(30) NOT NULL,
    resposta      VARCHAR(3)  NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_ccih_bundle_resposta_auditoria ON ccih_bundle_resposta (auditoria_id);
