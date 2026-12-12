package com.acme.support.knowledge.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class KnowledgeMessagingConfiguration {
    public static final String EXCHANGE = "knowledge.events";
    public static final String QUEUE = "knowledge.ingestion";
    public static final String ROUTING_KEY = "knowledge.ingestion.requested";
    public static final String DEAD_EXCHANGE = "knowledge.events.dlx";
    public static final String DEAD_QUEUE = "knowledge.ingestion.dead";
    public static final String DEAD_ROUTING_KEY = "knowledge.ingestion.dead";

    @Bean
    Declarables knowledgeIngestionTopology() {
        DirectExchange exchange = new DirectExchange(EXCHANGE, true, false);
        DirectExchange deadExchange = new DirectExchange(DEAD_EXCHANGE, true, false);
        Queue queue = QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_EXCHANGE)
                .deadLetterRoutingKey(DEAD_ROUTING_KEY)
                .build();
        Queue deadQueue = QueueBuilder.durable(DEAD_QUEUE).build();
        Binding ingestionBinding = BindingBuilder.bind(queue).to(exchange).with(ROUTING_KEY);
        Binding deadBinding = BindingBuilder.bind(deadQueue).to(deadExchange).with(DEAD_ROUTING_KEY);
        return new Declarables(exchange, deadExchange, queue, deadQueue, ingestionBinding, deadBinding);
    }
}
