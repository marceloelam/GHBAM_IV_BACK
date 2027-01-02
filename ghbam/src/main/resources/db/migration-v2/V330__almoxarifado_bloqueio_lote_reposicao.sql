-- Almoxarifado: bloqueio de lote (recolhimento, suspeita) e parametros do consumo medio. Aditiva.

-- Motivo preenchido = lote bloqueado: fica no saldo, mas nao sai para setor nem para outra unidade.
ALTER TABLE almox_lote ADD COLUMN IF NOT EXISTS bloqueio VARCHAR(300);
ALTER TABLE almox_lote ADD COLUMN IF NOT EXISTS bloqueadoem TIMESTAMP;
ALTER TABLE almox_lote ADD COLUMN IF NOT EXISTS bloqueadopor VARCHAR(80);

-- Um registro por unidade. Sem registro vale o padrao do sistema (90/30/15/60).
CREATE TABLE IF NOT EXISTS almox_reposicao_parametro (
    unidade VARCHAR(20) PRIMARY KEY,
    janeladias INTEGER NOT NULL CHECK (janeladias BETWEEN 30 AND 365),
    prazodias INTEGER NOT NULL CHECK (prazodias BETWEEN 1 AND 180),
    segurancadias INTEGER NOT NULL CHECK (segurancadias BETWEEN 0 AND 180),
    coberturadias INTEGER NOT NULL CHECK (coberturadias BETWEEN 1 AND 365),
    atualizadopor VARCHAR(80),
    atualizadoem TIMESTAMP
);
