package com.acme.support.application;

import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.ChatSession;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ChatService {
    private final ChatSessionStore store;
    private final AnswerProvider answerProvider;
    public ChatService(ChatSessionStore store, AnswerProvider answerProvider) { this.store=store; this.answerProvider=answerProvider; }

    public List<ChatSession> sessions(UUID ownerId) { return store.findAll(ownerId); }
    public ChatSession create(UUID ownerId, UUID tenantId) {
        Instant now=Instant.now();
        return store.save(new ChatSession(UUID.randomUUID(), ownerId, tenantId, "新对话", now, now));
    }
    public ChatSession get(UUID id, UUID ownerId) { return store.find(id, ownerId).orElseThrow(() -> new SessionNotFoundException(id)); }
    public ChatSession send(UUID id, UUID ownerId, UUID tenantId, String text) {
        ChatSession session=get(id, ownerId);
        if (!session.tenantId().equals(tenantId)) throw new SessionNotFoundException(id);
        Instant now=Instant.now();
        session.add(new ChatMessage(UUID.randomUUID(), ChatMessage.Role.USER, text, now));
        if (session.messages().size()==1) session.title(text.length()>80 ? text.substring(0,80)+"…" : text);
        AnswerProvider.AnswerResult answer=answerProvider.answer(text, session.messages(), tenantId);
        session.add(new ChatMessage(UUID.randomUUID(), ChatMessage.Role.ASSISTANT, answer.content(), Instant.now(), answer.citations()));
        return store.save(session);
    }
    public void delete(UUID id, UUID ownerId) { if (store.find(id, ownerId).isEmpty()) throw new SessionNotFoundException(id); store.delete(id, ownerId); }
    public static class SessionNotFoundException extends RuntimeException { public SessionNotFoundException(UUID id) { super("Chat session not found: "+id); } }
}
