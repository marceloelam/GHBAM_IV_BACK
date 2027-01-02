package br.com.iv.hospital;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.LinkedHashMap;
import java.util.Map;

@Provider
public class HospErroMapper implements ExceptionMapper<HospErro> {

    @Override
    public Response toResponse(HospErro e) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("erro", e.getMessage());
        if (!e.avisos.isEmpty()) {
            corpo.put("avisos", e.avisos);
            corpo.put("exigeJustificativa", true);
        }
        return Response.status(e.status).type(MediaType.APPLICATION_JSON).entity(corpo).build();
    }
}
