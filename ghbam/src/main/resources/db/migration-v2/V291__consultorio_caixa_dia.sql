-- Caixa do dia do consultório: abertura (troco), sangria/suprimento e fechamento com conferência.
-- Movimentos registram o dinheiro no DIA em que entrou (e não na data do atendimento).
CREATE TABLE IF NOT EXISTS consultoriocaixa (
    idconsultoriocaixa serial PRIMARY KEY,
    unidade varchar(25) NOT NULL,
    data date NOT NULL,
    status varchar(10) NOT NULL DEFAULT 'ABERTO',
    trocoinicial numeric(12,2) DEFAULT 0,
    abertopor varchar(80),
    abertoem timestamp,
    fechadopor varchar(80),
    fechadoem timestamp,
    totalsistema numeric(12,2),
    dinheiroesperado numeric(12,2),
    dinheirocontado numeric(12,2),
    diferenca numeric(12,2),
    observacao varchar(500),
    CONSTRAINT uk_consultoriocaixa_unidade_data UNIQUE (unidade, data)
);

CREATE TABLE IF NOT EXISTS consultoriocaixamov (
    idconsultoriocaixamov serial PRIMARY KEY,
    unidade varchar(25) NOT NULL,
    data date NOT NULL,
    idfinanceiroconsultorio integer DEFAULT 0,
    paciente varchar(100),
    tipo varchar(15) NOT NULL,
    formapagamento varchar(20),
    valor numeric(12,2) NOT NULL,
    usuario varchar(80),
    criadoem timestamp,
    observacao varchar(200)
);

CREATE INDEX IF NOT EXISTS idx_consultoriocaixamov_unidade_data ON consultoriocaixamov (unidade, data);
