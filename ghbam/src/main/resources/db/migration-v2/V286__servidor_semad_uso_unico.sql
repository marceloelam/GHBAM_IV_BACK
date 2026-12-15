-- "semad" só pode ser concedido uma vez por servidor. semad_desde é apagado quando o prazo
-- vence, então o uso precisa de uma marca própria que não se apaga.
ALTER TABLE servidor_acesso_controle ADD COLUMN IF NOT EXISTS semad_usado_em TIMESTAMP;

-- Já usaram: quem está isento hoje e quem o log registra como vencido.
WITH vencidos AS (
    SELECT DISTINCT btrim(substring(evento FROM '\(matrícula ([^)]*)\)$')) AS matricula
    FROM logs
    WHERE evento LIKE '%Acesso provisório sem AD encerrado após%'
)
INSERT INTO servidor_acesso_controle (idservidor, matricula, cadastrado_em, semad_usado_em)
SELECT s.idservidor, s.matricula, now(), now() FROM servidor s
WHERE lower(btrim(regexp_replace(translate(coalesce(s.usuarioad, ''), chr(160) || chr(65279), '  '), '[[:space:]]+', ' ', 'g')))
      IN ('semad', 'sem ad')
   OR btrim(s.matricula) IN (SELECT v.matricula FROM vencidos v WHERE v.matricula <> '')
ON CONFLICT (idservidor) DO UPDATE SET semad_usado_em = coalesce(servidor_acesso_controle.semad_usado_em, now());
