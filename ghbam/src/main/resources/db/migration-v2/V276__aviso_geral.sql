-- Aviso geral (Administração > Enviar aviso): modal central que cada usuário logado da unidade
-- fecha com "Entendido". Administração envia para todos, categorias ou setores; coordenador só para a equipe
-- do setor que coordena. A ciência de cada servidor fica registrada (rastreabilidade).
CREATE TABLE IF NOT EXISTS aviso_geral (
    id             BIGSERIAL PRIMARY KEY,
    unidade        VARCHAR(20)  NOT NULL,
    titulo         VARCHAR(120) NOT NULL,
    mensagem       VARCHAR(2000) NOT NULL,
    destinos       VARCHAR(2000) NOT NULL,          -- TODOS | CATEGORIA:<chave> | SETOR:<grupo do menu>, separados por '|'
    somente_equipe BOOLEAN      NOT NULL DEFAULT FALSE, -- enviado pela coordenação: só a equipe do setor
    autor_matricula VARCHAR(15) NOT NULL,
    autor_nome     VARCHAR(80),
    criado_em      TIMESTAMP    NOT NULL DEFAULT now(),
    expira_em      TIMESTAMP    NOT NULL,
    cancelado_em   TIMESTAMP,
    cancelado_por  VARCHAR(15)
);
CREATE INDEX IF NOT EXISTS ix_aviso_geral_unidade_ativo ON aviso_geral (unidade, expira_em) WHERE cancelado_em IS NULL;

CREATE TABLE IF NOT EXISTS aviso_geral_ciencia (
    aviso_id  BIGINT      NOT NULL REFERENCES aviso_geral (id),
    matricula VARCHAR(15) NOT NULL,
    nome      VARCHAR(80),
    ciente_em TIMESTAMP   NOT NULL DEFAULT now(),
    PRIMARY KEY (aviso_id, matricula)
);
