package com.acme.support.domain;

import java.time.Instant;
import java.util.UUID;

public record ChatMessage(UUID id, Role role, String content, Instant createdAt, java.util.List<AnswerCitation> citations, String failureCode) {
    public ChatMessage(UUID id, Role role, String content, Instant createdAt, java.util.List<AnswerCitation> citations) {
        this(id, role, content, createdAt, citations, null);
    }
    public ChatMessage(UUID id, Role role, String content, Instant createdAt) {
        this(id, role, content, createdAt, java.util.List.of());
    }
    public ChatMessage { citations = citations == null ? java.util.List.of() : java.util.List.copyOf(citations); }
    public enum Role { USER, ASSISTANT }
}
