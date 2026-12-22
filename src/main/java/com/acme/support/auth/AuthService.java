package com.acme.support.auth;

import com.acme.support.persistence.UserEntity;
import com.acme.support.persistence.UserJpaRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.Duration;
import java.util.UUID;
import java.util.Locale;

@Service
public class AuthService {
    private final UserJpaRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final Duration ttl;
    private final UUID tenantId;

    public AuthService(UserJpaRepository users, PasswordEncoder passwordEncoder, JwtEncoder jwtEncoder,
                       @Value("${spring.security.jwt.issuer}") String issuer,
                       @Value("${spring.security.jwt.ttl}") Duration ttl,
                       @Value("${app.knowledge.tenant-id}") UUID tenantId) {
        this.users=users; this.passwordEncoder=passwordEncoder; this.jwtEncoder=jwtEncoder; this.issuer=issuer; this.ttl=ttl; this.tenantId=tenantId;
    }

    @Transactional
    public AuthResponse register(String username, String password) {
        String normalized = username.trim().toLowerCase(Locale.ROOT);
        if (users.existsByUsername(normalized)) throw new AuthException("该用户名已被使用");
        UUID id = UUID.randomUUID();
        UserEntity user = users.save(new UserEntity(id, normalized, passwordEncoder.encode(password), tenantId, Instant.now()));
        return issue(user);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(String username, String password) {
        UserEntity user = users.findByUsername(username.trim().toLowerCase())
                .filter(UserEntity::isEnabled)
                .filter(candidate -> passwordEncoder.matches(password, candidate.getPasswordHash()))
                .orElseThrow(() -> new AuthException("用户名或密码错误"));
        return issue(user);
    }

    private AuthResponse issue(UserEntity user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().id(java.util.UUID.randomUUID().toString()).issuer(issuer).issuedAt(now).expiresAt(now.plus(ttl))
                .subject(user.getId().toString()).claim("username", user.getUsername())
                .claim("tenant_id", user.getTenantId().toString()).claim("role", user.getRole()).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new AuthResponse(token, "Bearer", ttl.toSeconds(), user.getId(), user.getUsername(), user.getRole());
    }

    public record AuthResponse(String accessToken, String tokenType, long expiresIn, UUID userId, String username, String role) {}
    public static class AuthException extends RuntimeException { public AuthException(String message) { super(message); } }
}
