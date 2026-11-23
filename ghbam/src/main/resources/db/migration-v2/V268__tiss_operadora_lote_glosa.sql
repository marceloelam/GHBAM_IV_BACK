-- TISS completo para unidades que atendem convenio (HMSFX nao atende; nada muda para ela).
-- So acrescenta: tabelas novas e colunas anulaveis em tiss_conta. Nenhum dado e alterado.

-- Cadastro da operadora por unidade: o "codigo do prestador na operadora" e os padroes da
-- guia variam de contrato para contrato, entao ficam aqui e nao no codigo.
create table if not exists tiss_operadora (
    idtissoperadora serial primary key,
    unidade varchar(80) not null,
    registroans varchar(6) not null,
    nome varchar(120) not null,
    codigo_prestador varchar(20) not null,
    cnpj_prestador varchar(14),
    nome_prestador varchar(120),
    versao_tiss varchar(10) not null default '4.01.00',
    tabela_padrao varchar(2) not null default '22',
    carater_padrao varchar(1) not null default '2',
    tipo_atendimento_padrao varchar(2) not null default '11',
    regime_atendimento_padrao varchar(2) not null default '01',
    sequencial_lote integer not null default 0,
    ativo boolean not null default true,
    criado_em timestamp not null default now(),
    atualizado_por varchar(80),
    constraint uq_tiss_operadora_unidade_ans unique (unidade, registroans)
);

-- Lote enviado: guarda o XML exatamente como saiu, para reenvio e auditoria.
create table if not exists tiss_lote (
    idtisslote serial primary key,
    unidade varchar(80) not null,
    registroans varchar(6) not null,
    numero_lote varchar(12) not null,
    data_geracao timestamp not null default now(),
    quantidade_guias integer not null default 0,
    valor_total numeric(14,2) not null default 0,
    hash varchar(32),
    status varchar(20) not null default 'GERADO',
    protocolo varchar(40),
    usuario varchar(80),
    xml text,
    constraint uq_tiss_lote_numero unique (unidade, registroans, numero_lote)
);

-- Glosas do demonstrativo de analise de conta devolvido pela operadora.
create table if not exists tiss_glosa (
    idtissglosa serial primary key,
    idtisslote integer,
    idtissconta integer,
    idtisscontaitem integer,
    codigo_procedimento varchar(20),
    codigo_glosa varchar(10),
    descricao_glosa varchar(255),
    valor_informado numeric(14,2),
    valor_glosado numeric(14,2),
    valor_liberado numeric(14,2),
    data_importacao timestamp not null default now(),
    usuario varchar(80)
);
create index if not exists ix_tiss_glosa_conta on tiss_glosa (idtissconta);

alter table tiss_conta add column if not exists idtisslote integer;
alter table tiss_conta add column if not exists numeroguiaoperadora varchar(20);
alter table tiss_conta add column if not exists valorglosado numeric(14,2);
alter table tiss_conta add column if not exists valorliberado numeric(14,2);
