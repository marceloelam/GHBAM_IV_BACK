-- Acesso de implantação: conta temporária criada junto com uma unidade nova. Só consegue criar o
-- administrativo da unidade; ao criá-lo a conta é apagada. Sem uso, vence em expira_em.
CREATE TABLE IF NOT EXISTS implantacao_acesso (
    id          SERIAL PRIMARY KEY,
    matricula   VARCHAR(15) NOT NULL UNIQUE,
    sigla       VARCHAR(30) NOT NULL,
    criado_por  VARCHAR(15),
    criado_em   TIMESTAMP NOT NULL DEFAULT now(),
    expira_em   TIMESTAMP NOT NULL
);
