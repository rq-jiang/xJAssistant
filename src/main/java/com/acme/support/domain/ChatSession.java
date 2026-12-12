package com.acme.support.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ChatSession {
    private final UUID id;
    private String title;
    private final Instant createdAt;
    private Instant updatedAt;
    private final List<ChatMessage> messages = new ArrayList<>();

    public ChatSession(UUID id, String title, Instant createdAt, Instant updatedAt) {
        this.id = id; this.title = title; this.createdAt = createdAt; this.updatedAt = updatedAt;
    }
    public void add(ChatMessage message) { messages.add(message); updatedAt = message.createdAt(); }
    public UUID id() { return id; }
    public String title() { return title; }
    public void title(String title) { this.title = title; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public List<ChatMessage> messages() { return List.copyOf(messages); }
}
