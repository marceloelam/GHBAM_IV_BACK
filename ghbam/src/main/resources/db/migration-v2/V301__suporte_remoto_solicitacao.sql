-- Suporte remoto: pedido de autorização ao usuário antes de acessar a máquina (V300 criou o cadastro das máquinas).
-- Status: PENDENTE -> AUTORIZADA | NEGADA | CANCELADA (a expiração é calculada pelo horário, sem job).
CREATE TABLE IF NOT EXISTS suporte_remoto_solicitacao (
    id                    BIGSERIAL PRIMARY KEY,
    maquina_id            BIGINT       NOT NULL,
    unidade               VARCHAR(20)  NOT NULL,
    solicitante_matricula VARCHAR(30)  NOT NULL,
    solicitante_nome      VARCHAR(120),
    alvo_matricula        VARCHAR(30)  NOT NULL,
    alvo_nome             VARCHAR(120),
    motivo                VARCHAR(255),
    status                VARCHAR(12)  NOT NULL DEFAULT 'PENDENTE',
    criado_em             TIMESTAMP    NOT NULL DEFAULT now(),
    respondido_em         TIMESTAMP,
    usado_em              TIMESTAMP
);
CREATE INDEX IF NOT EXISTS ix_suporte_remoto_solic_alvo
    ON suporte_remoto_solicitacao (alvo_matricula, unidade, status);
