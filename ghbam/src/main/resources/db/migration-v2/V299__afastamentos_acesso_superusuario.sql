-- Super usuário já tinha todos os acessos marcados quando a permissão pafastamentosacesso (V298) foi criada.
-- Liga para quem já é super usuário; os demais continuam FALSE.
UPDATE servidor2
   SET pafastamentosacesso = TRUE
 WHERE superusuario IS TRUE
   AND pafastamentosacesso IS DISTINCT FROM TRUE;
