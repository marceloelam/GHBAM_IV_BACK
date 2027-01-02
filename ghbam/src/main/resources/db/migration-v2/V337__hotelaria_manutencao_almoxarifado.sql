-- Hotelaria e Manutencao ligadas ao almoxarifado: pecas da ordem de servico e enxoval da lavanderia.
ALTER TABLE engc_ordem ADD COLUMN IF NOT EXISTS custo_almox NUMERIC(14,2) NOT NULL DEFAULT 0;
ALTER TABLE engc_ordem ADD COLUMN IF NOT EXISTS bem_manutencao BOOLEAN NOT NULL DEFAULT FALSE;

-- Pedido de material feito pela ordem de servico.
CREATE TABLE IF NOT EXISTS engc_ordem_requisicao (
    idrequisicao BIGINT PRIMARY KEY,
    idordem BIGINT NOT NULL REFERENCES engc_ordem(id)
);
CREATE INDEX IF NOT EXISTS ix_engc_ordem_requisicao ON engc_ordem_requisicao (idordem);

-- Item do estoque que corresponde a uma peca do enxoval (fator = pecas por unidade do estoque).
CREATE TABLE IF NOT EXISTS lav_peca_almox (
    iditem BIGINT PRIMARY KEY,
    idpeca BIGINT NOT NULL REFERENCES lav_peca(id),
    fator INTEGER NOT NULL DEFAULT 1 CHECK (fator BETWEEN 1 AND 1000)
);
-- Quanto de cada entrega ja entrou no enxoval; dispensado = ja tinha sido lancado a mao.
CREATE TABLE IF NOT EXISTS lav_entrega_almox (
    idrequisicao BIGINT NOT NULL,
    iditem BIGINT NOT NULL,
    quantidade NUMERIC(14,3) NOT NULL DEFAULT 0,
    dispensado_por VARCHAR(160),
    PRIMARY KEY (idrequisicao, iditem)
);
ALTER TABLE lav_movimento DROP CONSTRAINT IF EXISTS lav_movimento_tipo_check;
ALTER TABLE lav_movimento ADD CONSTRAINT lav_movimento_tipo_check CHECK (tipo IN ('SUJA','LIMPA','RELAVE','BAIXA','COMPRA','DEVOLUCAO'));
