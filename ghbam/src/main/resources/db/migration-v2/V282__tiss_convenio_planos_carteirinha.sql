-- Cadastro completo do convenio (modelo iClinic) sobre a tiss_operadora que ja existe.
-- So acrescenta: colunas com default e tabelas novas. Nenhum dado e alterado.

-- Como o prestador se identifica no XML: CODIGO (codigo na operadora) ou CNPJ.
alter table tiss_operadora add column if not exists identificacao_prestador varchar(6) not null default 'CODIGO';
-- Numeracao propria da guia (campo 2). Nulo = usa o id da conta, como antes.
alter table tiss_operadora add column if not exists proxima_guia integer;
alter table tiss_operadora add column if not exists carencia_dias integer not null default 0;

-- Numero da guia no prestador quando a operadora tem numeracao propria (retorno casa por ele).
alter table tiss_conta add column if not exists numero_guia_prestador varchar(20);
alter table tiss_conta add column if not exists idtissplano integer;
create index if not exists ix_tiss_conta_guia_prestador on tiss_conta (unidade, numero_guia_prestador);

create table if not exists tiss_plano (
    idtissplano serial primary key,
    idtissoperadora integer not null,
    nome varchar(120) not null,
    codigo varchar(20),
    ativo boolean not null default true,
    criado_em timestamp not null default now()
);
create index if not exists ix_tiss_plano_operadora on tiss_plano (idtissoperadora);

-- Profissionais credenciados no convenio (preenchem o executor da guia).
create table if not exists tiss_operadora_profissional (
    idtissoperadoraprofissional serial primary key,
    idtissoperadora integer not null,
    nome varchar(80) not null,
    conselho varchar(10) not null,
    numero_conselho varchar(15) not null,
    uf_conselho varchar(2) not null,
    cbo varchar(10) not null,
    codigo_na_operadora varchar(20),
    ativo boolean not null default true
);
create index if not exists ix_tiss_op_prof_operadora on tiss_operadora_profissional (idtissoperadora);

-- Carteirinha do paciente. Liga pelo registro ANS (vale em qualquer unidade).
create table if not exists paciente_convenio (
    idpacienteconvenio serial primary key,
    idpaciente integer not null,
    registroans varchar(6) not null,
    operadora varchar(120),
    plano varchar(120),
    numero_carteira varchar(40) not null,
    validade varchar(10),
    data_adesao varchar(10),
    ativo boolean not null default true,
    criado_em timestamp not null default now(),
    atualizado_por varchar(80),
    constraint uq_paciente_convenio unique (idpaciente, registroans, numero_carteira)
);
create index if not exists ix_paciente_convenio_paciente on paciente_convenio (idpaciente);
