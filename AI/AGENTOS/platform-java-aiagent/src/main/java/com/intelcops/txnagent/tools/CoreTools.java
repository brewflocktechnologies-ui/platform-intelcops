package com.intelcops.txnagent.tools;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.domain.Model.*;
import com.intelcops.txnagent.domain.TransactionService;
import com.intelcops.txnagent.guardrails.Guardrails;
import com.intelcops.txnagent.memory.MemoryService;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.intelcops.txnagent.tools.AgentTool.readOnly;

/** The initial trusted tool catalogue. Tools call domain services only: no repository or SQL access from here. */
@Configuration
public class CoreTools {
    static final String TXN_ID = "TXN-\\d{4}-\\d{6}";
    static final String CODE = "[A-Za-z_]{2,40}";

    public record TxnRef(@NotBlank @Pattern(regexp = TXN_ID, message = "must look like TXN-2026-000001") String transactionId) {}

    public record SearchIn(@Size(max = 40) String transactionId, @Size(max = 80) String merchant, @Size(max = 20) String acquirerId,
                           @Size(max = 20) String paymentRail, @Size(max = 20) String eventType, @Size(max = 20) String status,
                           @PositiveOrZero BigDecimal minAmount, @PositiveOrZero BigDecimal maxAmount, Instant from, Instant to,
                           @Min(1) @Max(8760) Integer lastHours, @Pattern(regexp = CODE) String exceptionCode,
                           @Min(1) @Max(50) Integer limit, @Min(0) Integer offset) {}

    public record ExceptionsIn(@Pattern(regexp = CODE) String exceptionCode, @Size(max = 20) String acquirerId,
                               @Min(1) @Max(8760) Integer lastHours, @Min(1) @Max(50) Integer limit) {}

    public record MetricsIn(@Size(max = 20) String acquirerId, @Min(1) @Max(8760) Integer lastHours) {}

    public record CompareIn(@Pattern(regexp = "acquirer|merchant|payment_rail|source_system|status") String dimension,
                            @Pattern(regexp = CODE) String exceptionCode, @Min(1) @Max(8760) Integer lastHours) {}

    public record KnowledgeIn(@NotBlank @Size(max = 300) String query, @Min(1) @Max(8) Integer limit) {}

    public record NoInput() {}

    public record Found<T>(boolean found, String transactionId, T data) {}

    public record Validation(String transactionId, boolean found, boolean valid, Map<String, String> stages, List<Finding> findings) {}

    public record ExceptionRow(String transactionId, String acquirerId, String merchantName, BigDecimal amount, String currency,
                               String status, Instant createdAt, List<String> exceptionCodes) {}

    public record Exceptions(long totalMatching, Map<String, Long> countsByCode, List<ExceptionRow> transactions) {}

    public record Health(boolean database, long transactions, long events, boolean killSwitch, String modelAlias, String gateway) {}

    private final TransactionService txns;
    private final Clock clock;
    private final int maxRecords;

    public CoreTools(TransactionService txns, Clock clock, AppProperties props) {
        this.txns = txns;
        this.clock = clock;
        this.maxRecords = props.limits().maxRecords();
    }

    private TxnQuery query(String acquirer, Integer lastHours, String code) {
        return new TxnQuery(null, null, acquirer, null, null, null, null, null,
                lastHours == null ? null : clock.instant().minus(Duration.ofHours(lastHours)), null, code, null, null);
    }

    @Bean
    AgentTool<SearchIn, Page> transactionSearch() {
        return readOnly("transaction.search", "Search transactions by id fragment, merchant, acquirer, rail, event type, status, amount range, "
                        + "time window (from/to ISO-8601 or lastHours) and lifecycle finding code (exact or prefix, e.g. CLEARING_MISSING or CAPTURE; ANY for any exception). "
                        + "Returns matching transactions with their lifecycle finding codes and the total count.", "txn:read", "R0", true,
                SearchIn.class, Page.class, (in, u) -> txns.search(u.tenantId(), new TxnQuery(in.transactionId(), in.merchant(), in.acquirerId(),
                        in.paymentRail(), in.eventType(), in.status(), in.minAmount(), in.maxAmount(),
                        in.from() != null ? in.from() : in.lastHours() == null ? null : clock.instant().minus(Duration.ofHours(in.lastHours())),
                        in.to(), in.exceptionCode(), in.limit(), in.offset()), 20, maxRecords));
    }

    @Bean
    AgentTool<TxnRef, Found> transactionDetails() {
        return readOnly("transaction.details", "Full record of one transaction: fields, every lifecycle event, stage status, "
                        + "deterministic lifecycle findings and related transactions.", "txn:read", "R0", false, TxnRef.class, Found.class,
                (in, u) -> txns.detail(u.tenantId(), in.transactionId()).map(d -> new Found<>(true, in.transactionId(), d))
                        .orElseGet(() -> new Found<>(false, in.transactionId(), null)));
    }

