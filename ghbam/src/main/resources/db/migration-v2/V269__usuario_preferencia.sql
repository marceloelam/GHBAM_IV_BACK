-- Preferencias simples por usuario (chave/valor). Primeira chave: resposta_rapida_ativo
-- (o enfermeiro/tecnico liga ou desliga o aviso do Time de Resposta Rapida).
-- Preferencia nunca concede acesso: quem decide o que aparece continua sendo a permissao.
CREATE TABLE IF NOT EXISTS usuario_preferencia (
    matricula VARCHAR(80) NOT NULL,
    chave VARCHAR(80) NOT NULL,
    valor VARCHAR(500),
    atualizado_em TIMESTAMP NOT NULL DEFAULT LOCALTIMESTAMP,
    PRIMARY KEY (matricula, chave)
);
