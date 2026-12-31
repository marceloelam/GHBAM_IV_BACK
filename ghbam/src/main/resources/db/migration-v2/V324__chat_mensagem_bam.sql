-- Bate-papo: mensagem pode citar o atendimento (BAM) do paciente. So o numero; o nome e lido na hora,
-- conforme a permissao de quem abre.
SET LOCAL lock_timeout = '5s';
ALTER TABLE chat_mensagens ADD COLUMN IF NOT EXISTS idbam INTEGER;
CREATE INDEX IF NOT EXISTS idx_chat_mensagens_bam
    ON chat_mensagens (idbam, idchatmensagem DESC) WHERE idbam IS NOT NULL;
