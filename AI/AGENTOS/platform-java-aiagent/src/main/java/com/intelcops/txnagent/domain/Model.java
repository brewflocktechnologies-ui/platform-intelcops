package com.intelcops.txnagent.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Domain records. Pure Java: nothing here may depend on Spring AI, Temporal or JDBC. */
public final class Model {
    private Model() {}

    public record Txn(String transactionId, String originalTransactionId, String rootTransactionId, String correlationId,
                      String merchantId, String merchantName, String acquirerId, String paymentRail, BigDecimal amount,
                      String currency, String transactionStatus, Instant createdAt, String sourceSystem,
                      String customerReferenceMasked) {}

    public record TxnEvent(String eventId, String transactionId, String eventType, String eventStatus,
                           Instant eventTimestamp, Instant ingestionTimestamp, BigDecimal amount, String currency,
                           String responseCode, String sourceSystem, String correlationId, String description) {}

    public record LifecycleRule(String ruleId, String fromStage, String toStage, int slaHours, String severity, int version) {}

    /** A deterministic lifecycle observation. eventIds are the evidence. */
    public record Finding(String code, String severity, String message, List<String> eventIds) {}

    /** stage -> PRESENT | MISSING | PENDING | FAILED | DECLINED | NOT_EXPECTED */
    public record Timeline(String transactionId, List<TxnEvent> events, Map<String, String> stages, List<Finding> findings) {}

    public record RelatedTxn(Txn transaction, String relationType) {}

    public record TxnDetail(Txn transaction, Timeline timeline, List<RelatedTxn> related) {}

    public record TxnQuery(String transactionId, String merchant, String acquirerId, String paymentRail, String eventType,
                           String status, BigDecimal minAmount, BigDecimal maxAmount, Instant from, Instant to,
                           String exceptionCode, Integer limit, Integer offset) {
        public int limitOr(int dflt, int max) { return Math.max(1, Math.min(limit == null ? dflt : limit, max)); }
        public int offsetOr0() { return offset == null ? 0 : Math.max(0, offset); }
    }

    /** findingCodes holds every lifecycle code; exceptionCodes only those that count as exceptions. */
    public record TxnSummary(Txn transaction, List<String> findingCodes, List<String> exceptionCodes) {}

    public record Page<T>(List<T> items, long total, int limit, int offset) {}

    public record Metrics(long totalTransactions, long totalEvents, Map<String, BigDecimal> totalValueByCurrency,
                          Map<String, Long> transactionsByStatus, Map<String, Long> exceptionsByCode,
                          long transactionsWithExceptions, long successfulTransactions, long failedTransactions,
                          long orphanEvents) {}

    public record Cohort(String key, long transactions, long affected, BigDecimal affectedValue, String currency,
                         BigDecimal affectedRatePct, List<String> sampleTransactionIds) {}

    public record Comparison(String dimension, String exceptionCode, List<Cohort> cohorts, String largestCohort) {}
}
