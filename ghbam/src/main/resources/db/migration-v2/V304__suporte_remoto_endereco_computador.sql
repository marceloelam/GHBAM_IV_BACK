-- Suporte remoto (GhbamDesk): o agente do usuário informa, junto com o ID, o nome e o IP do computador.
-- No primeiro Conectar, o agente do administrador usa esse endereço para preparar o computador
-- (acesso sem senha) pela rede. Só endereço de rede, sem dado de paciente.
ALTER TABLE suporte_remoto_id_usuario
    ADD COLUMN IF NOT EXISTS computador VARCHAR(63),
    ADD COLUMN IF NOT EXISTS ip         VARCHAR(45);

CREATE INDEX IF NOT EXISTS ix_suporte_remoto_id_usuario_rustdesk
    ON suporte_remoto_id_usuario (rustdesk_id);
