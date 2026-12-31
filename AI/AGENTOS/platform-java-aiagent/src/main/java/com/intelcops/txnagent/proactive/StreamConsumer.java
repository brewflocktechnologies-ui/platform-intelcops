package com.intelcops.txnagent.proactive;

import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Streaming entry point for proactive investigations (Mode C): one JSON message per exception event on
 * {@value #TOPIC}, e.g. {"tenantId":"demo","eventType":"CLEARING_DELAY","acquirerId":"ACQ-002"}.
 * It only forwards to ProactiveService, which owns detection and per-cohort-per-day de-duplication, so
 * redelivered or repeated messages never start a second investigation. Off unless STREAMING_ENABLED=true.
 */
@Configuration
@Profile("worker")
@ConditionalOnProperty(name = "agent.streaming.enabled", havingValue = "true")
public class StreamConsumer {
    public static final String TOPIC = "txn.exception-events";
    private static final Logger log = LoggerFactory.getLogger(StreamConsumer.class);

    record Event(String tenantId, String eventType, String acquirerId) {}

    private final ProactiveService proactive;
    private final JsonMapper mapper;

    public StreamConsumer(ProactiveService proactive, JsonMapper mapper) {
        this.proactive = proactive;
        this.mapper = mapper;
    }

    @Bean
    NewTopic exceptionEventsTopic() { return TopicBuilder.name(TOPIC).partitions(1).replicas(1).build(); }

    // ponytail: the topic is trusted to carry the right tenantId (internal producers only) and bad messages are
    // logged and skipped; add producer ACLs and a dead-letter topic before any shared or production broker.
    @KafkaListener(topics = TOPIC, groupId = "txn-agent")
    void onMessage(String payload) {
        try {
            Event e = mapper.readValue(payload, Event.class);
            if (e.tenantId() == null || e.tenantId().isBlank() || e.eventType() == null) throw new IllegalArgumentException("tenantId and eventType are required");
            ProactiveService.Signal s = proactive.onEvent(e.tenantId(), e.eventType(), e.acquirerId());
            log.info("Stream event {} for tenant {} -> {} (cohort {}, investigation {})", e.eventType(), e.tenantId(), s.status(), s.cohort(), s.investigationId());
        } catch (JacksonException | IllegalArgumentException bad) {
            // Not retried: a malformed message will never become valid. Other failures (database, Temporal) propagate
            // so the container's default error handler retries them.
            log.warn("Skipping invalid stream event: {}", bad.getMessage());
        }
    }
}
