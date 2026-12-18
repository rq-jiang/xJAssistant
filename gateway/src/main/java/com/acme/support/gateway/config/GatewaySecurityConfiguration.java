package com.acme.support.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;

@Configuration
public class GatewaySecurityConfiguration {
    @Bean
    SecretKey gatewayJwtSecretKey(@Value("${spring.security.jwt.secret}") String secret) {
        byte[] bytes=Base64.getDecoder().decode(secret);
        if (bytes.length<32) throw new IllegalStateException("JWT_SECRET must decode to at least 32 bytes");
        return new SecretKeySpec(bytes,"HmacSHA256");
    }
    @Bean
    ReactiveJwtDecoder jwtDecoder(SecretKey gatewayJwtSecretKey, @Value("${spring.security.jwt.issuer}") String issuer) {
        NimbusReactiveJwtDecoder decoder=NimbusReactiveJwtDecoder.withSecretKey(gatewayJwtSecretKey).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return decoder;
    }
    @Bean
    SecurityWebFilterChain gatewaySecurity(ServerHttpSecurity http, GatewayErrors errors) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(auth -> auth
                        .pathMatchers("/api/auth/**", "/actuator/health", "/actuator/health/**").permitAll()
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .anyExchange().authenticated())
                .exceptionHandling(handler -> handler
                        .authenticationEntryPoint((exchange,ex) -> errors.reject(exchange,401))
                        .accessDeniedHandler((exchange,ex) -> errors.reject(exchange,403)))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> {})
                        .authenticationEntryPoint((exchange,ex) -> errors.reject(exchange,401))
                        .accessDeniedHandler((exchange,ex) -> errors.reject(exchange,403)))
                .build();
    }
}
