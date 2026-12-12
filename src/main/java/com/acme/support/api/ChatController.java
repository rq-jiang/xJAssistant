package com.acme.support.api;

import com.acme.support.application.ChatService;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.ChatSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ChatController {
    private final ChatService service;
    public ChatController(ChatService service) { this.service = service; }

    @GetMapping("/sessions") public List<SessionView> sessions() { return service.sessions().stream().map(SessionView::from).toList(); }
    @PostMapping("/sessions") @ResponseStatus(HttpStatus.CREATED) public SessionView create() { return SessionView.from(service.create()); }
    @GetMapping("/sessions/{id}") public SessionView get(@PathVariable UUID id) { return SessionView.from(service.get(id)); }
    @PostMapping("/sessions/{id}/messages") public SessionView send(@PathVariable UUID id, @Valid @RequestBody SendMessage request) {
        return SessionView.from(service.send(id, request.content().trim()));
    }
    @DeleteMapping("/sessions/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable UUID id) { service.delete(id); }

    public record SendMessage(@NotBlank @Size(max = 4000) String content) {}
    public record MessageView(UUID id, String role, String content, Instant createdAt) {
        static MessageView from(ChatMessage message) { return new MessageView(message.id(), message.role().name().toLowerCase(), message.content(), message.createdAt()); }
    }
    public record SessionView(UUID id, String title, Instant createdAt, Instant updatedAt, List<MessageView> messages) {
        static SessionView from(ChatSession s) { return new SessionView(s.id(), s.title(), s.createdAt(), s.updatedAt(), s.messages().stream().map(MessageView::from).toList()); }
    }
}
