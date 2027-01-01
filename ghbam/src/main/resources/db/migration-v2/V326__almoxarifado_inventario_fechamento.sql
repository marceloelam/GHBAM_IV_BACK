-- Almoxarifado: inventario completo (abertura, contagem cega, recontagem, fechamento) e
-- fechamento mensal (saldo inicial + entradas - saidas = saldo final).

CREATE TABLE IF NOT EXISTS almox_inventario (
    idinventario BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    tipo VARCHAR(20) NOT NULL,
    grupo VARCHAR(30),
    status VARCHAR(20) NOT NULL DEFAULT 'CONTAGEM',
    comissao TEXT,
    observacao TEXT,
    justificativa TEXT,
    itenscontados INTEGER,
    itenscorretos INTEGER,
    valordiferenca NUMERIC(18,2),
    dataabertura TIMESTAMP,
    usuarioabertura VARCHAR(80),
    dataencerramento TIMESTAMP,
    usuarioencerramento VARCHAR(80)
);

-- Um inventario em contagem por unidade: dois abertos ajustariam o mesmo saldo duas vezes.
CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_inventario_aberto
    ON almox_inventario (unidade) WHERE status = 'CONTAGEM';

CREATE TABLE IF NOT EXISTS almox_inventario_linha (
    idlinha BIGSERIAL PRIMARY KEY,
    idinventario BIGINT NOT NULL REFERENCES almox_inventario (idinventario),
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    idlote BIGINT REFERENCES almox_lote (idlote),
    saldoabertura NUMERIC(14,3) NOT NULL DEFAULT 0,
    -- Saldo do sistema no momento em que a contagem foi lancada: a diferenca e medida contra ele.
    saldocontagem NUMERIC(14,3),
    contado NUMERIC(14,3),
    contagemanterior NUMERIC(14,3),
    recontado BOOLEAN NOT NULL DEFAULT FALSE,
    valordiferenca NUMERIC(18,2),
    usuariocontagem VARCHAR(80),
    datacontagem TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_almox_inventario_linha_inv
    ON almox_inventario_linha (idinventario);

CREATE TABLE IF NOT EXISTS almox_fechamento (
    idfechamento BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    competencia DATE NOT NULL,
    datafechamento TIMESTAMP,
    usuariofechamento VARCHAR(80)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_fechamento_unidade_competencia
    ON almox_fechamento (unidade, competencia);

CREATE TABLE IF NOT EXISTS almox_fechamento_item (
    idfechamentoitem BIGSERIAL PRIMARY KEY,
    idfechamento BIGINT NOT NULL REFERENCES almox_fechamento (idfechamento),
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    descricao VARCHAR(160) NOT NULL,
    unidademedida VARCHAR(20) NOT NULL,
    grupo VARCHAR(30) NOT NULL,
    qtdinicial NUMERIC(14,3) NOT NULL,
    qtdentradas NUMERIC(14,3) NOT NULL,
    qtdsaidas NUMERIC(14,3) NOT NULL,
    qtdperdas NUMERIC(14,3) NOT NULL,
    qtdajustes NUMERIC(14,3) NOT NULL,
    qtdfinal NUMERIC(14,3) NOT NULL,
    valorinicial NUMERIC(18,2) NOT NULL,
    valorentradas NUMERIC(18,2) NOT NULL,
    valorsaidas NUMERIC(18,2) NOT NULL,
    valorperdas NUMERIC(18,2) NOT NULL,
    valorajustes NUMERIC(18,2) NOT NULL,
    valorfinal NUMERIC(18,2) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_almox_fechamento_item_fech
    ON almox_fechamento_item (idfechamento);
