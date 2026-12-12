package com.acme.support.knowledge.auth;

import com.acme.support.persistence.UserEntity;
import com.acme.support.persistence.UserJpaRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Component
public class BootstrapAdmin implements ApplicationRunner {
    private final UserJpaRepository users;
    private final PasswordEncoder passwordEncoder;
    private final String username;
    private final String password;
    private final UUID tenantId;

    public BootstrapAdmin(UserJpaRepository users, PasswordEncoder passwordEncoder,
                          @Value("${app.knowledge.admin.username:}") String username,
                          @Value("${app.knowledge.admin.password:}") String password,
                          @Value("${app.knowledge.tenant-id}") UUID tenantId) {
        this.users=users; this.passwordEncoder=passwordEncoder; this.username=username; this.password=password; this.tenantId=tenantId;
    }

    @Override @Transactional
    public void run(ApplicationArguments args) {
        if (username.isBlank()) return;
        String normalized=username.trim().toLowerCase(Locale.ROOT);
        UserEntity user=users.findByUsername(normalized).orElse(null);
        if (user == null) {
            if (password.length()<12) throw new IllegalStateException("Bootstrap admin password must be at least 12 characters");
            UUID id=UUID.randomUUID();
            user=new UserEntity(id, normalized, passwordEncoder.encode(password), tenantId, Instant.now(), "ADMIN");
        } else {
            user.setRole("ADMIN");
            user.setTenantId(tenantId);
        }
        users.save(user);
    }
}
