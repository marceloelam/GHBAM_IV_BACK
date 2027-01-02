-- Almoxarifado: estorno de entrada, codigos de barras dos itens e nota fiscal eletronica (XML).

-- Liga a entrada ao recebimento da compra e o estorno a entrada que ele desfaz.
ALTER TABLE almox_movimentacao ADD COLUMN IF NOT EXISTS idrecebimentoitem BIGINT REFERENCES almox_recebimento_item (idrecebimentoitem);
ALTER TABLE almox_movimentacao ADD COLUMN IF NOT EXISTS idmovestornada BIGINT REFERENCES almox_movimentacao (idmovimentacao);
CREATE INDEX IF NOT EXISTS idx_almox_mov_recebimento ON almox_movimentacao (idrecebimentoitem) WHERE idrecebimentoitem IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_almox_mov_estornada ON almox_movimentacao (idmovestornada) WHERE idmovestornada IS NOT NULL;
ALTER TABLE almox_recebimento_item ADD COLUMN IF NOT EXISTS quantidadeestornada NUMERIC(14,3);

-- Um item pode ter varios codigos (unidade, caixa...); fator = quanto do estoque vem em cada leitura.
CREATE TABLE IF NOT EXISTS almox_item_codigo (
    idcodigo BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    codigo VARCHAR(60) NOT NULL,
    fator NUMERIC(14,3) NOT NULL DEFAULT 1,
    dataregistro TIMESTAMP,
    usuarioregistro VARCHAR(80)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_item_codigo ON almox_item_codigo (unidade, codigo);
CREATE INDEX IF NOT EXISTS idx_almox_item_codigo_item ON almox_item_codigo (iditem);

-- O que cada produto do fornecedor e no nosso estoque: aprendido na primeira nota.
CREATE TABLE IF NOT EXISTS almox_fornecedor_item (
    idfornecedoritem BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    cnpj VARCHAR(20) NOT NULL,
    codigo VARCHAR(60) NOT NULL,
    iditem BIGINT NOT NULL REFERENCES almox_item (iditem),
    fator NUMERIC(14,3) NOT NULL DEFAULT 1
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_fornecedor_item ON almox_fornecedor_item (unidade, cnpj, codigo);

CREATE TABLE IF NOT EXISTS almox_nota (
    idnota BIGSERIAL PRIMARY KEY,
    unidade VARCHAR(20) NOT NULL,
    chave VARCHAR(44) NOT NULL,
    numero VARCHAR(20) NOT NULL,
    serie VARCHAR(10),
    cnpj VARCHAR(20),
    emitente VARCHAR(160),
    dataemissao DATE,
    valor NUMERIC(18,2),
    idrecebimento BIGINT REFERENCES almox_recebimento (idrecebimento),
    status VARCHAR(20) NOT NULL DEFAULT 'ATIVA',
    arquivo BYTEA NOT NULL,
    dataregistro TIMESTAMP,
    usuarioregistro VARCHAR(80)
);
-- A mesma nota nao entra duas vezes; estornada ou recusada por inteiro, pode ser lancada de novo.
CREATE UNIQUE INDEX IF NOT EXISTS uk_almox_nota_chave ON almox_nota (unidade, chave) WHERE status = 'ATIVA';
CREATE INDEX IF NOT EXISTS idx_almox_nota_recebimento ON almox_nota (idrecebimento);