    @Bean
    AgentTool<TxnRef, Found> transactionTimeline() {
        return readOnly("transaction.timeline", "Chronological lifecycle events of one transaction with event ids, timestamps, "
                        + "ingestion timestamps, amounts and response codes.", "txn:read", "R0", true, TxnRef.class, Found.class,
                (in, u) -> txns.timeline(u.tenantId(), in.transactionId()).map(t -> new Found<>(true, in.transactionId(), t.events()))
                        .orElseGet(() -> new Found<>(false, in.transactionId(), null)));
    }

    @Bean
    AgentTool<TxnRef, Found> transactionRelated() {
        return readOnly("transaction.related", "Transactions related to the given one through original, root or correlation references "
                        + "(refunds, re-attempts, reversals).", "txn:read", "R0", true, TxnRef.class, Found.class,
                (in, u) -> new Found<>(txns.detail(u.tenantId(), in.transactionId()).isPresent(), in.transactionId(), txns.related(u.tenantId(), in.transactionId())));
    }

    @Bean
    AgentTool<TxnRef, Validation> lifecycleValidate() {
        return readOnly("lifecycle.validate", "Deterministically validates one transaction's lifecycle against the SLA rules. Returns each stage as "
                        + "PRESENT, PENDING (delayed but within SLA), MISSING (SLA breached), FAILED, DECLINED or NOT_EXPECTED, plus findings with evidence event ids. "
                        + "This is the authority on missing versus delayed stages.", "txn:read", "R1", true, TxnRef.class, Validation.class,
                (in, u) -> txns.timeline(u.tenantId(), in.transactionId())
                        .map(t -> new Validation(in.transactionId(), true, t.findings().stream().noneMatch(TransactionService::isException), t.stages(), t.findings()))
                        .orElseGet(() -> new Validation(in.transactionId(), false, false, Map.of(), List.of())));
    }

    @Bean
    AgentTool<ExceptionsIn, Exceptions> lifecycleExceptions() {
        return readOnly("lifecycle.exceptions", "Lists transactions with lifecycle exceptions, optionally filtered by finding code (exact or prefix), "
                        + "acquirer and time window, with counts per exception code.", "txn:read", "R1", true, ExceptionsIn.class, Exceptions.class,
                (in, u) -> {
                    TxnQuery q = query(in.acquirerId(), in.lastHours(), in.exceptionCode() == null ? "ANY" : in.exceptionCode());
                    Page<TxnSummary> page = txns.search(u.tenantId(), new TxnQuery(null, null, q.acquirerId(), null, null, null, null, null,
                            q.from(), null, q.exceptionCode(), in.limit(), null), 20, maxRecords);
                    return new Exceptions(page.total(), txns.metrics(u.tenantId(), query(in.acquirerId(), in.lastHours(), null)).exceptionsByCode(),
                            page.items().stream().map(s -> new ExceptionRow(s.transaction().transactionId(), s.transaction().acquirerId(),
                                    s.transaction().merchantName(), s.transaction().amount(), s.transaction().currency(),
                                    s.transaction().transactionStatus(), s.transaction().createdAt(), s.findingCodes())).toList());
                });
    }

    @Bean
    AgentTool<MetricsIn, Metrics> analyticsMetrics() {
        return readOnly("analytics.metrics", "Aggregate metrics: transaction and event counts, total value per currency, counts by status "
                        + "and by lifecycle exception code, optionally for one acquirer or a recent time window.", "analytics:read", "R1", true,
                MetricsIn.class, Metrics.class, (in, u) -> txns.metrics(u.tenantId(), query(in.acquirerId(), in.lastHours(), null)));
    }

    @Bean
    AgentTool<CompareIn, Comparison> analyticsCompare() {
        return readOnly("analytics.compare", "Groups transactions by a dimension (acquirer, merchant, payment_rail, source_system, status) and ranks the cohorts "
                        + "by how many transactions carry the given lifecycle finding code (any exception when omitted). Names the largest affected cohort.",
                "analytics:read", "R1", false, CompareIn.class, Comparison.class,
                (in, u) -> txns.compare(u.tenantId(), in.dimension(), in.exceptionCode(), query(null, in.lastHours(), null)));
    }

    @Bean
    AgentTool<KnowledgeIn, List> knowledgeSearch(MemoryService memory) {
        return readOnly("knowledge.search", "Searches approved knowledge: lifecycle documentation, response code dictionary, SLA definitions, "
                        + "runbooks and reviewed past investigations. Results carry their source for citation.", "knowledge:read", "R0", true,
                KnowledgeIn.class, List.class, (in, u) -> memory.search(u, in.query(), in.limit() == null ? 4 : in.limit()));
    }

    @Bean
    AgentTool<NoInput, Health> platformHealth(JdbcClient jdbc, Guardrails guardrails, AppProperties props) {
        return readOnly("platform.health", "Reports data platform health: database reachability, record counts, kill switch state and the configured model alias.",
                "txn:read", "R0", false, NoInput.class, Health.class, (in, u) -> new Health(true,
                        jdbc.sql("SELECT count(*) FROM transactions WHERE tenant_id = ?").param(u.tenantId()).query(Long.class).single(),
                        jdbc.sql("SELECT count(*) FROM transaction_events WHERE tenant_id = ?").param(u.tenantId()).query(Long.class).single(),
                        guardrails.killSwitch(), props.llm().model(), props.llm().gateway()));
    }
}
