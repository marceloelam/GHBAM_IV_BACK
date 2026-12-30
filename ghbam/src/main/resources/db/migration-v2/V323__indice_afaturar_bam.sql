-- Busca do faturamento por BAM lia a tabela inteira (4,5 milhoes de linhas, cerca de 1 s por consulta).
-- Em producao, criar antes com CREATE INDEX CONCURRENTLY idx_afaturar_bam ON afaturar (bam);
-- assim o faturamento nao para durante a criacao e esta migration nao faz nada.
SET LOCAL statement_timeout = 0;
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('afaturar') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_afaturar_bam ON afaturar (bam);
    END IF;
EXCEPTION WHEN lock_not_available THEN
    RAISE NOTICE 'Indice idx_afaturar_bam nao criado: tabela em uso';
END $$;
