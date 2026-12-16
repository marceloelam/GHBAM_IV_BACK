-- Convênio (tiss_operadora): prazos do contrato e contato, usados pelo financeiro do consultório
-- (previsão de recebimento e prazo de recurso de glosa). Colunas opcionais: nada muda para quem já usa o TISS.
ALTER TABLE tiss_operadora ADD COLUMN IF NOT EXISTS prazo_pagamento_dias integer;
ALTER TABLE tiss_operadora ADD COLUMN IF NOT EXISTS prazo_recurso_glosa_dias integer;
ALTER TABLE tiss_operadora ADD COLUMN IF NOT EXISTS contato varchar(200);
