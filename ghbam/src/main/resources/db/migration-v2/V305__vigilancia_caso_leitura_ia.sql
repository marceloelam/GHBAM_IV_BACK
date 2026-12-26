-- Segunda leitura por IA dos casos suspeitos da vigilancia (pedida na tela ou feita pelo job nos sinais em alerta).
-- So apoio: nao classifica caso e nao muda a contagem. Cada leitura e uma linha nova (a anterior fica como historico).
-- Sem nome de paciente: o texto enviado a IA fica so como hash, para saber se o atendimento mudou desde a ultima leitura.
CREATE TABLE IF NOT EXISTS vigilancia_caso_leitura_ia (
    id                  BIGSERIAL PRIMARY KEY,
    regra_id            INTEGER      NOT NULL,
    idbam               INTEGER      NOT NULL,
    unidade             VARCHAR(80),
    leitura             VARCHAR(20)  NOT NULL,
    motivo              TEXT,
    a_favor             TEXT,
    contra              TEXT,
    falta               TEXT,
    trechos_descartados INTEGER      NOT NULL DEFAULT 0,
    provedor            VARCHAR(80),
    texto_hash          VARCHAR(64),
    origem              VARCHAR(20)  NOT NULL,
    matricula           VARCHAR(30),
    criado_em           TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS ix_vigilancia_caso_leitura_ia_regra_bam
    ON vigilancia_caso_leitura_ia (regra_id, idbam, id DESC);
