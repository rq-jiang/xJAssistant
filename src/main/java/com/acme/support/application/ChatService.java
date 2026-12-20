package com.acme.support.application;

import com.acme.support.diagnostics.Diagnostics;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.ChatSession;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class ChatService {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    private static final String GREETING_REPLY = "你好！我是企业智能客服，请问有什么可以帮您？";
    private static final Set<String> GREETINGS = Set.of(
            "你好", "您好", "你们好", "嗨", "哈喽", "hello", "hi", "hey",
            "早上好", "上午好", "中午好", "下午好", "晚上好", "在吗"
    );

    private final ChatSessionStore store;
    private final AnswerProvider answerProvider;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    public ChatService(ChatSessionStore store, AnswerProvider answerProvider, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.store=store;
        this.answerProvider=answerProvider;
        this.metrics=metrics;
    }

    public List<ChatSession> sessions(UUID ownerId) { return store.findAll(ownerId); }
    public ChatSession create(UUID ownerId, UUID tenantId) {
        Instant now=Instant.now();
        return store.save(new ChatSession(UUID.randomUUID(), ownerId, tenantId, "新对话", now, now));
    }
    public ChatSession get(UUID id, UUID ownerId) { return store.find(id, ownerId).orElseThrow(() -> new SessionNotFoundException(id)); }
    public ChatSession send(UUID id, UUID ownerId, UUID tenantId, String text) {
        return stream(id, ownerId, tenantId, text, ignored -> {});
    }

    public ChatSession stream(UUID id, UUID ownerId, UUID tenantId, String text, Consumer<String> onToken) {
        ChatSession session=get(id, ownerId);
        if (!session.tenantId().equals(tenantId)) throw new SessionNotFoundException(id);
        Instant now=Instant.now();
        UUID messageId=UUID.randomUUID();
        long started=System.nanoTime();
        session.add(new ChatMessage(messageId, ChatMessage.Role.USER, text, now));
        if (session.messages().size()==1) session.title(text.length()>80 ? text.substring(0,80)+"…" : text);
        session=store.save(session);
        try {
            AnswerProvider.AnswerResult answer;
            if (isGreeting(text)) {
                onToken.accept(GREETING_REPLY);
                answer=new AnswerProvider.AnswerResult(GREETING_REPLY, List.of());
            } else {
                answer=answerProvider.stream(text, session.messages().stream()
                        .filter(message -> message.failureCode()==null).toList(), tenantId, onToken);
            }
            session.add(new ChatMessage(UUID.randomUUID(), ChatMessage.Role.ASSISTANT, answer.content(), Instant.now(), answer.citations()));
            ChatSession saved=store.save(session);
            metrics.timer("chat.answer","result","SUCCESS").record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
            return saved;
        } catch (RuntimeException ex) {
            String code=Failure.classify(ex).code();
            metrics.timer("chat.answer","result",code).record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
            boolean interrupted=Thread.interrupted();
            try {
                store.markFailed(messageId, code);
            } catch (RuntimeException persistenceError) {
                diagnostics.record(Diagnostics.Context.request(tenantId,ownerId,id),
                        "CHAT","PERSIST","ERROR","FAILURE_MARK_FAILED",false);
                ex.addSuppressed(persistenceError);
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            throw ex;
        }
    }

    private boolean isGreeting(String text) {
        String normalized=text.toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\s]+", "");
        return GREETINGS.contains(normalized);
    }
    public void delete(UUID id, UUID ownerId) { if (store.find(id, ownerId).isEmpty()) throw new SessionNotFoundException(id); store.delete(id, ownerId); }
    public static class SessionNotFoundException extends RuntimeException { public SessionNotFoundException(UUID id) { super("Chat session not found: "+id); } }
}
