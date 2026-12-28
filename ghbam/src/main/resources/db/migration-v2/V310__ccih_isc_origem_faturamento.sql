-- CCIH / ISC pos-alta: a cirurgia tambem pode vir do procedimento lancado no BAM (afaturar),
-- porque a cesariana e outras cirurgias obrigatorias nem sempre passam pelo centro cirurgico.
ALTER TABLE ccih_isc_vigilancia ALTER COLUMN idcirurgia DROP NOT NULL;
ALTER TABLE ccih_isc_vigilancia ADD COLUMN IF NOT EXISTS origem VARCHAR(20) NOT NULL DEFAULT 'CENTRO_CIRURGICO';
ALTER TABLE ccih_isc_vigilancia ADD COLUMN IF NOT EXISTS idafaturar INTEGER;
CREATE UNIQUE INDEX IF NOT EXISTS uk_ccih_isc_vig_afaturar ON ccih_isc_vigilancia (idafaturar);
CREATE INDEX IF NOT EXISTS idx_ccih_isc_vig_bam ON ccih_isc_vigilancia (idbam, categoria);
