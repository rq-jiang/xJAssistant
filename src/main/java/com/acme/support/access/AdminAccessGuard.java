package com.acme.support.access;

import java.util.UUID;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.HandlerInterceptor;

@Configuration
public class AdminAccessGuard implements WebMvcConfigurer {
    private final AccessService access;
    public AdminAccessGuard(AccessService access) { this.access=access; }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        // JWT role checks alone cannot detect an administrator demoted after login.
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                                               jakarta.servlet.http.HttpServletResponse response,Object handler) {
                var auth=SecurityContextHolder.getContext().getAuthentication();
                if (auth==null || !(auth.getPrincipal() instanceof Jwt jwt)) throw new AccessService.Denied(403);
                access.check(new AccessService.Actor(UUID.fromString(jwt.getClaimAsString("tenant_id")),
                        UUID.fromString(jwt.getSubject())),true);
                return true;
            }
        }).addPathPatterns("/api/admin/**").excludePathPatterns("/api/admin/access/**");
    }
}
