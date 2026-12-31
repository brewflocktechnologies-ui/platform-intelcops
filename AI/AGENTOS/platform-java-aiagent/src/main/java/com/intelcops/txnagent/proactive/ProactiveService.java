package com.intelcops.txnagent.proactive;

import com.intelcops.txnagent.agent.InvestigationService;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.domain.Model.Cohort;
import com.intelcops.txnagent.domain.Model.Comparison;
import com.intelcops.txnagent.domain.TransactionService;
import com.intelcops.txnagent.workflows.TemporalConfig;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Mode C. A deterministic detector turns a synthetic exception event into at most one bounded investigation per
 * cohort per day. The model is never called per raw event: detection and de-duplication are plain SQL and Java.
 * This is the seam where a Kafka consumer would call onEvent() instead of the HTTP endpoint.
 */
@Service
public class ProactiveService {
    public record Signal(String signalKey, String status, String investigationId, String cohort, long affected, String message) {}

    static final Map<String, String> EVENT_TO_FINDING = Map.of("CLEARING_DELAY", "CLEARING_MISSING", "CAPTURE_DELAY", "CAPTURE_MISSING",
            "SETTLEMENT_DELAY", "SETTLEMENT_MISSING", "CLEARING_FAILURE", "CLEARING_FAILED");
    static final int MIN_COHORT = 3;

    private final TransactionService txns;
    private final InvestigationService investigations;
    private final JdbcClient jdbc;
    private final JsonMapper mapper;
    private final Clock clock;

    public ProactiveService(TransactionService txns, InvestigationService investigations, JdbcClient jdbc, JsonMapper mapper, Clock clock) {
        this.txns = txns;
        this.investigations = investigations;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.clock = clock;
    }

    public Signal onEvent(String tenant, String eventType, String acquirerId) {
        String finding = Optional.ofNullable(EVENT_TO_FINDING.get(eventType))
                .orElseThrow(() -> new IllegalArgumentException("Unsupported event type. Use one of " + EVENT_TO_FINDING.keySet()));
        Comparison cmp = txns.compare(tenant, "acquirer", finding, null);
        Cohort cohort = cmp.cohorts().stream().filter(c -> acquirerId == null || acquirerId.isBlank() || c.key().equalsIgnoreCase(acquirerId))
                .findFirst().orElse(null);
        if (cohort == null || cohort.affected() < MIN_COHORT)
            return new Signal(null, "IGNORED", null, cohort == null ? acquirerId : cohort.key(), cohort == null ? 0 : cohort.affected(),
                    "Below the threshold of " + MIN_COHORT + " affected transactions: no investigation started");

        String key = tenant + "|" + finding + "|" + cohort.key() + "|" + LocalDate.now(clock.withZone(ZoneOffset.UTC));
        int inserted = jdbc.sql("INSERT INTO proactive_signals (signal_key, tenant_id, signal_type, cohort) VALUES (?, ?, ?, ?::jsonb) ON CONFLICT DO NOTHING")
                .params(key, tenant, finding, mapper.writeValueAsString(cohort)).update();
        if (inserted == 0) {
            String existing = jdbc.sql("SELECT investigation_id::text FROM proactive_signals WHERE signal_key = ?").param(key).query(String.class).optional().orElse(null);
            return new Signal(key, "DUPLICATE", existing, cohort.key(), cohort.affected(), "This cohort already triggered an investigation today");
        }
        // L3: the event processor acts under its own read-only identity, never under a human's.
        UserContext system = new UserContext("event-processor", tenant, Set.of("txn:read", "analytics:read", "knowledge:read", "investigate"));
        String question = "Proactive investigation: " + cohort.affected() + " transactions for acquirer " + cohort.key() + " show " + finding
                + " (" + cohort.affectedRatePct() + "% of that acquirer's " + cohort.transactions() + " transactions). Compare clearing exceptions by acquirer, "
                + "establish whether this cohort is an outlier, and explain missing versus delayed for the sample transactions.";
        var started = investigations.start(system, question, cohort.sampleTransactionIds().stream().limit(2).toList(), "proactive-" + key, key,
                "PROACTIVE", finding, false, TemporalConfig.BACKGROUND);
        jdbc.sql("UPDATE proactive_signals SET investigation_id = ?::uuid WHERE signal_key = ?").params(started.investigationId(), key).update();
        return new Signal(key, "STARTED", started.investigationId(), cohort.key(), cohort.affected(), "Background investigation started");
    }
}
