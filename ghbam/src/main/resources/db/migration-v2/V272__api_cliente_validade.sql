-- Validade da credencial do sistema integrador. NULL = sem prazo (vale ate Desativar).
-- Vencida: o pedido de token e as chamadas com token ja emitido passam a ser recusados (como Desativar),
-- e o superusuario pode Renovar sem gerar segredo novo. Os ja cadastrados ficam sem prazo.
ALTER TABLE api_cliente ADD COLUMN IF NOT EXISTS valido_ate TIMESTAMP;
