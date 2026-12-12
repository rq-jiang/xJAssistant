package com.acme.support.infrastructure;

import com.acme.support.application.ChatSessionStore;
import com.acme.support.domain.ChatSession;
import org.springframework.stereotype.Repository;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryChatSessionStore implements ChatSessionStore {
    private final ConcurrentHashMap<UUID, ChatSession> sessions = new ConcurrentHashMap<>();
    public ChatSession save(ChatSession session) { sessions.put(session.id(), session); return session; }
    public Optional<ChatSession> find(UUID id) { return Optional.ofNullable(sessions.get(id)); }
    public List<ChatSession> findAll() { return sessions.values().stream().sorted(Comparator.comparing(ChatSession::updatedAt).reversed()).toList(); }
    public void delete(UUID id) { sessions.remove(id); }
}
