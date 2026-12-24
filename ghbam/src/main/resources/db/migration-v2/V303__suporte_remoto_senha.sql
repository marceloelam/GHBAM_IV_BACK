-- Senha de acesso sem perguntar do GhbamDesk (RustDesk) de cada computador, criptografada
-- (AES-GCM, SuporteRemotoCryptoService). Só sai do servidor em POST suporte-remoto/{id}/conectar,
-- depois da autorização do usuário ou de emergência registrada no log.
CREATE TABLE IF NOT EXISTS suporte_remoto_senha (
    rustdesk_id   varchar(16) PRIMARY KEY,
    senha_cripto  text        NOT NULL,
    definido_por  varchar(30),
    atualizado_em timestamp   NOT NULL DEFAULT now()
);
