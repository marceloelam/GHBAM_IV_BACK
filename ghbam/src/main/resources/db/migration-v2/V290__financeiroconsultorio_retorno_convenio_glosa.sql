-- Retorno do convênio na cobrança do consultório: quanto o convênio pagou,
-- quanto glosou (com motivo e prazo de recurso) e o resultado do recurso.
-- Somente colunas novas e anuláveis: cobranças existentes seguem iguais (statusconvenio nulo = aguardando).
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS statusconvenio varchar(20);
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS valorrecebidoconvenio numeric(12,2);
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS datarecebimentoconvenio date;
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS valorglosado numeric(12,2);
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS motivoglosa varchar(200);
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS prazorecursoglosa date;
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS statusrecurso varchar(20);
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS datarecurso date;
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS valorrecuperado numeric(12,2);
