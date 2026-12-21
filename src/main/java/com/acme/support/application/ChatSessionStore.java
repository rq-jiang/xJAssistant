package com.acme.support.application;

import com.acme.support.domain.ChatSession;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatSessionStore {
    ChatSession save(ChatSession session);
    Optional<ChatSession> find(UUID id, UUID ownerId, UUID tenantId);
    List<ChatSession> findAll(UUID ownerId, UUID tenantId);
    void markFailed(UUID messageId, String code);
    void delete(UUID id, UUID ownerId, UUID tenantId);
}
