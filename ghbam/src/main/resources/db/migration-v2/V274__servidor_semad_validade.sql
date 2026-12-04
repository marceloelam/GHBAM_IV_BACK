-- Isenção de AD provisória (decisão 01/12/2026): vale 7 dias a partir da concessão e depois o
-- usuário do AD volta para "-" (acesso bloqueado até cadastrar o usuário de rede).
ALTER TABLE servidor_acesso_controle ADD COLUMN IF NOT EXISTS semad_desde TIMESTAMP;

-- Quem já está isento conta a partir da implantação.
INSERT INTO servidor_acesso_controle (idservidor, matricula, cadastrado_em, semad_desde)
SELECT idservidor, matricula, now(), now() FROM servidor
WHERE lower(btrim(regexp_replace(translate(coalesce(usuarioad, ''), chr(160) || chr(65279), '  '), '[[:space:]]+', ' ', 'g')))
      IN ('semad', 'sem ad')
ON CONFLICT (idservidor) DO UPDATE SET semad_desde = coalesce(servidor_acesso_controle.semad_desde, now());
