package com.acme.support.api;

import com.acme.support.application.Failure;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Failure.Body> handle(Exception ex, HttpServletResponse response) {
        var failure=Failure.classify(ex);
        var trace=MDC.get("traceId");
        if (failure.status()<500)
            LoggerFactory.getLogger(getClass()).info("traceId={} code={}",trace,failure.code());
        if (failure.status()>=500)
            LoggerFactory.getLogger(getClass()).error("traceId={} code={}", trace, failure.code(), ex);
        if (response.isCommitted()) return null;
        return ResponseEntity.status(failure.status()).contentType(MediaType.APPLICATION_JSON).body(failure.body(trace));
    }
}
