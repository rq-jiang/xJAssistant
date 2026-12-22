package com.acme.support.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ChatSession {
    // Only returned by the originating request. Never restored as authorization.
    private String suggestion;
    public String suggestion(){return suggestion;}
    public void suggest(String value){suggestion=value;}
    private final UUID id;
    private final UUID ownerId;
    private final UUID tenantId;
    private String title;
    private final Instant createdAt;
    private Instant updatedAt;
    private final List<ChatMessage> messages = new ArrayList<>();

    public ChatSession(UUID id, UUID ownerId, UUID tenantId, String title, Instant createdAt, Instant updatedAt) {
        this.id = id; this.ownerId = ownerId; this.tenantId = tenantId; this.title = title; this.createdAt = createdAt; this.updatedAt = updatedAt;
    }
    public void add(ChatMessage message) { messages.add(message); updatedAt = message.createdAt(); }
    public UUID id() { return id; }
    public UUID ownerId() { return ownerId; }
    public UUID tenantId() { return tenantId; }
    public String title() { return title; }
    public void title(String title) { this.title = title; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public List<ChatMessage> messages() { return List.copyOf(messages); }
}
