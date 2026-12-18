package com.acme.support.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="chat_message")
public class ChatMessageEntity {
    @Id private UUID id;
    @ManyToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(name="session_id", nullable=false) private ChatSessionEntity session;
    @Column(nullable=false, length=20) private String role;
    @Column(nullable=false, columnDefinition="text") private String content;
    @Column(name="created_at", nullable=false) private Instant createdAt;
    @Column(name="citations_json", nullable=false, columnDefinition="text") private String citationsJson = "[]";
    @Column(name="failure_code", length=64) private String failureCode;
    public String getFailureCode() { return failureCode; }
    protected ChatMessageEntity() {}
    public ChatMessageEntity(UUID id, String role, String content, Instant createdAt, String citationsJson) { this.id=id; this.role=role; this.content=content; this.createdAt=createdAt; this.citationsJson=citationsJson; }
    public UUID getId() { return id; }
    public String getRole() { return role; }
    public String getContent() { return content; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCitationsJson() { return citationsJson; }
    public void setSession(ChatSessionEntity session) { this.session=session; }
}
