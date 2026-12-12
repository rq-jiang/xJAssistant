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
    public ChatService(ChatSessionStore store, AnswerProvider answerProvider) { this.store = store; this.answerProvider = answerProvider; }

    public List<ChatSession> sessions() { return store.findAll(); }
    public ChatSession create() {
        Instant now = Instant.now();
        return store.save(new ChatSession(UUID.randomUUID(), "新对话", now, now));
    }
    public ChatSession get(UUID id) { return store.find(id).orElseThrow(() -> new SessionNotFoundException(id)); }
    public ChatSession send(UUID id, String text) {
        ChatSession session = get(id);
        Instant now = Instant.now();
        session.add(new ChatMessage(UUID.randomUUID(), ChatMessage.Role.USER, text, now));
        if (session.messages().size() == 1) session.title(text.length() > 24 ? text.substring(0, 24) + "…" : text);
        String answer = answerProvider.answer(text, session.messages());
        session.add(new ChatMessage(UUID.randomUUID(), ChatMessage.Role.ASSISTANT, answer, Instant.now()));
        return store.save(session);
    }
    public void delete(UUID id) { if (store.find(id).isEmpty()) throw new SessionNotFoundException(id); store.delete(id); }
    public static class SessionNotFoundException extends RuntimeException {
        public SessionNotFoundException(UUID id) { super("Chat session not found: " + id); }
    }
}
