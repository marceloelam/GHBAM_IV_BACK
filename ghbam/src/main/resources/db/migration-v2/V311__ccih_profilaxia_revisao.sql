-- CCIH: revisao da profilaxia antimicrobiana cirurgica. O momento da dose e a duracao sao calculados
-- do preparo do centro cirurgico (cirurgia_preparo) e das dispensacoes; aqui fica so o parecer da CCIH
-- (ex.: antimicrobiano depois de 24 h era tratamento, nao profilaxia prolongada).
CREATE TABLE IF NOT EXISTS ccih_profilaxia_revisao (
  id                     BIGSERIAL PRIMARY KEY,
  unidade                VARCHAR(20)  NOT NULL,
  idcirurgia             INTEGER      NOT NULL UNIQUE,
  classificacao          VARCHAR(30)  NOT NULL,
  observacao             TEXT,
  revisado_por           VARCHAR(120),
  revisado_por_matricula VARCHAR(40),
  revisado_em            TIMESTAMP    NOT NULL
);
