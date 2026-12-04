-- Painel de chamada: quem chamou o paciente (preenchido pelo backend a partir do usuario autenticado).
ALTER TABLE chamadapaciente ADD COLUMN IF NOT EXISTS profissional VARCHAR(80);
ALTER TABLE chamadapaciente ADD COLUMN IF NOT EXISTS profissionalprefixo VARCHAR(15);
