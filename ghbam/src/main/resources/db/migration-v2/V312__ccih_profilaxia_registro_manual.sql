-- CCIH: profilaxia registrada pela CCIH (folha de anestesia) nas cirurgias que vem do faturamento,
-- como a cesariana do centro obstetrico, que nao passam pelo centro cirurgico do GHBAM.
CREATE TABLE IF NOT EXISTS ccih_profilaxia_registro (
  id                       BIGSERIAL PRIMARY KEY,
  unidade                  VARCHAR(20)  NOT NULL,
  vigilancia_id            BIGINT       NOT NULL UNIQUE REFERENCES ccih_isc_vigilancia (id),
  indicado                 BOOLEAN      NOT NULL,
  antibiotico              VARCHAR(120),
  dose_em                  TIMESTAMP,
  incisao_em               TIMESTAMP,
  fim_em                   TIMESTAMP,
  observacao               TEXT,
  registrado_por           VARCHAR(120),
  registrado_por_matricula VARCHAR(40),
  registrado_em            TIMESTAMP    NOT NULL
);

-- O parecer tambem vale para essas cirurgias (sem idcirurgia, ligadas pela vigilancia de ISC).
ALTER TABLE ccih_profilaxia_revisao ALTER COLUMN idcirurgia DROP NOT NULL;
ALTER TABLE ccih_profilaxia_revisao ADD COLUMN IF NOT EXISTS vigilancia_id BIGINT;
CREATE UNIQUE INDEX IF NOT EXISTS uk_ccih_profilaxia_revisao_vig ON ccih_profilaxia_revisao (vigilancia_id);
