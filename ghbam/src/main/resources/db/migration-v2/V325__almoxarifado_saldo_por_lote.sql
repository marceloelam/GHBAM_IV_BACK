-- Almoxarifado: saldo por lote e validade, devolucao do setor e baixa por perda.
-- A soma dos lotes de um item e sempre igual a almox_item.saldo.

CREATE TABLE IF NOT EXISTS almox_lote (
    idlote BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    lote VARCHAR(60),
    validade DATE,
    saldo NUMERIC(14,3) NOT NULL DEFAULT 0 CHECK (saldo >= 0),
    -- TRUE: veio do saldo antigo por estimativa; conferir na prateleira.
    conferir BOOLEAN NOT NULL DEFAULT FALSE,
    dataregistro TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_lote_item_lote_validade
    ON almox_lote (iditem, COALESCE(lote, ''), COALESCE(validade, DATE '0001-01-01'));

CREATE INDEX IF NOT EXISTS idx_almox_lote_unidade_validade
    ON almox_lote (unidade, validade);

ALTER TABLE almox_movimentacao ADD COLUMN IF NOT EXISTS idlote BIGINT REFERENCES almox_lote (idlote);
ALTER TABLE almox_movimentacao ADD COLUMN IF NOT EXISTS motivo VARCHAR(20);
CREATE INDEX IF NOT EXISTS idx_almox_mov_requisicao ON almox_movimentacao (idrequisicao);

ALTER TABLE almox_requisicao_item ADD COLUMN IF NOT EXISTS quantidadedevolvida NUMERIC(14,3);

-- Saldo que ja existia: o sistema nao sabia de qual lote saiu cada entrega. Supoe, como a
-- tela ja fazia, que o saldo atual e das entradas mais recentes; o resto fica sem lote.
INSERT INTO almox_lote (unidade, iditem, lote, validade, saldo, conferir)
WITH entradas AS (
    SELECT m.iditem, NULLIF(UPPER(TRIM(m.lote)), '') AS lote, m.validade, m.quantidade,
           COALESCE(SUM(m.quantidade) OVER (PARTITION BY m.iditem ORDER BY m.datamovimentacao DESC, m.idmovimentacao DESC
                    ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS antes
    FROM almox_movimentacao m
    WHERE m.tipo = 'ENTRADA'
), fatias AS (
    SELECT i.unidade, i.iditem, e.lote, e.validade, LEAST(e.quantidade, i.saldo - e.antes) AS q
    FROM entradas e JOIN almox_item i ON i.iditem = e.iditem
    WHERE i.saldo > e.antes
), tudo AS (
    SELECT unidade, iditem, lote, validade, q FROM fatias
    UNION ALL
    SELECT i.unidade, i.iditem, CAST(NULL AS VARCHAR(60)), CAST(NULL AS DATE),
           i.saldo - COALESCE((SELECT SUM(f.q) FROM fatias f WHERE f.iditem = i.iditem), 0)
    FROM almox_item i
    WHERE i.saldo > 0
)
SELECT unidade, iditem, lote, validade, SUM(q), TRUE
FROM tudo
WHERE q > 0
  AND NOT EXISTS (SELECT 1 FROM almox_lote l WHERE l.iditem = tudo.iditem)
GROUP BY unidade, iditem, lote, validade;
