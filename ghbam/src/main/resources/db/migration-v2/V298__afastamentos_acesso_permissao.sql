-- Relatório de afastamentos por inatividade (/base2/rh/afastamentos-acesso): permissão própria,
-- exigida junto com o perfil administrativo (kadm). Ninguém recebe automaticamente.
ALTER TABLE servidor2
    ADD COLUMN IF NOT EXISTS pafastamentosacesso BOOLEAN NOT NULL DEFAULT FALSE;
