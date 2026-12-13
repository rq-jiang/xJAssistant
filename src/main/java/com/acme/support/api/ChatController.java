package com.acme.support.api;

import com.acme.support.application.ChatService;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.AnswerCitation;
import com.acme.support.domain.ChatSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ChatController {
    private static final Logger log=LoggerFactory.getLogger(ChatController.class);
    private final ChatService service;
    private final ThreadPoolTaskExecutor chatStreamExecutor;
    public ChatController(ChatService service, @Qualifier("chatStreamExecutor") ThreadPoolTaskExecutor chatStreamExecutor) {
        this.service=service;
        this.chatStreamExecutor=chatStreamExecutor;
    }

    @GetMapping("/sessions") public List<SessionView> sessions(@AuthenticationPrincipal Jwt jwt) { return service.sessions(userId(jwt)).stream().map(SessionView::from).toList(); }
    @PostMapping("/sessions") @ResponseStatus(HttpStatus.CREATED) public SessionView create(@AuthenticationPrincipal Jwt jwt) { return SessionView.from(service.create(userId(jwt), tenantId(jwt))); }
    @GetMapping("/sessions/{id}") public SessionView get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return SessionView.from(service.get(id, userId(jwt))); }
    @PostMapping("/sessions/{id}/messages") public SessionView send(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SendMessage request) {
        return SessionView.from(service.send(id, userId(jwt), tenantId(jwt), request.content().trim()));
    }
    @PostMapping(value="/sessions/{id}/messages/stream", produces="text/event-stream")
    public SseEmitter stream(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SendMessage request) {
        UUID ownerId=userId(jwt);
        UUID tenantId=tenantId(jwt);
        String content=request.content().trim();
        SseEmitter emitter=new SseEmitter(420_000L);
        chatStreamExecutor.execute(() -> {
            try {
                ChatSession session=service.stream(id, ownerId, tenantId, content, token -> {
                    try {
                        emitter.send(SseEmitter.event().name("delta").data(Map.of("content", token)));
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
                emitter.send(SseEmitter.event().name("done").data(SessionView.from(session)));
                emitter.complete();
            } catch (Exception ex) {
                log.error("Streaming chat response failed for session {}", id, ex);
                try {
                    emitter.send(SseEmitter.event().name("error").data(Map.of("message", "生成回答时发生错误，请稍后重试。")));
                } catch (IOException ignored) {
                    // The client may have closed the stream.
                }
                emitter.complete();
            }
        });
        return emitter;
    }
    @DeleteMapping("/sessions/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { service.delete(id, userId(jwt)); }

    private UUID userId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    private UUID tenantId(Jwt jwt) { return UUID.fromString(jwt.getClaimAsString("tenant_id")); }

    public record SendMessage(@NotBlank @Size(max = 4000) String content) {}
    public record MessageView(UUID id, String role, String content, Instant createdAt, List<AnswerCitation> citations) {
        static MessageView from(ChatMessage message) { return new MessageView(message.id(), message.role().name().toLowerCase(), message.content(), message.createdAt(), message.citations()); }
    }
    public record SessionView(UUID id, String title, Instant createdAt, Instant updatedAt, List<MessageView> messages) {
        static SessionView from(ChatSession s) { return new SessionView(s.id(), s.title(), s.createdAt(), s.updatedAt(), s.messages().stream().map(MessageView::from).toList()); }
    }
}
