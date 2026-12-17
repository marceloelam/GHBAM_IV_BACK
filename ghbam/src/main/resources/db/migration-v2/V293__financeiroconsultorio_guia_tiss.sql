-- Vinculo da cobranca de convenio do consultorio com a guia de consulta TISS (tiss_conta).
ALTER TABLE financeiroconsultorio ADD COLUMN IF NOT EXISTS idtissconta INTEGER;
