package com.acme.support.api;

import com.acme.support.diagnostics.Diagnostics;
import com.acme.support.application.ChatService;
import com.acme.support.application.Failure;
import org.slf4j.MDC;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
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
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Value("${app.rag.retrieval.filter-citations:false}")
    private boolean filterCitations;
    private static final Logger log=LoggerFactory.getLogger(ChatController.class);
    private final ChatService service;
    private final ThreadPoolTaskExecutor chatStreamExecutor;
    private final java.util.concurrent.ScheduledThreadPoolExecutor heartbeat;
    public ChatController(ChatService service, java.util.concurrent.ScheduledThreadPoolExecutor heartbeat, @Qualifier("chatStreamExecutor") ThreadPoolTaskExecutor chatStreamExecutor) {
        this.heartbeat=heartbeat;
        this.service=service;
        this.chatStreamExecutor=chatStreamExecutor;
    }

    @GetMapping("/sessions") public List<SessionView> sessions(@AuthenticationPrincipal Jwt jwt) { return service.sessions(service.snapshot(userId(jwt),tenantId(jwt))).stream().map(this::view).toList(); }
    @PostMapping("/sessions") @ResponseStatus(HttpStatus.CREATED) public SessionView create(@AuthenticationPrincipal Jwt jwt) { return view(service.create(userId(jwt), tenantId(jwt))); }
    @GetMapping("/sessions/{id}") public SessionView get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return view(service.get(id, service.snapshot(userId(jwt),tenantId(jwt)))); }
    @PostMapping("/sessions/{id}/messages") public SessionView send(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SendMessage request) {
        return view(service.send(id, userId(jwt), tenantId(jwt), jwt.getId(), request.content().trim()));
    }
    @PostMapping(value="/sessions/{id}/messages/stream", produces="text/event-stream")
    public SseEmitter stream(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SendMessage request) {
        UUID ownerId=userId(jwt);
        UUID tenantId=tenantId(jwt);
        var scope=service.snapshot(ownerId,tenantId);
        String content=request.content().trim();
        SseEmitter emitter=new SseEmitter(420_000L);
        String trace=MDC.get("traceId");
        AtomicBoolean ended=new AtomicBoolean();
        var context=Diagnostics.Context.request(tenantId,ownerId,id);
        FutureTask<Void> task=new FutureTask<>(() -> {
            try (var ignored=MDC.putCloseable("traceId",trace)) {
                ChatSession session=service.stream(id, scope, jwt.getId(), content, token -> {
                    if (ended.get()) throw new CancellationException();
                    try {
                        emitter.send(SseEmitter.event().name("delta").data(Map.of("content", token)));
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
                if (ended.compareAndSet(false,true)) {
                    try {
                        emitter.send(SseEmitter.event().name("done").data(view(session)));
                    } finally {
                        emitter.complete();
                    }
                }
            } catch (Exception ex) {
                Failure failure=Failure.classify(ex);
                if (ended.compareAndSet(false,true)) {
                    diagnostics.failure(context,"STREAM",failure);
                    finishError(emitter,failure,trace);
                }
            }
            return null;
        });
        Runnable cancel=() -> {
            if (ended.compareAndSet(false,true)) {
                task.cancel(true);
                diagnostics.record(context,"STREAM","TRANSPORT","INFO","CHAT_CANCELLED",true);
            }
        };
        var pulse=heartbeat.scheduleAtFixedRate(() -> {
            if (ended.get()) return;
            try {
                emitter.send(SseEmitter.event().comment("keepalive"));
            } catch (IOException | IllegalStateException ex) {
                cancel.run();
            }
        }, 10, 10, java.util.concurrent.TimeUnit.SECONDS);
        emitter.onCompletion(() -> {
            pulse.cancel(false);
            cancel.run();
        });
        emitter.onError(ex -> cancel.run());
        emitter.onTimeout(() -> {
            if (ended.compareAndSet(false,true)) {
                task.cancel(true);
                diagnostics.record(context,"STREAM","STREAM","ERROR","CHAT_TIMEOUT",true);
                finishError(emitter,new Failure(504,"CHAT_TIMEOUT","回答超时，请重试。",true),trace);
            }
        });
        try {
            chatStreamExecutor.execute(task);
        } catch (RuntimeException ex) {
            pulse.cancel(false);
            throw ex;
        }
        return emitter;
    }
    private void finishError(SseEmitter emitter, Failure failure, String trace) {
        try {
            emitter.send(SseEmitter.event().name("error").data(failure.body(trace)));
        } catch (IOException | IllegalStateException disconnected) {
            log.debug("traceId={} client disconnected",trace);
        } finally {
            emitter.complete();
        }
    }

    @DeleteMapping("/sessions/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { service.delete(id, service.snapshot(userId(jwt),tenantId(jwt))); }

    private UUID userId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    private UUID tenantId(Jwt jwt) { return UUID.fromString(jwt.getClaimAsString("tenant_id")); }

    public record SendMessage(@NotBlank @Size(max = 4000) String content) {}
    public record MessageView(UUID id,String role,String content,Instant createdAt,List<AnswerCitation> citations,
                              String failureCode, @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT) boolean unverifiedCitation) {}
    public record SessionView(UUID id,String title,Instant createdAt,Instant updatedAt,List<MessageView> messages,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String suggestion) {}

    private SessionView view(ChatSession session) {
        return new SessionView(session.id(),session.title(),session.createdAt(),session.updatedAt(),
                session.messages().stream().map(this::messageView).toList(),session.suggestion());
    }

    private MessageView messageView(ChatMessage m) {
        var refs=filterCitations && m.role()==ChatMessage.Role.ASSISTANT
                ? CitationProjection.from(m.content(),m.citations())
                : new CitationProjection(m.citations(),false);
        return new MessageView(m.id(),m.role().name().toLowerCase(java.util.Locale.ROOT),m.content(),
                m.createdAt(),refs.items(),m.failureCode(),refs.invalid());
    }
}
