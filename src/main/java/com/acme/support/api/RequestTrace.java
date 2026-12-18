package com.acme.support.api;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Integer.MIN_VALUE + 10)
public class RequestTrace extends OncePerRequestFilter {
    @Override
    protected boolean shouldNotFilterAsyncDispatch() { return false; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id=(String) request.getAttribute(RequestTrace.class.getName());
        if (id==null) id=request.getHeader("X-Trace-Id");
        if (id==null || !id.matches("[a-fA-F0-9]{32}")) id=UUID.randomUUID().toString().replace("-", "");
        request.setAttribute(RequestTrace.class.getName(),id);
        if (!response.isCommitted()) response.setHeader("X-Trace-Id", id);
        try (var ignored=MDC.putCloseable("traceId", id)) {
            chain.doFilter(request,response);
        }
    }
}
