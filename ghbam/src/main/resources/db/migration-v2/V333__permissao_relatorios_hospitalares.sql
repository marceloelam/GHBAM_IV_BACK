-- Relatorios dos servicos hospitalares reunidos para a administracao (desligado; a tela de servidores liga). Aditiva.
ALTER TABLE servidor2 ADD COLUMN IF NOT EXISTS prelatorioshospitalares BOOLEAN NOT NULL DEFAULT FALSE;
