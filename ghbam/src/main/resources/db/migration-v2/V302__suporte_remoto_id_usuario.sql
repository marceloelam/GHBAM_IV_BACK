-- Suporte remoto: ID RustDesk que cada usuário informa uma vez ("Meu ID RustDesk"), por unidade.
-- Aparece ao lado da foto do usuário online na tela de suporte remoto do administrador.
CREATE TABLE IF NOT EXISTS suporte_remoto_id_usuario (
    matricula     VARCHAR(30) NOT NULL,
    unidade       VARCHAR(20) NOT NULL,
    rustdesk_id   VARCHAR(16) NOT NULL,
    atualizado_em TIMESTAMP   NOT NULL DEFAULT now(),
    PRIMARY KEY (matricula, unidade)
);
