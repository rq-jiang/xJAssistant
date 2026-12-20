package com.acme.support.diagnostics;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="diagnostics.enabled",matchIfMissing=true)
@RequestMapping("/api/admin/diagnostics")
public class DiagnosticController {
    private static final String FIELDS="""
            e.occurrence_id "occurrenceId",e.occurred_at "occurredAt",e.source,e.stage,e.level,e.code,
            e.retryable,e.summary,e.user_id "userId",e.trace_id "traceId",e.session_id "sessionId",
            e.job_id "jobId",e.event_id "eventId",e.attempt
            """;
    private static final Map<String,String> FILTERS=Map.of("userId","user_id","jobId","job_id",
            "source","source","code","code","traceId","trace_id");
    private final NamedParameterJdbcTemplate db;
    private final Diagnostics diagnostics;
    private final SecretKeySpec key;

    public DiagnosticController(NamedParameterJdbcTemplate db, Diagnostics diagnostics,
                                @Value("${spring.security.jwt.secret}") String secret) {
        this.db=db;
        this.diagnostics=diagnostics;
        this.key=new SecretKeySpec(Base64.getDecoder().decode(secret),"HmacSHA256");
    }

    private UUID tenant(Jwt jwt) { return UUID.fromString(jwt.getClaimAsString("tenant_id")); }
    private static ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }

    private byte[] sign(String binding,String payload) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(("diagnostics:"+binding+":"+payload).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    record Page(List<Map<String,Object>> items,String nextCursor) {}
    private Page page(Jwt jwt,Map<String,String> query, boolean alerts) {
        var params=new HashMap<String,Object>();
        var input=new TreeMap<>(query);
        String cursor=input.remove("cursor");
        String binding=tenant(jwt)+"/"+alerts+"/"+input;
        int limit;
        String[] position=null;
        try {
            limit=Integer.parseInt(input.getOrDefault("limit","30"));
            if (limit<1 || limit>100) throw invalid();
            input.remove("limit");
            if (cursor!=null) {
                var parts=cursor.split("~",-1);
                if (parts.length!=2 || !MessageDigest.isEqual(sign(binding,parts[0]),
                        Base64.getUrlDecoder().decode(parts[1]))) throw invalid();
                position=parts[0].split(",",-1);
                params.put("last",Timestamp.from(Instant.parse(position[1])));
                params.put("id",UUID.fromString(position[2]));
            }
        } catch (IllegalArgumentException ex) { throw invalid(); }
        String time=alerts ? "opened_at":"occurred_at";
        String id=alerts ? "id":"occurrence_id";
        Instant end=position==null ? Instant.now():Instant.parse(position[0]);
        params.put("tenant",tenant(jwt));
        String sql;
        if (alerts) {
            String status=input.getOrDefault("status","ACTIVE");
            if (!Set.of("ACTIVE","RESOLVED").contains(status) || !Set.of("status").containsAll(input.keySet())) throw invalid();
            params.put("status",status);
            sql="""
                select id,source,code,status,window_count "windowCount",opened_at "openedAt",
                updated_at "updatedAt",resolved_at "resolvedAt" from diagnostic_alert
                where tenant_id=:tenant and status=:status
                """;
        } else {
            sql="select "+FIELDS+" from diagnostic_event e "+where(input,params,end);
        }
        if (position!=null) sql+=" and ("+time+","+id+") < (:last,:id)";
        params.put("size",limit+1);
        var rows=db.queryForList(sql+" order by "+time+" desc,"+id+" desc limit :size",params);
        String next=null;
        if (rows.size()>limit) {
            rows.removeLast();
            var row=rows.getLast();
            Instant last=((Timestamp)row.get(alerts ? "openedAt":"occurredAt")).toInstant();
            String payload=end+","+last+","+row.get(alerts ? "id":"occurrenceId");
            next=payload+"~"+Base64.getUrlEncoder().withoutPadding().encodeToString(sign(binding,payload));
        }
        return new Page(rows,next);
    }

    private String where(Map<String,String> input,Map<String,Object> params,Instant end) {
        StringBuilder sql=new StringBuilder("where tenant_id=:tenant and occurred_at>=:from and occurred_at<:to");
        try {
            Instant to=Instant.parse(input.getOrDefault("to",end.toString()));
            Instant from=Instant.parse(input.getOrDefault("from",to.minus(Duration.ofDays(1)).toString()));
            if (!from.isBefore(to) || Duration.between(from,to).compareTo(Duration.ofDays(30))>0) throw invalid();
            params.put("from",Timestamp.from(from));
            params.put("to",Timestamp.from(to));
            for (var entry:input.entrySet()) {
                String name=entry.getKey(),value=entry.getValue();
                if (name.equals("from") || name.equals("to")) continue;
                String column=FILTERS.get(name);
                if (column==null) throw invalid();
                if (name.equals("traceId") ? !value.matches("[a-fA-F0-9]{32}") : !value.matches("[a-zA-Z0-9_-]{1,64}")) throw invalid();
                params.put(name,name.equals("jobId") || name.equals("userId") ? UUID.fromString(value):value);
                sql.append(" and ").append(column).append("=:").append(name);
            }
        } catch (IllegalArgumentException | java.time.DateTimeException ex) { throw invalid(); }
        return sql.toString();
    }

    @GetMapping("/events")
    Page events(@AuthenticationPrincipal Jwt jwt,@RequestParam Map<String,String> query) {
        return page(jwt,query,false);
    }

    @GetMapping("/events/{id}")
    Map<String,Object> event(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestParam Map<String,String> query) {
        if (!query.isEmpty()) throw invalid();
        var rows=db.queryForList("select "+FIELDS+"""
                ,j.parent_job_id "parentJobId" from diagnostic_event e
                left join knowledge_ingestion_job j on j.id=e.job_id
                where e.tenant_id=:tenant and e.occurrence_id=:id
                """,Map.of("tenant",tenant(jwt),"id",id));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    @GetMapping("/alerts")
    Page alerts(@AuthenticationPrincipal Jwt jwt,@RequestParam Map<String,String> query) {
        return page(jwt,query,true);
    }

    @GetMapping("/summary")
    Map<String,Object> summary(@AuthenticationPrincipal Jwt jwt,@RequestParam Map<String,String> query) {
        var params=new HashMap<String,Object>();
        params.put("tenant",tenant(jwt));
        Instant now=Instant.now();
        String condition=where(query,params,now);
        var counts=db.queryForList("select source,code,level,count(*) as n from diagnostic_event e "+
                condition+" group by source,code,level order by source,code,level",params);
        long total=counts.stream().filter(row -> !"RECOVERED".equals(row.get("code")))
                .mapToLong(row -> ((Number)row.get("n")).longValue()).sum();
        String coverage=db.queryForObject("""
                select case when bool_or(state='PARTIAL') then 'PARTIAL'
                  when bool_or(state='UNKNOWN' or (state='RUNNING' and started_at<now()-interval '60 seconds')) then 'UNKNOWN' else 'OK' end
                from diagnostic_coverage where started_at<:to and (ended_at is null or ended_at>:from)
                """,params,String.class);
        return Map.of("total",total,"counts",counts,"coverage",diagnostics.healthy()?coverage:"UNKNOWN","asOf",now);
    }
}
