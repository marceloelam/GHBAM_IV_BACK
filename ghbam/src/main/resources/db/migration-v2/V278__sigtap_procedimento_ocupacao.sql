-- CBOs que podem executar cada procedimento, por competencia (rl_procedimento_ocupacao.txt
-- da Tabela Unificada do DATASUS). Usada pelo motor do faturamento: o SIA rejeita BPA com
-- CBO fora desta lista, entao a critica aparece antes do envio e nao depois da glosa.
-- Somente acrescenta: nao altera nenhuma tabela existente.
CREATE TABLE IF NOT EXISTS sigtap_procedimento_ocupacao (
    competencia      VARCHAR(6)  NOT NULL,
    co_procedimento  VARCHAR(10) NOT NULL,
    co_ocupacao      VARCHAR(6)  NOT NULL,
    PRIMARY KEY (competencia, co_procedimento, co_ocupacao)
);

CREATE INDEX IF NOT EXISTS ix_sigtap_procedimento_ocupacao_proc
    ON sigtap_procedimento_ocupacao (co_procedimento, competencia);
