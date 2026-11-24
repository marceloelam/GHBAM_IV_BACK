-- Sumário de óbito saiu do menu Enfermagem e foi para Médico e NIR (24/11/2026).
-- Liga o acesso de exibição para quem abre esses grupos, para ninguém perder a tela (mesmo padrão da V255).
UPDATE servidor2 s2 SET psumarioobito = TRUE FROM servidor s WHERE s.matricula = s2.matricula AND s2.psumarioobito IS DISTINCT FROM TRUE
   AND (s.medico = TRUE OR s.faturamento = TRUE);
