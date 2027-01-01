package br.com.iv.resource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import br.com.iv.entity.PharmaciaLote;
import br.com.iv.service.PharmaciaLoteService;
import br.com.iv.service.PharmaciaRequestScope;
import jakarta.ws.rs.*;
import jakarta.ws.rs.container.ContainerRequestContext;
import org.junit.jupiter.api.*;

class PharmaciaLoteResourceTest {
    PharmaciaLoteResource resource;
    PharmaciaLote lote = new PharmaciaLote();

    @BeforeEach void preparar() {
        resource = new PharmaciaLoteResource();
        resource.service = mock(PharmaciaLoteService.class);
        resource.scope = mock(PharmaciaRequestScope.class);
        resource.request = mock(ContainerRequestContext.class);
        when(resource.scope.unidadeAtual(resource.request)).thenReturn("QA");
        when(resource.service.findById(1L)).thenReturn(lote);
    }
    @Test void bloqueioExigeAreaDeEstoque() {
        when(resource.scope.exigirArea(resource.request, "QA", PharmaciaRequestScope.ESTOQUE)).thenThrow(new ForbiddenException());
        assertThrows(ForbiddenException.class, () -> resource.bloquearLote(1L));
        verify(resource.service, never()).bloquearLoteVencido(any());
    }
    @Test void bloqueioRecusaLoteDeOutraUnidadeELoteInexistente() {
        assertThrows(ForbiddenException.class, () -> resource.bloquearLote(1L));
        assertThrows(NotFoundException.class, () -> resource.bloquearLote(2L));
        verify(resource.service, never()).bloquearLoteVencido(any());
    }
    @Test void bloqueioPermiteLoteDaUnidade() {
        when(resource.service.pertenceAUnidade(lote, "QA")).thenReturn(true);
        assertEquals(200, resource.bloquearLote(1L).getStatus());
        verify(resource.service).bloquearLoteVencido(1L);
    }
    @Test void listasDeValidadeUsamAUnidadeDaSessao() {
        resource.findVencidos(); resource.findVencendo(30);
        verify(resource.service).findVencidos("QA"); verify(resource.service).findVencendoEm(30, "QA");
        verify(resource.scope, times(2)).exigirUnidade(resource.request, "QA");
        assertThrows(BadRequestException.class, () -> resource.findVencendo(-1));
    }
}
