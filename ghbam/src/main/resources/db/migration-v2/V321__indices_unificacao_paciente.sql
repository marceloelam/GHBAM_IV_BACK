-- Unificacao de cadastros na recepcao: sem indice na coluna do paciente, juntar dois
-- cadastros varria tabelas inteiras (5 a 15 s com o atendente esperando).
SET LOCAL statement_timeout = 0;
SET LOCAL lock_timeout = '5s';

-- Busca de repetidos: as expressoes sao as mesmas de PacienteUnificacaoService.
CREATE INDEX IF NOT EXISTS idx_pacientes_cpf_digitos
    ON pacientes (regexp_replace(coalesce(cpf,''), '\D', '', 'g'));
CREATE INDEX IF NOT EXISTS idx_pacientes_cns_digitos
    ON pacientes (regexp_replace(coalesce(cns,''), '\D', '', 'g'));
CREATE INDEX IF NOT EXISTS idx_pacientes_nome_normalizado
    ON pacientes (upper(regexp_replace(translate(coalesce(nome,''),
        'áàâãäéèêëíìîïóòôõöúùûüçÁÀÂÃÄÉÈÊËÍÌÎÏÓÒÔÕÖÚÙÛÜÇ',
        'aaaaaeeeeiiiiooooouuuucAAAAAEEEEIIIIOOOOOUUUUC'), '[^A-Za-z]', '', 'g')));

-- Tabelas com mais de 512 kB que guardam o id do paciente e ainda nao tem indice por ele.
DO $$
DECLARE
    alvo RECORD;
BEGIN
    FOR alvo IN
        SELECT c.relname AS tabela, a.attname AS coluna
        FROM pg_attribute a
        JOIN pg_class c ON c.oid = a.attrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = current_schema() AND c.relkind = 'r' AND c.relname <> 'pacientes'
          AND a.attnum > 0 AND NOT a.attisdropped
          AND format_type(a.atttypid, NULL) IN ('integer', 'bigint', 'smallint', 'character varying', 'text')
          AND c.relname !~* '(^|_)(log|logs|audit|auditoria|shadow)($|_)|lgpd|unificacao'
          AND pg_relation_size(c.oid) > 524288
          AND (lower(a.attname) IN ('idpaciente', 'iddopaciente', 'paciente_idpaciente', 'pacientes_idpaciente',
                                    'paciente_id', 'idpacientes', 'id_paciente')
               OR EXISTS (SELECT 1 FROM pg_constraint k WHERE k.contype = 'f' AND k.conrelid = c.oid
                          AND k.confrelid = to_regclass('pacientes') AND a.attnum = ANY (k.conkey)))
          AND NOT EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid = c.oid AND i.indisvalid
                          AND i.indpred IS NULL AND i.indkey[0] = a.attnum)
    LOOP
        BEGIN
            EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I (%I)',
                           'idx_pac_' || substr(md5(alvo.tabela || '.' || alvo.coluna), 1, 12), alvo.tabela, alvo.coluna);
        EXCEPTION WHEN lock_not_available THEN
            -- Tabela em uso: segue sem o indice, a uniao so fica mais lenta nela.
            RAISE NOTICE 'Indice de %.% nao criado: tabela em uso', alvo.tabela, alvo.coluna;
        END;
    END LOOP;
END $$;
