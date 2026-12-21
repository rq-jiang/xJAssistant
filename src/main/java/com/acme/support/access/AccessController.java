package com.acme.support.access;

import com.acme.support.access.AccessService.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/admin/access")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class AccessController {
    private final JdbcTemplate db;
    private final AccessService access;

    public AccessController(JdbcTemplate db,AccessService access) { this.db=db; this.access=access; }

    private Actor actor(Jwt jwt) {
        var actor=new Actor(UUID.fromString(jwt.getClaimAsString("tenant_id")),UUID.fromString(jwt.getSubject()));
        access.check(actor,true);
        return actor;
    }

    @GetMapping("/users")
    public Object users(@AuthenticationPrincipal Jwt jwt) {
        UUID tenant=actor(jwt).tenant();
        return Map.of("revision",access.revision(tenant),"items",db.queryForList(
                "SELECT id,username AS name FROM app_user WHERE tenant_id=? AND enabled ORDER BY username",tenant));
    }

    @GetMapping("/subjects")
    public Object subjects(@AuthenticationPrincipal Jwt jwt) {
        UUID tenant=actor(jwt).tenant();
        var rows=db.query("""
                SELECT s.id,s.type,s.name,ARRAY(SELECT user_id FROM access_member m
                   WHERE m.tenant_id=s.tenant_id AND m.subject_id=s.id ORDER BY user_id) AS users
                FROM access_subject s WHERE s.tenant_id=? AND enabled ORDER BY type,name
                """,(rs,i)->Map.of("id",rs.getObject(1),"type",rs.getString(2),"name",rs.getString(3),
                                    "memberIds",rs.getArray(4).getArray()),tenant);
        return Map.of("revision",access.revision(tenant),"items",rows);
    }

    @PostMapping("/subjects") @Transactional
    public Object create(@AuthenticationPrincipal Jwt jwt,@RequestBody Subject body) {
        return access.create(actor(jwt),body);
    }

    @PutMapping("/subjects/{id}/members") @Transactional
    public Object members(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Members body) {
        return Map.of("revision",access.members(actor(jwt),id,body));
    }

    @GetMapping("/libraries/{id}")
    public Library library(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return access.library(actor(jwt).tenant(),id);
    }

    @PutMapping("/libraries/{id}") @Transactional
    public Object grant(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Library body) {
        return Map.of("revision",access.grant(actor(jwt),id,body));
    }

    @GetMapping("/audit")
    public Object audit(@AuthenticationPrincipal Jwt jwt,@RequestParam(required=false) UUID beforeId,
                        @RequestParam(required=false) Instant beforeTime) {
        UUID tenant=actor(jwt).tenant();
        if ((beforeId==null)!=(beforeTime==null)) throw new Denied(400);
        var rows=db.queryForList("""
                SELECT id,created_at AS "time",actor_id,revision,action,object_id,
                       before_state::text AS "before",after_state::text AS "after",trace_id
                FROM access_audit WHERE tenant_id=? AND
                  (created_at,id)<(coalesce(?::timestamptz,'infinity'),?::uuid)
                ORDER BY created_at DESC,id DESC LIMIT 51
                """,tenant,beforeTime==null?null:java.sql.Timestamp.from(beforeTime),beforeId);
        rows.forEach(row->row.put("time",((java.sql.Timestamp)row.get("time")).toInstant().toString()));
        return Map.of("items",rows.subList(0,Math.min(50,rows.size())),"more",rows.size()>50);
    }
}
