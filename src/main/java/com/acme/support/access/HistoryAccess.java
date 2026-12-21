package com.acme.support.access;

import com.acme.support.application.ChatSessionStore;
import com.acme.support.domain.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class HistoryAccess {
    private final JdbcTemplate db;
    private final ChatSessionStore store;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    public HistoryAccess(JdbcTemplate db,ChatSessionStore store,io.micrometer.core.instrument.MeterRegistry metrics) {
        this.db=db;
        this.store=store;
        this.metrics=metrics;
    }

    public record Projection(ChatSession view,List<ChatMessage> context,Set<UUID> dependencies) {}

    private Map<UUID,UUID> documents(UUID tenant,List<ChatMessage> messages) {
        var ids=messages.stream().flatMap(m->m.citations().stream()).map(AnswerCitation::documentId)
                .filter(Objects::nonNull).distinct().toArray();
        Map<UUID,UUID> result=new HashMap<>();
        if (ids.length>0) db.query("SELECT id,knowledge_base_id FROM knowledge_document WHERE tenant_id=? AND id=ANY(?)",
                rs->{ result.put(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)); },tenant,new SqlArrayValue("uuid",ids));
        return result;
    }

    private Map<UUID,UUID> versions(UUID tenant,List<ChatMessage> messages) {
        var ids=messages.stream().flatMap(m->m.citations().stream()).map(AnswerCitation::chunkId)
                .filter(Objects::nonNull).distinct().toArray();
        Map<UUID,UUID> versions=new HashMap<>();
        if (ids.length>0) db.query("""
                SELECT c.id,c.document_version_id FROM knowledge_chunk c
                JOIN knowledge_document_version v ON v.id=c.document_version_id
                JOIN knowledge_document d ON d.id=v.document_id AND d.tenant_id=c.tenant_id
                WHERE c.tenant_id=? AND c.id=ANY(?)
                """,rs->{ versions.put(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)); },
                tenant,new SqlArrayValue("uuid",ids));
        return versions;
    }

    private ChatMessage locate(ChatMessage message,Map<UUID,UUID> versions) {
        if (message.citations().isEmpty()) return message;
        List<AnswerCitation> result=new ArrayList<>();
        for (var ref:message.citations()) {
            String status=ref.documentVersionId()==null?"LEGACY":
                    ref.documentVersionId().equals(versions.get(ref.chunkId()))?"EXACT":"UNAVAILABLE";
            result.add(ref.located(result.size()+1,status));
        }
        return new ChatMessage(message.id(),message.role(),message.content(),message.createdAt(),result,message.failureCode());
    }

    // Only the unmodified session is saved. Redactions are local to this request.
    public Projection project(ChatSession raw,AccessScope scope) {
        var messages=raw.messages();
        var docs=documents(scope.tenantId(),messages);
        var versions=versions(scope.tenantId(),messages);
        Map<UUID,Set<UUID>> saved=new HashMap<>();
        if (!messages.isEmpty()) db.query("""
                SELECT a.message_id,a.library_ids FROM chat_answer_scope a
                JOIN chat_message m ON m.id=a.message_id WHERE a.tenant_id=? AND m.session_id=?
                """,rs->{ saved.put(rs.getObject(1,UUID.class),Set.of((UUID[])rs.getArray(2).getArray())); },
                scope.tenantId(),raw.id());
        int boundary=messages.size();
        int turn=0;
        Map<UUID,Set<UUID>> sources=new HashMap<>();
        for (int i=0;i<messages.size();i++) {
            ChatMessage m=messages.get(i);
            if (m.role()!=ChatMessage.Role.ASSISTANT) continue;
            var required=new HashSet<>(saved.getOrDefault(m.id(),Set.of()));
            for (var citation:m.citations()) required.add(docs.get(citation.documentId()));
            if ((!saved.containsKey(m.id()) && required.isEmpty()) || required.contains(null)
                    || !scope.libraries().containsAll(required)) {
                boundary=turn;
                metrics.counter("access.history.hidden").increment();
                break;
            }
            sources.put(m.id(),required);
            turn=i+1;
        }
        ChatSession view=new ChatSession(raw.id(),raw.ownerId(),raw.tenantId(),
                boundary==messages.size()?raw.title():"受限会话",raw.createdAt(),raw.updatedAt());
        List<ChatMessage> context=new ArrayList<>();
        for (int i=0;i<messages.size();i++) {
            var m=messages.get(i);
            if (i>=boundary) view.add(new ChatMessage(m.id(),m.role(),"内容因资料权限已隐藏",m.createdAt()));
            else {
                view.add(locate(m,versions));
                if (m.failureCode()==null) context.add(m);
            }
        }
        Set<UUID> dependencies=new HashSet<>();
        context.stream().skip(Math.max(0,context.size()-8)).forEach(m->dependencies.addAll(sources.getOrDefault(m.id(),Set.of())));
        return new Projection(view,context,dependencies);
    }

    @Transactional
    public ChatSession saveAnswer(ChatSession raw,ChatMessage answer,Set<UUID> history,AccessScope scope) {
        var required=new HashSet<UUID>();
        required.addAll(history);
        if (!answer.citations().isEmpty()) {
            var docs=documents(scope.tenantId(),List.of(answer));
            for (var citation:answer.citations()) {
                UUID id=docs.get(citation.documentId());
                if (id==null || !scope.libraries().contains(id)) throw new AccessService.Denied(403);
                required.add(id);
            }
        }
        raw.add(answer);
        ChatSession result=store.save(raw);
        db.update("INSERT INTO chat_answer_scope(message_id,tenant_id,library_ids) VALUES (?,?,?)",
                answer.id(),scope.tenantId(),new SqlArrayValue("uuid",required.toArray()));
        return result;
    }
}
