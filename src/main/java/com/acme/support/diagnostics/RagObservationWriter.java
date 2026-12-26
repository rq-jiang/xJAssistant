package com.acme.support.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@ConditionalOnProperty(name={"rag.observations.enabled","diagnostics.enabled"},havingValue="true")
public class RagObservationWriter {
    private final RagObservationRepository repository;
    private final MeterRegistry metrics;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().name("rag-observations").daemon().factory());

    public RagObservationWriter(RagObservationRepository repository, MeterRegistry metrics) {
        this.repository = repository;
        this.metrics = metrics;
    }

    private void count(String reason, int n) {
        try { metrics.counter("rag.observation.write","reason",reason).increment(n); }
        catch (RuntimeException ignored) { /* Metric failures cannot affect the caller. */ }
    }

    public void submit(UUID tenant, RagObservation observation, String outcome) {
        try {
            var snapshot = observation.finish(outcome);
            executor.execute(() -> {
                try {
                    repository.append(tenant,snapshot);
                    count("committed",1);
                } catch (TransactionException e) {
                    count("unknown",1);
                } catch (RuntimeException e) {
                    count("rollback",1);
                }
            });
        } catch (RejectedExecutionException e) {
            count(executor.isShutdown() ? "shutdown" : "full",1);
        } catch (RuntimeException e) {
            count("capture_error",1);
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(5,TimeUnit.SECONDS)) return;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        count("shutdown",executor.shutdownNow().size());
    }
}
