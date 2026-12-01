-- Tipo de acesso do sistema integrador: leitura (so GET de consulta), escrita (so POST/PUT/PATCH/DELETE)
-- ou leitura_escrita. Conferido no RbacRequestFilter, independente da chave enforce.
-- Os ja cadastrados ficam leitura_escrita (comportamento de antes); novos cadastros vem com leitura por padrao
-- na tela.
ALTER TABLE api_cliente ADD COLUMN IF NOT EXISTS acesso VARCHAR(20) NOT NULL DEFAULT 'leitura_escrita';
