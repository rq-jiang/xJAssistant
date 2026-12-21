package com.acme.support.infrastructure;

import com.acme.support.application.ChatSessionStore;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.AnswerCitation;
import com.acme.support.domain.ChatSession;
import com.acme.support.persistence.ChatMessageEntity;
import com.acme.support.persistence.ChatSessionEntity;
import com.acme.support.persistence.ChatSessionJpaRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaChatSessionStore implements ChatSessionStore {
    private final ChatSessionJpaRepository sessions;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager em;

    @Override @Transactional
    public void markFailed(UUID messageId, String code) {
        em.createQuery("update ChatMessageEntity m set m.failureCode=:code where m.id=:id")
                .setParameter("code", code).setParameter("id", messageId).executeUpdate();
    }

    private final ObjectMapper objectMapper;
    public JpaChatSessionStore(ChatSessionJpaRepository sessions, ObjectMapper objectMapper) { this.sessions=sessions; this.objectMapper=objectMapper; }

    @Override @Transactional
    public ChatSession save(ChatSession session) {
        ChatSessionEntity entity = sessions.findByIdAndOwnerIdAndTenantId(session.id(), session.ownerId(),session.tenantId())
                .orElseGet(() -> new ChatSessionEntity(session.id(), session.ownerId(), session.tenantId(), session.title(), session.createdAt(), session.updatedAt()));
        entity.setTitle(session.title()); entity.setUpdatedAt(session.updatedAt());
        var known = entity.getMessages().stream().map(ChatMessageEntity::getId).collect(java.util.stream.Collectors.toSet());
        session.messages().stream().filter(m -> !known.contains(m.id())).forEach(m -> entity.addMessage(new ChatMessageEntity(m.id(), m.role().name(), m.content(), m.createdAt(), toJson(m.citations()))));
        return toDomain(sessions.saveAndFlush(entity));
    }
    @Override @Transactional(readOnly=true)
    public Optional<ChatSession> find(UUID id, UUID ownerId, UUID tenantId) { return sessions.findByIdAndOwnerIdAndTenantId(id, ownerId,tenantId).map(this::toDomain); }
    @Override @Transactional(readOnly=true)
    public List<ChatSession> findAll(UUID ownerId, UUID tenantId) { return sessions.findAllByOwnerIdAndTenantIdOrderByUpdatedAtDesc(ownerId,tenantId).stream().map(this::toDomain).toList(); }
    @Override @Transactional
    public void delete(UUID id, UUID ownerId, UUID tenantId) { sessions.deleteByIdAndOwnerIdAndTenantId(id, ownerId,tenantId); }

    private ChatSession toDomain(ChatSessionEntity entity) {
        ChatSession session = new ChatSession(entity.getId(), entity.getOwnerId(), entity.getTenantId(), entity.getTitle(), entity.getCreatedAt(), entity.getUpdatedAt());
        entity.getMessages().stream().map(m -> new ChatMessage(UUID.fromString(m.getId().toString()), ChatMessage.Role.valueOf(m.getRole()), m.getContent(), m.getCreatedAt(), citations(m.getCitationsJson()), m.getFailureCode())).forEach(session::add);
        return session;
    }

    private String toJson(List<AnswerCitation> citations) {
        try { return objectMapper.writeValueAsString(citations); }
        catch (java.io.IOException ex) { throw new IllegalStateException("无法保存回答引用来源", ex); }
    }

    private List<AnswerCitation> citations(String json) {
        try {
            List<AnswerCitation> result=objectMapper.readValue(json, new TypeReference<>() {});
            return result==null || result.stream().anyMatch(java.util.Objects::isNull) ? List.of() : result;
        }
        catch (java.io.IOException ex) { return List.of(); }
    }
}
