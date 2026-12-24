-- Suporte remoto (RustDesk): cadastro do ID RustDesk das máquinas por unidade (/base2/admin/suporte-remoto).
-- Acesso: administrativo (kadm) + permissão própria psuporteremoto. Ninguém recebe automaticamente, exceto super usuário.
ALTER TABLE servidor2
    ADD COLUMN IF NOT EXISTS psuporteremoto BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE servidor2
   SET psuporteremoto = TRUE
 WHERE superusuario IS TRUE
   AND psuporteremoto IS DISTINCT FROM TRUE;

CREATE TABLE IF NOT EXISTS suporte_remoto_maquina (
    id          BIGSERIAL PRIMARY KEY,
    unidade     VARCHAR(20)  NOT NULL,
    setor       VARCHAR(80),
    descricao   VARCHAR(120) NOT NULL,
    rustdesk_id VARCHAR(16)  NOT NULL,
    observacao  VARCHAR(255),
    criado_em   TIMESTAMP    NOT NULL DEFAULT now(),
    criado_por  VARCHAR(60),
    removido_em TIMESTAMP
);

-- Um mesmo ID RustDesk não pode estar ativo em duas máquinas.
CREATE UNIQUE INDEX IF NOT EXISTS ux_suporte_remoto_rustdesk_ativo
    ON suporte_remoto_maquina (rustdesk_id) WHERE removido_em IS NULL;
CREATE INDEX IF NOT EXISTS ix_suporte_remoto_unidade
    ON suporte_remoto_maquina (unidade) WHERE removido_em IS NULL;
