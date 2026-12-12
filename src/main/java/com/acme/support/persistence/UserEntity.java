package com.acme.support.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "app_user")
public class UserEntity {
    @Id private UUID id;
    @Column(nullable = false, unique = true, length = 80) private String username;
    @Column(name = "password_hash", nullable = false, length = 100) private String passwordHash;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(nullable = false, length = 20) private String role;
    @Column(nullable = false) private boolean enabled;

    protected UserEntity() {}
    public UserEntity(UUID id, String username, String passwordHash, UUID tenantId, Instant createdAt) {
        this(id, username, passwordHash, tenantId, createdAt, "USER");
    }
    public UserEntity(UUID id, String username, String passwordHash, UUID tenantId, Instant createdAt, String role) {
        this.id=id; this.username=username; this.passwordHash=passwordHash; this.tenantId=tenantId; this.createdAt=createdAt; this.enabled=true; this.role=role;
    }
    public UUID getId() { return id; }
    public String getUsername() { return username; }
    public String getPasswordHash() { return passwordHash; }
    public UUID getTenantId() { return tenantId; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isEnabled() { return enabled; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role=role; }
    public void setTenantId(UUID tenantId) { this.tenantId=tenantId; }
}
