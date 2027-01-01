package br.com.iv.almoxarifado;

import br.com.iv.entity.ConfiguracaoUnidade;
import br.com.iv.plataforma.municipio.MunicipioRoteamento;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;

/** Unidades do municipio atual. Material para outro municipio e doacao, nao transferencia. */
@ApplicationScoped
public class AlmoxUnidades {

    @Inject
    MunicipioRoteamento municipios;

    public List<String> doMunicipio() {
        String atual = municipios.ativa() ? municipios.atual() : null;
        return ConfiguracaoUnidade.<ConfiguracaoUnidade>listAll().stream().map(ConfiguracaoUnidade::getSigla)
                .filter(s -> s != null && !s.isBlank()).map(AlmoxRules::normalizar).distinct().sorted()
                .filter(s -> {
                    String cod = atual == null ? null : municipios.municipioDaUnidade(s);
                    return cod == null || cod.trim().equals(atual);
                }).toList();
    }
}
