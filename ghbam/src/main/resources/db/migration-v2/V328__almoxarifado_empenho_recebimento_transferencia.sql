-- Almoxarifado: empenho ligado a compra, recebimento provisorio e definitivo (Lei 14.133/2021,
-- art. 140) e transferencia de material entre unidades.

CREATE TABLE IF NOT EXISTS almox_empenho (
    idempenho BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    numero VARCHAR(40) NOT NULL,
    ano INTEGER NOT NULL,
    idfornecedor BIGINT NOT NULL REFERENCES almox_fornecedor (idfornecedor),
    processo VARCHAR(80),
    valor NUMERIC(18,2) NOT NULL,
    dataempenho DATE NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ATIVO',
    observacao TEXT,
    dataregistro TIMESTAMP,
    usuarioregistro VARCHAR(80)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_empenho_numero ON almox_empenho (unidade, ano, numero);

-- Reforco soma, anulacao subtrai (valor com sinal).
CREATE TABLE IF NOT EXISTS almox_empenho_mov (
    idempenhomov BIGSERIAL PRIMARY KEY,
    idempenho BIGINT NOT NULL REFERENCES almox_empenho (idempenho),
    tipo VARCHAR(20) NOT NULL,
    valor NUMERIC(18,2) NOT NULL,
    motivo TEXT,
    datamov TIMESTAMP,
    usuario VARCHAR(80)
);

CREATE INDEX IF NOT EXISTS idx_almox_empenho_mov ON almox_empenho_mov (idempenho);

ALTER TABLE almox_compra ADD COLUMN IF NOT EXISTS idempenho BIGINT REFERENCES almox_empenho (idempenho);
CREATE INDEX IF NOT EXISTS idx_almox_compra_empenho ON almox_compra (idempenho) WHERE idempenho IS NOT NULL;

CREATE TABLE IF NOT EXISTS almox_recebimento (
    idrecebimento BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    idcompra BIGINT NOT NULL REFERENCES almox_compra (idcompra),
    status VARCHAR(20) NOT NULL,
    notafiscal VARCHAR(60),
    comissao TEXT,
    motivo TEXT,
    -- Valor aceito; fica zerado enquanto o material esta em conferencia.
    valor NUMERIC(18,2) NOT NULL DEFAULT 0,
    dataprovisorio TIMESTAMP,
    usuarioprovisorio VARCHAR(80),
    datadefinitivo TIMESTAMP,
    usuariodefinitivo VARCHAR(80)
);

CREATE INDEX IF NOT EXISTS idx_almox_recebimento_compra ON almox_recebimento (idcompra);

CREATE TABLE IF NOT EXISTS almox_recebimento_item (
    idrecebimentoitem BIGSERIAL PRIMARY KEY,
    idrecebimento BIGINT NOT NULL REFERENCES almox_recebimento (idrecebimento),
    idcompraitem BIGINT NOT NULL REFERENCES almox_compra_item (idcompraitem),
    quantidade NUMERIC(14,3) NOT NULL,
    quantidadeaceita NUMERIC(14,3),
    custounitario NUMERIC(14,4),
    lote VARCHAR(60),
    validade DATE
);

CREATE INDEX IF NOT EXISTS idx_almox_recebimento_item_rec ON almox_recebimento_item (idrecebimento);

CREATE TABLE IF NOT EXISTS almox_transferencia (
    idtransferencia BIGSERIAL PRIMARY KEY,
    origem VARCHAR(20) NOT NULL,
    destino VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    observacao TEXT,
    motivo TEXT,
    resolucao TEXT,
    dataenvio TIMESTAMP,
    usuarioenvio VARCHAR(80),
    datarecebimento TIMESTAMP,
    usuariorecebimento VARCHAR(80)
);

CREATE INDEX IF NOT EXISTS idx_almox_transferencia_origem ON almox_transferencia (origem, status);
CREATE INDEX IF NOT EXISTS idx_almox_transferencia_destino ON almox_transferencia (destino, status);

CREATE TABLE IF NOT EXISTS almox_transferencia_item (
    idtransferenciaitem BIGSERIAL PRIMARY KEY,
    idtransferencia BIGINT NOT NULL REFERENCES almox_transferencia (idtransferencia),
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    iditemdestino BIGINT REFERENCES almox_item (iditem),
    idlote BIGINT NOT NULL REFERENCES almox_lote (idlote),
    lote VARCHAR(60),
    validade DATE,
    quantidade NUMERIC(14,3) NOT NULL,
    quantidaderecebida NUMERIC(14,3),
    custounitario NUMERIC(14,4) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_almox_transferencia_item_tr ON almox_transferencia_item (idtransferencia);

ALTER TABLE almox_fechamento_item ADD COLUMN IF NOT EXISTS qtdtransferencias NUMERIC(14,3) NOT NULL DEFAULT 0;
ALTER TABLE almox_fechamento_item ADD COLUMN IF NOT EXISTS valortransferencias NUMERIC(18,2) NOT NULL DEFAULT 0;
