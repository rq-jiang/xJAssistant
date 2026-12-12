package com.acme.support.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "chat_session")
public class ChatSessionEntity {
    @Id private UUID id;
    @Column(name="owner_user_id", nullable=false) private UUID ownerId;
    @Column(name="tenant_id", nullable=false) private UUID tenantId;
    @Column(nullable=false, length=200) private String title;
    @Column(name="created_at", nullable=false) private Instant createdAt;
    @Column(name="updated_at", nullable=false) private Instant updatedAt;
    @OneToMany(mappedBy="session", cascade=CascadeType.ALL, orphanRemoval=true, fetch=FetchType.LAZY)
    @OrderBy("createdAt ASC") private List<ChatMessageEntity> messages = new ArrayList<>();

    protected ChatSessionEntity() {}
    public ChatSessionEntity(UUID id, UUID ownerId, UUID tenantId, String title, Instant createdAt, Instant updatedAt) {
        this.id=id; this.ownerId=ownerId; this.tenantId=tenantId; this.title=title; this.createdAt=createdAt; this.updatedAt=updatedAt;
    }
    public UUID getId() { return id; }
    public UUID getOwnerId() { return ownerId; }
    public UUID getTenantId() { return tenantId; }
    public String getTitle() { return title; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public List<ChatMessageEntity> getMessages() { return messages; }
    public void setTitle(String title) { this.title=title; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt=updatedAt; }
    public void addMessage(ChatMessageEntity message) { messages.add(message); message.setSession(this); }
}
