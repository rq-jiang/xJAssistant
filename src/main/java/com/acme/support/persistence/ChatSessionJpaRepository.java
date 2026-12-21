package com.acme.support.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatSessionJpaRepository extends JpaRepository<ChatSessionEntity, UUID> {
    List<ChatSessionEntity> findAllByOwnerIdAndTenantIdOrderByUpdatedAtDesc(UUID ownerId, UUID tenantId);
    Optional<ChatSessionEntity> findByIdAndOwnerIdAndTenantId(UUID id, UUID ownerId, UUID tenantId);
    void deleteByIdAndOwnerIdAndTenantId(UUID id, UUID ownerId, UUID tenantId);
}
