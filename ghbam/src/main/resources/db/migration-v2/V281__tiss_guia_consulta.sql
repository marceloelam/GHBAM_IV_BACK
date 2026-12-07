-- Guia de Consulta TISS (padrao 4.03.00) ao lado da SP/SADT que ja existe.
-- So acrescenta colunas anulaveis: conta antiga fica com tipo_guia nulo e continua SP/SADT.

alter table tiss_conta add column if not exists tipo_guia varchar(10);
alter table tiss_conta add column if not exists validade_carteira varchar(10);
alter table tiss_conta add column if not exists atendimento_rn boolean;
alter table tiss_conta add column if not exists nome_social varchar(70);
-- Tabela 36 (0 trabalho, 1 transito, 2 outros, 9 nao acidente).
alter table tiss_conta add column if not exists indicacao_acidente varchar(1);
-- Tabela 52 (1 primeira, 2 retorno, 3 pre-natal, 4 encaminhamento).
alter table tiss_conta add column if not exists tipo_consulta varchar(1);
-- Tabela 75 (01 gestante, 02 pre-operatorio, 03 pos-operatorio).
alter table tiss_conta add column if not exists cobertura_especial varchar(2);
-- Tabela 76 (01 ambulatorial, 02 domiciliar, 03 internacao, 04 pronto-socorro, 05 telessaude).
alter table tiss_conta add column if not exists regime_atendimento varchar(2);
-- Tabela 77 (01 admissional ... 06 promocao a saude).
alter table tiss_conta add column if not exists saude_ocupacional varchar(2);

-- O padrao nao mistura tipos de guia no mesmo lote.
alter table tiss_lote add column if not exists tipo_guia varchar(10);
