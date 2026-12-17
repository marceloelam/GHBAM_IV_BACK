-- Contas a pagar do consultorio (despesas). Alimenta o fluxo de caixa 30/60/90.
CREATE TABLE IF NOT EXISTS consultoriodespesa (
    idconsultoriodespesa SERIAL PRIMARY KEY,
    unidade          VARCHAR(25),
    descricao        VARCHAR(150),
    categoria        VARCHAR(20),
    fornecedor       VARCHAR(120),
    valor            NUMERIC(12,2),
    datavencimento   DATE,
    datapagamento    DATE,
    status           VARCHAR(15) DEFAULT 'ABERTA',
    formapagamento   VARCHAR(20),
    recorrente       BOOLEAN DEFAULT FALSE,
    observacao       VARCHAR(300),
    criadopor        VARCHAR(80),
    criadoem         TIMESTAMP,
    atualizadopor    VARCHAR(80),
    atualizadoem     TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_consultoriodespesa_unidade_venc
    ON consultoriodespesa (unidade, datavencimento);
