-- Diaria de referencia informada pela unidade para cada setor do censo. Usada no custo por paciente enquanto o
-- setor nao tem diaria apurada nos centros de custo (CustosService.diarias).
CREATE TABLE IF NOT EXISTS custo_diaria (
    unidade VARCHAR(25) NOT NULL,
    setor_censo BIGINT NOT NULL,
    valor NUMERIC(12,2) NOT NULL CHECK (valor > 0),
    informado_por VARCHAR(160) NOT NULL,
    informado_em TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (unidade, setor_censo)
);
