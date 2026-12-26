package com.acme.support.diagnostics;

import com.acme.support.diagnostics.RagObservation.Attempt;
import com.acme.support.diagnostics.RagObservation.Item;
import java.util.*;
import java.util.function.Function;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name={"rag.observations.enabled","diagnostics.enabled"},havingValue="true")
public class RagObservationController {
    record Usage(Long known, int missing) {}
    record Summary(int requests, Double averageMs, long exactHits, long similarHits, int calls, Usage input, Usage output) {}
    record Snapshot(Summary summary,List<Item> items) {}

    private final RagObservationRepository repository;
    public RagObservationController(RagObservationRepository repository) { this.repository = repository; }

    private static Usage usage(List<Attempt> attempts, Function<Attempt,Integer> field) {
        long sum = 0;
        int missing = 0;
        for (var a : attempts) {
            Integer value = field.apply(a);
            if (value == null) missing++;
            else sum += value;
        }
        return new Usage(missing == attempts.size() ? null : sum, missing);
    }

    static Snapshot snapshot(List<Item> items) {
        List<Attempt> attempts = items.stream().flatMap(i -> i.attempts().stream()).toList();
        double mean = items.stream().mapToDouble(Item::totalMs).average().orElse(0);
        return new Snapshot(new Summary(items.size(),items.isEmpty() ? null : Math.round(mean*10)/10.0,
                items.stream().filter(i -> i.path().equals("exact_cache")).count(),
                items.stream().filter(i -> i.path().equals("similar_cache")).count(),
                attempts.size(),usage(attempts,Attempt::inputTokens),usage(attempts,Attempt::outputTokens)), items);
    }

    @GetMapping("/api/admin/diagnostics/rag")
    ResponseEntity<Snapshot> recent(@AuthenticationPrincipal Jwt jwt, @RequestParam Map<String,String> params,
                                   @RequestBody(required=false) byte[] body) {
        if (!params.isEmpty() || body != null) return ResponseEntity.badRequest().build();
        try {
            UUID tenant = UUID.fromString(jwt.getClaimAsString("tenant_id"));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(snapshot(repository.recent(tenant)));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore()).build();
        }
    }
}
