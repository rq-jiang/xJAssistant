package com.acme.support.gateway.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

@Component
@Order(-200)
public class GatewayErrors implements WebFilter {
    private final ObjectMapper json;
    public GatewayErrors(ObjectMapper json) { this.json=json; }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String id=UUID.randomUUID().toString().replace("-", "");
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set("X-Trace-Id",id);
            return Mono.empty();
        });
        var traced=exchange.mutate().request(req -> req.headers(h -> h.set("X-Trace-Id",id))).build();
        return chain.filter(traced).onErrorResume(ex -> {
            if (exchange.getResponse().isCommitted()) {
                LoggerFactory.getLogger("diagnostics").info("trace={} source=GATEWAY stage=TRANSPORT code=DISCONNECTED",id);
                return Mono.error(ex);
            }
            int status=ex instanceof ResponseStatusException http ? http.getStatusCode().value() : 502;
            return reject(traced,status);
        });
    }

    Mono<Void> reject(ServerWebExchange exchange,int status) {
        var response=exchange.getResponse();
        response.setRawStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status==401) response.getHeaders().set("WWW-Authenticate","Bearer");
        String code=switch(status) {
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 504 -> "GATEWAY_TIMEOUT";
            default -> status>=500 ? "GATEWAY_UNAVAILABLE" : "INVALID_REQUEST";
        };
        String trace=exchange.getRequest().getHeaders().getFirst("X-Trace-Id");
        LoggerFactory.getLogger("diagnostics").atLevel(status>=500 ? org.slf4j.event.Level.ERROR : org.slf4j.event.Level.INFO)
                .log("trace={} source=GATEWAY stage=ROUTE code={} status={} retryable={}",
                        trace!=null && trace.matches("[0-9a-f]{32}") ? trace:null,code,status,status>=500);
        String message=switch(status) {
            case 401 -> "登录已过期，请重新登录。";
            case 403 -> "没有权限执行此操作。";
            default -> status>=500 ? "服务连接失败，请稍后重试。" : "请检查请求地址和参数。";
        };
        var body=Map.of("code",code,"message",message,"retryable",status>=500,
                "traceId",exchange.getRequest().getHeaders().getFirst("X-Trace-Id"),"timestamp",Instant.now().toString());
        return Mono.fromCallable(() -> json.writeValueAsBytes(body))
                .flatMap(bytes -> response.writeWith(Mono.just(response.bufferFactory().wrap(bytes))));
    }
}
