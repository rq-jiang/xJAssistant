package com.acme.support.diagnostics;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Confined to the RAG caller. Never holds model inputs, documents or user identifiers. */
public final class RagObservation {
    public record Attempt(int ordinal, String role, String outcome, long elapsedMs, Long firstMs,
                          Integer inputTokens, Integer outputTokens) {}
    public record Item(UUID observationId, Instant finishedAt, String outcome, String path, String mode,
                       boolean cacheError, boolean lexicalTimeout, boolean revisionChanged, boolean rankTimeout,
                       Integer vectorN, Integer lexicalN, Integer fusedN, Integer rankedN, Integer sentN,
                       long totalMs, Long cacheMs, Long embedMs, Long retrieveMs, Long selectMs, Long generateMs,
                       List<Attempt> attempts) {
        public Item { attempts = List.copyOf(attempts); }
    }
    public enum Stage { CACHE, EMBED, RETRIEVE, SELECT, GENERATE }

    private final long start = System.nanoTime();
    private final String mode;
    private final List<Attempt> attempts = new ArrayList<>(2);
    private final Map<Stage,Long> nanos = new EnumMap<>(Stage.class);
    private String path = "pending";
    private boolean cacheError, lexicalTimeout, revisionChanged, rankTimeout;
    private Integer vector, lexical, fused, ranked, sent;

    public RagObservation(String mode) { this.mode = mode; }
    public void path(String path) { this.path = path; }
    public void cacheError() { cacheError = true; }
    public void attempt(Attempt attempt) { attempts.add(attempt); }
    public void sent(int count) { sent = count; }
    public void fallback() { lexicalTimeout = true; }
    public void channels(int vector, Integer lexical, boolean stale) {
        this.vector = vector;
        this.lexical = lexical;
        this.revisionChanged = stale;
    }
    public void selected(int fused, Integer ranked, boolean timeout) {
        this.fused = fused;
        this.ranked = ranked;
        this.rankTimeout = timeout;
    }
    public static <T> T measure(RagObservation observation, Stage stage, Supplier<T> call) {
        if (observation == null) return call.get();
        long before = System.nanoTime();
        try { return call.get(); }
        finally { observation.nanos.merge(stage,System.nanoTime()-before,Long::sum); }
    }
    private Long ms(Stage stage) {
        return nanos.containsKey(stage) ? TimeUnit.NANOSECONDS.toMillis(nanos.get(stage)) : null;
    }
    public Item finish(String outcome) {
        long elapsed = System.nanoTime()-start;
        return new Item(UUID.randomUUID(), Instant.now(), outcome, path, mode, cacheError, lexicalTimeout,
                revisionChanged, rankTimeout, vector, lexical, fused, ranked, sent, TimeUnit.NANOSECONDS.toMillis(elapsed),
                ms(Stage.CACHE),ms(Stage.EMBED),ms(Stage.RETRIEVE),ms(Stage.SELECT),ms(Stage.GENERATE),attempts);
    }
}
