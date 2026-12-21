package com.acme.support.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.MDC;
import java.util.*;

@Service
public class AccessService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final io.micrometer.core.instrument.MeterRegistry metrics;

    public AccessService(JdbcTemplate db, ObjectMapper json, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.db=db;
        this.json=json;
        this.metrics=metrics;
    }

    public record Actor(UUID tenant, UUID user) {}
    public static class Denied extends RuntimeException {
        public final int status;
        public Denied(int status) { this.status=status; }
    }

    public void check(Actor a, boolean admin) {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM app_user WHERE tenant_id=? AND id=? AND enabled
                  AND (NOT ? OR role='ADMIN'))
                """,Boolean.class,a.tenant,a.user,admin))) {
            metrics.counter("access.denied").increment();
            throw new Denied(403);
        }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public AccessScope snapshot(UUID tenant, UUID user) {
        try {
            check(new Actor(tenant,user),false);
            var libraries=db.queryForList("""
                    SELECT b.id FROM knowledge_base b WHERE b.tenant_id=? AND
                    (b.visibility='PUBLIC' OR EXISTS (
                        SELECT 1 FROM library_grant g JOIN access_subject s
                          ON (s.tenant_id,s.id)=(g.tenant_id,g.subject_id)
                        JOIN access_member m ON (m.tenant_id,m.subject_id)=(g.tenant_id,g.subject_id)
                        WHERE g.tenant_id=b.tenant_id AND g.library_id=b.id AND s.enabled AND m.user_id=?))
                    """,
                    UUID.class,tenant,user);
            long knowledge=db.queryForObject("SELECT coalesce((SELECT revision FROM tenant_knowledge_revision WHERE tenant_id=?),1)",Long.class,tenant);
            return new AccessScope(tenant,user,revision(tenant),knowledge,Set.copyOf(libraries));
        } catch (org.springframework.dao.DataAccessException e) {
            metrics.counter("access.query.errors").increment();
            throw e;
        }
    }

    public long revision(UUID tenant) {
        return db.queryForObject("SELECT coalesce((SELECT revision FROM access_revision WHERE tenant_id=?),1)",Long.class,tenant);
    }

    public long lock(Actor a, Long expected) {
        db.update("INSERT INTO access_revision(tenant_id) VALUES (?) ON CONFLICT DO NOTHING",a.tenant);
        long current=db.queryForObject("SELECT revision FROM access_revision WHERE tenant_id=? FOR UPDATE",Long.class,a.tenant);
        check(a,true);
        if (expected!=null && expected!=current) throw new Denied(409);
        return current;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    public long audit(Actor a, String action, UUID id, Object before, Object after) {
        long next=db.queryForObject("UPDATE access_revision SET revision=revision+1 WHERE tenant_id=? RETURNING revision",Long.class,a.tenant);
        db.update("""
                INSERT INTO access_audit(id,tenant_id,actor_id,revision,action,object_id,before_state,after_state,trace_id)
                VALUES (?,?,?,?,?,?,?::jsonb,?::jsonb,?)
                """,UUID.randomUUID(),a.tenant,a.user,next,action,id,encode(before),encode(after),MDC.get("traceId"));
        return next;
    }

    public record Members(List<UUID> memberIds, Long revision) {}
    public record Library(String visibility, List<UUID> subjectIds, Long revision) {}
    public record Subject(String type, String name, Long revision) {}

    public Library library(UUID tenant, UUID id) {
        String mode=db.queryForList("SELECT visibility FROM knowledge_base WHERE tenant_id=? AND id=?",String.class,tenant,id)
                .stream().findFirst().orElseThrow(()->new Denied(404));
        return new Library(mode,db.queryForList("SELECT subject_id FROM library_grant WHERE tenant_id=? AND library_id=? ORDER BY subject_id",UUID.class,tenant,id),revision(tenant));
    }

    public Map<String,Object> create(Actor a, Subject body) {
        if (body.revision==null || body.name==null || body.name.isBlank() || body.name.length()>100 ||
                !("DEPARTMENT".equals(body.type) || "ROLE".equals(body.type))) throw new Denied(400);
        lock(a,body.revision);
        UUID id=UUID.randomUUID();
        var state=Map.of("type",body.type,"name",body.name.strip());
        db.update("INSERT INTO access_subject(tenant_id,id,type,name) VALUES (?,?,?,?)",a.tenant,id,body.type,body.name.strip());
        return Map.of("id",id,"revision",audit(a,"CREATE_SUBJECT",id,Map.of(),state));
    }

    private void validate(UUID tenant,List<UUID> ids,boolean users) {
        if (ids==null || ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size()!=ids.size()) throw new Denied(400);
        String sql=users ? "SELECT count(*) FROM app_user WHERE tenant_id=? AND enabled AND id=ANY(?)"
                         : "SELECT count(*) FROM access_subject WHERE tenant_id=? AND enabled AND id=ANY(?)";
        if (db.queryForObject(sql,Integer.class,tenant,new SqlArrayValue("uuid",ids.toArray()))!=ids.size()) throw new Denied(404);
    }

    public long members(Actor a,UUID id,Members body) {
        if (body.revision==null) throw new Denied(400);
        long current=lock(a,body.revision);
        if (db.queryForList("SELECT id FROM access_subject WHERE tenant_id=? AND id=? AND enabled",UUID.class,a.tenant,id).isEmpty())
            throw new Denied(404);
        validate(a.tenant,body.memberIds,true);
        var before=db.queryForList("SELECT user_id FROM access_member WHERE tenant_id=? AND subject_id=? ORDER BY user_id",UUID.class,a.tenant,id);
        if (Set.copyOf(before).equals(Set.copyOf(body.memberIds))) return current;
        db.update("DELETE FROM access_member WHERE tenant_id=? AND subject_id=?",a.tenant,id);
        db.update("INSERT INTO access_member SELECT ?,?,unnest(?)",a.tenant,id,new SqlArrayValue("uuid",body.memberIds.toArray()));
        return audit(a,"MEMBERS",id,before,body.memberIds);
    }

    public long grant(Actor a,UUID id,Library body) {
        if (body.revision==null || !("PUBLIC".equals(body.visibility) || "RESTRICTED".equals(body.visibility))) throw new Denied(400);
        long current=lock(a,body.revision);
        Library before=library(a.tenant,id);
        validate(a.tenant,body.subjectIds,false);
        if ("PUBLIC".equals(body.visibility) && !body.subjectIds.isEmpty()) throw new Denied(400);
        if (before.visibility.equals(body.visibility) && Set.copyOf(before.subjectIds).equals(Set.copyOf(body.subjectIds))) return current;
        db.update("UPDATE knowledge_base SET visibility=? WHERE tenant_id=? AND id=?",body.visibility,a.tenant,id);
        db.update("DELETE FROM library_grant WHERE tenant_id=? AND library_id=?",a.tenant,id);
        db.update("INSERT INTO library_grant SELECT ?,?,unnest(?)",a.tenant,id,new SqlArrayValue("uuid",body.subjectIds.toArray()));
        return audit(a,"LIBRARY",id,before,body);
    }
}
