package com.acme.support.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatSessionJpaRepository extends JpaRepository<ChatSessionEntity, UUID> {
    List<ChatSessionEntity> findAllByOwnerIdOrderByUpdatedAtDesc(UUID ownerId);
    Optional<ChatSessionEntity> findByIdAndOwnerId(UUID id, UUID ownerId);
    void deleteByIdAndOwnerId(UUID id, UUID ownerId);
}
