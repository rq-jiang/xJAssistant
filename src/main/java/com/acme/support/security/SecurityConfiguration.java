package com.acme.support.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfiguration {
    @Bean
    PasswordEncoder passwordEncoder() { return PasswordEncoderFactories.createDelegatingPasswordEncoder(); }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, com.fasterxml.jackson.databind.ObjectMapper json) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/**", "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/api/admin/**", "/actuator/metrics", "/actuator/metrics/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req,res,ex) -> reject(res,json,401))
                        .accessDeniedHandler((req,res,ex) -> reject(res,json,403)))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req,res,ex) -> reject(res,json,401))
                        .accessDeniedHandler((req,res,ex) -> reject(res,json,403)))
                .build();
    }

    private void reject(jakarta.servlet.http.HttpServletResponse res, com.fasterxml.jackson.databind.ObjectMapper json,
                        int status) throws java.io.IOException {
        org.slf4j.LoggerFactory.getLogger(getClass()).info("traceId={} auth status={}", org.slf4j.MDC.get("traceId"),status);
        res.setStatus(status);
        res.setContentType("application/json");
        if (status==401) res.setHeader("WWW-Authenticate","Bearer");
        var failure=status==401
                ? new com.acme.support.application.Failure(401,"UNAUTHORIZED","登录已过期，请重新登录。",false)
                : new com.acme.support.application.Failure(403,"FORBIDDEN","没有权限执行此操作。",false);
        json.writeValue(res.getOutputStream(),failure.body(org.slf4j.MDC.get("traceId")));
    }
}
