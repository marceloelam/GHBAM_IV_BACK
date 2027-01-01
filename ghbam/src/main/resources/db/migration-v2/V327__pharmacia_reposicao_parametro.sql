-- Parametros do calculo de reposicao da farmacia, um registro por unidade. Aditiva.
-- Unidade sem registro usa o padrao do sistema (7/7/30/90).
CREATE TABLE IF NOT EXISTS pharmacia_reposicao_parametro (
    unidade VARCHAR(20) PRIMARY KEY,
    prazo_dias INTEGER NOT NULL CHECK (prazo_dias BETWEEN 1 AND 90),
    seguranca_dias INTEGER NOT NULL CHECK (seguranca_dias BETWEEN 0 AND 90),
    cobertura_dias INTEGER NOT NULL CHECK (cobertura_dias BETWEEN 1 AND 180),
    janela_dias INTEGER NOT NULL CHECK (janela_dias BETWEEN 30 AND 180),
    atualizado_por VARCHAR(40) NOT NULL,
    atualizado_em TIMESTAMP NOT NULL
);
