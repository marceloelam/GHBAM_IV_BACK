-- Aviso geral individual: quem recebe pode responder ao clicar em "Entendido".
ALTER TABLE aviso_geral_ciencia ADD COLUMN IF NOT EXISTS resposta VARCHAR(1000);
-- A resposta vira um aviso individual para quem enviou; aqui fica o aviso de origem.
ALTER TABLE aviso_geral ADD COLUMN IF NOT EXISTS resposta_de BIGINT REFERENCES aviso_geral (id);
