-- Quem paga o atendimento da unidade, definido no cadastro da unidade (/unidades):
--   SUS      - padrao; tudo vai para BPA/AIH como sempre foi.
--   CONVENIO - a unidade so atende convenio/particular: a producao nao vai ao SUS.
--   AMBOS    - a recepcao escolhe por atendimento (registro.convenio).
-- Com AMBOS/CONVENIO, registro.convenio guarda 'TISS:<registro ANS>' ou 'PARTICULAR';
-- vazio continua sendo SUS. O texto livre antigo nao e reinterpretado.
ALTER TABLE configurarunidade ADD COLUMN IF NOT EXISTS modo_faturamento VARCHAR(10) NOT NULL DEFAULT 'SUS';
