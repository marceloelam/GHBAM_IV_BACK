-- Indices que faltavam nas ligacoes mais usadas (bam era lida inteira a cada fila).
-- Criados na producao em 30/12/2026 com CONCURRENTLY; la esta migration nao faz nada.
SET LOCAL statement_timeout = 0;
SET LOCAL lock_timeout = '5s';

DO $$
DECLARE
    i RECORD;
BEGIN
    FOR i IN
        SELECT * FROM (VALUES
            ('idx_bam_avaliacao',          'bam',            '(avaliacao_idavaliacao)'),
            ('idx_bam_registro',           'bam',            '(registro_idregistro)'),
            ('idx_bam_tratamento',         'bam',            '(tratamento_idtratamento)'),
            ('idx_bam_data',               'bam',            '(data)'),
            ('idx_tratamento_aberto',      'tratamento',     '(idtratamento) WHERE tratado = 0'),
            ('idx_escalapaciente_agbam',   'escalapaciente', '(agbam)'),
            ('idx_registro_setor',         'registro',       '(setor)'),
            ('idx_atendimento_idpaciente', 'atendimento',    '(idpaciente)'),
            ('idx_s_pacbo_cbo_pa',         's_pacbo',        '(pacbo_cbo, pacbo_pa)'),
            ('idx_avaliacao_data',         'avaliacao',      '(data)'),
            ('idx_pedidomedico2_pendente', 'pedidomedico2',  '(bam) WHERE efetuado = false'),
            ('idx_pacientes_nome',         'pacientes',      '(nome)')
        ) AS t(indice, tabela, definicao)
    LOOP
        -- Base de municipio novo pode nao ter as tabelas do SUS.
        CONTINUE WHEN to_regclass(i.tabela) IS NULL;
        BEGIN
            EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I %s', i.indice, i.tabela, i.definicao);
        EXCEPTION WHEN lock_not_available THEN
            RAISE NOTICE 'Indice % nao criado: tabela em uso', i.indice;
        END;
    END LOOP;
END $$;
