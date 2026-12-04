-- Sumario de Obito: CID por linha da sequencia causal (o texto livre continua valendo para os
-- registros antigos) e o tipo de investigacao obrigatoria de obito (materno, mulher em idade
-- fertil, infantil), calculado pelo servidor ao salvar.
-- Somente acrescenta colunas: nao altera nem apaga dado existente.
-- A unicidade do numero da D.O. fica na aplicacao (409), nao em indice unico: o indice
-- falharia na producao se ja houver numero repetido digitado antes desta versao.
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS cidterminal        VARCHAR(10);
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS cidintermediaria1  VARCHAR(10);
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS cidintermediaria2  VARCHAR(10);
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS cidbasica          VARCHAR(10);
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS cidcontribuintes   VARCHAR(60);
ALTER TABLE sumarioobito ADD COLUMN IF NOT EXISTS investigacaotipo   VARCHAR(30);
