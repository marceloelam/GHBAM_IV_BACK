-- Regras de repasse do consultório: percentual ou valor fixo por profissional, convênio e procedimento.
-- Campo vazio = vale para todos. A regra mais específica vence; sem regra, vale o valorrepasse da tabela de preços.
CREATE TABLE IF NOT EXISTS consultorioregrarepasse (
    idconsultorioregrarepasse SERIAL PRIMARY KEY,
    unidade VARCHAR(25) NOT NULL,
    profissional VARCHAR(120),
    convenio VARCHAR(80),
    idprocedimentoconsultorio INTEGER,
    tipo VARCHAR(12) NOT NULL DEFAULT 'PERCENTUAL',
    valor NUMERIC(12, 2) NOT NULL DEFAULT 0,
    vigenciainicio DATE,
    vigenciafim DATE,
    ativo VARCHAR(1) DEFAULT 'S',
    observacao VARCHAR(255),
    criadoem TIMESTAMP,
    criadopor VARCHAR(80),
    atualizadoem TIMESTAMP,
    atualizadopor VARCHAR(80)
);

CREATE INDEX IF NOT EXISTS idx_consultorioregrarepasse_unidade
    ON consultorioregrarepasse (unidade, ativo);
