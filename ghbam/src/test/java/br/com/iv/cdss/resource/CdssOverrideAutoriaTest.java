package br.com.iv.cdss.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.iv.cdss.dto.CdssOverrideRequest;
import br.com.iv.security.AuthenticatedUser;
import jakarta.ws.rs.container.ContainerRequestContext;

class CdssOverrideAutoriaTest {

    @Test
    void autoriaVemDaSessaoENaoDaTela() {
        AuthenticatedUser user = new AuthenticatedUser("1", "123", "Profissional Teste", "", "UPA", "", "", "", "", "", "", "",
                false, Map.of());
        ContainerRequestContext ctx = (ContainerRequestContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { ContainerRequestContext.class },
                (p, m, a) -> "getProperty".equals(m.getName()) ? user : null);
        CdssOverrideRequest request = new CdssOverrideRequest();
        request.setUsuarioMatricula("999");
        request.setUsuarioNome("Outra pessoa");
        request.setUnidade("OUTRA");

        CdssResource.preencherUsuarioAutenticado(request, ctx);

        assertEquals("123", request.getUsuarioMatricula());
        assertEquals("Profissional Teste", request.getUsuarioNome());
        assertEquals("UPA", request.getUnidade());
    }
}
