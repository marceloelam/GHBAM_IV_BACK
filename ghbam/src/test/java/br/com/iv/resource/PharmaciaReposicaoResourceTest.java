package br.com.iv.resource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import br.com.iv.entity.PharmaciaReposicaoParametro;
import br.com.iv.service.PharmaciaReposicaoService;
import br.com.iv.service.PharmaciaRequestScope;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.container.ContainerRequestContext;
import java.util.Map;
import org.junit.jupiter.api.*;

class PharmaciaReposicaoResourceTest {
    PharmaciaReposicaoResource resource;

    @BeforeEach void preparar() {
        resource = new PharmaciaReposicaoResource();
        resource.service = mock(PharmaciaReposicaoService.class);
        resource.scope = mock(PharmaciaRequestScope.class);
        resource.request = mock(ContainerRequestContext.class);
    }
    @Test void gravarExigeAreaDeEstoque() {
        when(resource.scope.exigirArea(resource.request, "QA", PharmaciaRequestScope.ESTOQUE)).thenThrow(new ForbiddenException());
        assertThrows(ForbiddenException.class, () -> resource.salvar("QA", new PharmaciaReposicaoParametro()));
        verifyNoInteractions(resource.service);
    }
    @Test void lerRecusaOutraUnidade() {
        when(resource.scope.exigirUnidade(resource.request, "OUTRA")).thenThrow(new ForbiddenException());
        assertThrows(ForbiddenException.class, () -> resource.ler("OUTRA"));
        verifyNoInteractions(resource.service);
    }
    @Test void unidadeSemParametroDevolveObjetoVazio() { assertEquals(Map.of(), resource.ler("QA")); }
}
