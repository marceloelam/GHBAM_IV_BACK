-- Sugestoes do sistema (aumentos fora da lista monitorada) que a vigilancia decidiu ignorar,
-- para o mesmo diagnostico nao voltar a aparecer toda semana em /configuracao-vigilancia-epidemiologica.
-- So o agrupamento (texto/CID normalizado), sem paciente.
CREATE TABLE IF NOT EXISTS vigilancia_epidemiologica_sugestao_ignorada (
    id            SERIAL PRIMARY KEY,
    unidade       VARCHAR(50)  NOT NULL,
    chave         VARCHAR(200) NOT NULL,
    rotulo        VARCHAR(200) NOT NULL,
    ignorado_por  VARCHAR(100),
    ignorado_em   TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uq_vig_sugestao_ignorada UNIQUE (unidade, chave)
);
