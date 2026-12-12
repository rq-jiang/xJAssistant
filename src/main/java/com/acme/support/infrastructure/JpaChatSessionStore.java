package com.acme.support.infrastructure;

import com.acme.support.application.ChatSessionStore;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.ChatSession;
import com.acme.support.persistence.ChatMessageEntity;
import com.acme.support.persistence.ChatSessionEntity;
import com.acme.support.persistence.ChatSessionJpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaChatSessionStore implements ChatSessionStore {
    private final ChatSessionJpaRepository sessions;
    public JpaChatSessionStore(ChatSessionJpaRepository sessions) { this.sessions=sessions; }

    @Override @Transactional
    public ChatSession save(ChatSession session) {
        ChatSessionEntity entity = sessions.findByIdAndOwnerId(session.id(), session.ownerId())
                .orElseGet(() -> new ChatSessionEntity(session.id(), session.ownerId(), session.tenantId(), session.title(), session.createdAt(), session.updatedAt()));
        entity.setTitle(session.title()); entity.setUpdatedAt(session.updatedAt());
        var known = entity.getMessages().stream().map(ChatMessageEntity::getId).collect(java.util.stream.Collectors.toSet());
        session.messages().stream().filter(m -> !known.contains(m.id())).forEach(m -> entity.addMessage(new ChatMessageEntity(m.id(), m.role().name(), m.content(), m.createdAt())));
        return toDomain(sessions.save(entity));
    }
    @Override @Transactional(readOnly=true)
    public Optional<ChatSession> find(UUID id, UUID ownerId) { return sessions.findByIdAndOwnerId(id, ownerId).map(this::toDomain); }
    @Override @Transactional(readOnly=true)
    public List<ChatSession> findAll(UUID ownerId) { return sessions.findAllByOwnerIdOrderByUpdatedAtDesc(ownerId).stream().map(this::toDomain).toList(); }
    @Override @Transactional
    public void delete(UUID id, UUID ownerId) { sessions.deleteByIdAndOwnerId(id, ownerId); }

    private ChatSession toDomain(ChatSessionEntity entity) {
        ChatSession session = new ChatSession(entity.getId(), entity.getOwnerId(), entity.getTenantId(), entity.getTitle(), entity.getCreatedAt(), entity.getUpdatedAt());
        entity.getMessages().stream().map(m -> new ChatMessage(UUID.fromString(m.getId().toString()), ChatMessage.Role.valueOf(m.getRole()), m.getContent(), m.getCreatedAt())).forEach(session::add);
        return session;
    }
}
