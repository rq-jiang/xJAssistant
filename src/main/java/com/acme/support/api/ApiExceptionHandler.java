package com.acme.support.api;

import com.acme.support.diagnostics.Diagnostics;
import com.acme.support.application.Failure;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiExceptionHandler {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Failure.Body> handle(Exception ex, HttpServletResponse response) {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        Jwt jwt=auth!=null && auth.getPrincipal() instanceof Jwt principal ? principal:null;
        var failure=Failure.classify(ex);
        var trace=MDC.get("traceId");
        // The streaming controller owns the single terminal event on disconnect.
        if (ex instanceof org.springframework.web.context.request.async.AsyncRequestNotUsableException) return null;
        var context=Diagnostics.Context.request(jwt==null ? null : java.util.UUID.fromString(jwt.getClaimAsString("tenant_id")),
                jwt==null ? null : java.util.UUID.fromString(jwt.getSubject()),null);
        diagnostics.failure(context,"API",failure);
        if (response.isCommitted()) return null;
        return ResponseEntity.status(failure.status()).contentType(MediaType.APPLICATION_JSON).body(failure.body(trace));
    }
}
