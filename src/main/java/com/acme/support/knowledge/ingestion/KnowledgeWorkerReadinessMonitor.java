package com.acme.support.knowledge.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeWorkerReadinessMonitor {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeWorkerReadinessMonitor.class);
    private final EmbeddingProvider embeddingProvider;
    private final RabbitListenerEndpointRegistry registry;
    private Boolean previousAvailability;

    public KnowledgeWorkerReadinessMonitor(EmbeddingProvider embeddingProvider, RabbitListenerEndpointRegistry registry) {
        this.embeddingProvider = embeddingProvider;
        this.registry = registry;
    }

    @Scheduled(fixedDelayString = "${app.knowledge.embedding.readiness-check-interval:10000}")
    public void synchronizeListenerState() {
        MessageListenerContainer listener = registry.getListenerContainer("knowledge-ingestion-listener");
        if (listener == null) return;
        boolean ready = embeddingProvider.isAvailable();
        if (previousAvailability == null && !ready) {
            log.warn("Knowledge ingestion consumer is waiting for embedding model {}", embeddingProvider.modelKey());
        }
        if (ready && !listener.isRunning()) {
            listener.start();
            log.info("Knowledge ingestion consumer started; embedding model {} is available", embeddingProvider.modelKey());
        } else if (!ready && listener.isRunning()) {
            listener.stop();
            log.warn("Knowledge ingestion consumer stopped because embedding model {} is unavailable", embeddingProvider.modelKey());
        }
        previousAvailability = ready;
    }
}
