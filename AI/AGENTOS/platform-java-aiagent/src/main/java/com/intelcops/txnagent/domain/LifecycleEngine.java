package com.intelcops.txnagent.domain;

import com.intelcops.txnagent.domain.Model.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Deterministic lifecycle validation. No LLM is involved in any conclusion produced here. */
public final class LifecycleEngine {
    public static final List<String> STAGES = List.of("AUTHORIZATION", "CAPTURE", "CLEARING", "SETTLEMENT");
    private static final Set<String> OK = Set.of("APPROVED", "SUCCESS");

    private LifecycleEngine() {}

    public static Timeline evaluate(Txn txn, List<TxnEvent> rawEvents, List<LifecycleRule> rules, Instant asOf) {
        List<TxnEvent> events = rawEvents.stream().sorted(Comparator.comparing(TxnEvent::eventTimestamp)).toList();
        List<Finding> findings = new ArrayList<>();
        Map<String, String> stages = new LinkedHashMap<>();
        Map<String, LifecycleRule> ruleByTarget = rules.stream().collect(Collectors.toMap(LifecycleRule::toStage, r -> r, (a, b) -> a));

        if (events.isEmpty()) {
            STAGES.forEach(s -> stages.put(s, "MISSING"));
            findings.add(new Finding("NO_EVENTS", "HIGH", "Transaction record exists but no lifecycle events were found", List.of()));
            return new Timeline(txn.transactionId(), events, stages, findings);
        }

        // Duplicates: same type, status, amount and timestamp under different event ids.
        Map<String, List<TxnEvent>> dupGroups = events.stream().collect(Collectors.groupingBy(
                e -> e.eventType() + "|" + e.eventStatus() + "|" + e.amount() + "|" + e.eventTimestamp(), LinkedHashMap::new, Collectors.toList()));
        Set<String> duplicateIds = new HashSet<>();
        dupGroups.values().stream().filter(g -> g.size() > 1).forEach(g -> {
            g.stream().skip(1).forEach(e -> duplicateIds.add(e.eventId()));
            findings.add(new Finding("DUPLICATE_EVENT", "MEDIUM",
                    g.size() + " identical " + g.getFirst().eventType() + " records", ids(g)));
        });
        List<TxnEvent> unique = events.stream().filter(e -> !duplicateIds.contains(e.eventId())).toList();

        // A refund transaction carries only REFUND events; its purchase lifecycle lives on the original transaction.
        if (txn.originalTransactionId() != null && !txn.originalTransactionId().isBlank()
                && unique.stream().allMatch(e -> "REFUND".equals(e.eventType()))) {
            STAGES.forEach(s -> stages.put(s, "NOT_EXPECTED"));
            findings.add(new Finding("REFUNDED", "INFO", "Refund of " + sum(ok(unique, "REFUND")) + " against original transaction "
                    + txn.originalTransactionId(), ids(unique)));
            return new Timeline(txn.transactionId(), events, stages, findings);
        }

        List<TxnEvent> auths = of(unique, "AUTHORIZATION");
        List<TxnEvent> approved = auths.stream().filter(e -> "APPROVED".equals(e.eventStatus())).toList();
        List<TxnEvent> declined = auths.stream().filter(e -> "DECLINED".equals(e.eventStatus())).toList();
        List<TxnEvent> captures = ok(unique, "CAPTURE");
        List<TxnEvent> clearings = of(unique, "CLEARING");
        List<TxnEvent> settlements = of(unique, "SETTLEMENT");
        List<TxnEvent> reversals = ok(unique, "REVERSAL");
        List<TxnEvent> refunds = ok(unique, "REFUND");

        if (!approved.isEmpty() && !declined.isEmpty())
            findings.add(new Finding("CONFLICTING_RECORDS", "HIGH", "Authorization is recorded as both APPROVED and DECLINED", ids(auths)));

        boolean terminated = !reversals.isEmpty();
        if (terminated) findings.add(new Finding("REVERSED", "INFO", "Authorization was reversed", ids(reversals)));

        // Stage 1: authorization
        if (approved.isEmpty() && !declined.isEmpty()) {
            stages.put("AUTHORIZATION", "DECLINED");
            findings.add(new Finding("AUTH_DECLINED", "INFO", "Authorization declined with response code "
                    + declined.getFirst().responseCode(), ids(declined)));
            STAGES.stream().skip(1).forEach(s -> stages.put(s, "NOT_EXPECTED"));
        } else {
            stages.put("AUTHORIZATION", approved.isEmpty() ? "MISSING" : "PRESENT");
            if (approved.isEmpty())
                findings.add(new Finding("AUTH_MISSING", "HIGH", "Downstream events exist without an authorization record", List.of()));

            // Stage 2: capture
            Instant authAt = approved.isEmpty() ? null : approved.getFirst().eventTimestamp();
            BigDecimal authAmount = approved.isEmpty() ? txn.amount() : nz(approved.getFirst().amount(), txn.amount());
            BigDecimal captured = sum(captures);
            if (captures.isEmpty()) {
                stages.put("CAPTURE", terminated ? "NOT_EXPECTED" : missing("CAPTURE", authAt, ruleByTarget, asOf, findings, ids(approved)));
            } else {
                stages.put("CAPTURE", "PRESENT");
                if (captures.size() > 1)
                    findings.add(new Finding("MULTIPLE_CAPTURE", "INFO", captures.size() + " captures totalling " + captured, ids(captures)));
                if (captured.compareTo(authAmount) > 0)
                    findings.add(new Finding("OVER_CAPTURE", "HIGH", "Captured " + captured + " exceeds authorized " + authAmount, ids(captures)));
                else if (captured.compareTo(authAmount) < 0)
                    findings.add(new Finding("PARTIAL_CAPTURE", "INFO", "Captured " + captured + " of authorized " + authAmount, ids(captures)));
            }

            // Stage 3: clearing
            Instant captureAt = captures.isEmpty() ? null : captures.getLast().eventTimestamp();
            List<TxnEvent> cleared = clearings.stream().filter(e -> OK.contains(e.eventStatus())).toList();
            if (captures.isEmpty()) stages.put("CLEARING", cleared.isEmpty() ? "NOT_EXPECTED" : "PRESENT");
            else if (!cleared.isEmpty()) stages.put("CLEARING", "PRESENT");
            else if (clearings.stream().anyMatch(e -> "FAILED".equals(e.eventStatus()))) {
                stages.put("CLEARING", "FAILED");
                findings.add(new Finding("CLEARING_FAILED", "HIGH", "Clearing failed with response code "
                        + clearings.getLast().responseCode(), ids(clearings)));
            } else stages.put("CLEARING", missing("CLEARING", captureAt, ruleByTarget, asOf, findings, ids(captures)));
            if (!cleared.isEmpty() && !captures.isEmpty() && sum(cleared).compareTo(captured) != 0)
                findings.add(new Finding("AMOUNT_MISMATCH", "HIGH", "Cleared " + sum(cleared) + " but captured " + captured,
                        concat(ids(captures), ids(cleared))));

            // Stage 4: settlement
            List<TxnEvent> settled = settlements.stream().filter(e -> OK.contains(e.eventStatus())).toList();
            if (cleared.isEmpty()) stages.put("SETTLEMENT", settled.isEmpty() ? "NOT_EXPECTED" : "PRESENT");
            else if (!settled.isEmpty()) stages.put("SETTLEMENT", "PRESENT");
            else if (settlements.stream().anyMatch(e -> "PENDING".equals(e.eventStatus()))) {
                stages.put("SETTLEMENT", "PENDING");
                findings.add(new Finding("SETTLEMENT_PENDING", "MEDIUM", "Settlement is recorded as PENDING", ids(settlements)));
            } else stages.put("SETTLEMENT", missing("SETTLEMENT", cleared.getLast().eventTimestamp(), ruleByTarget, asOf, findings, ids(cleared)));
            if (!settled.isEmpty() && !cleared.isEmpty() && sum(settled).compareTo(sum(cleared)) != 0)
                findings.add(new Finding("AMOUNT_MISMATCH", "HIGH", "Settled " + sum(settled) + " but cleared " + sum(cleared),
                        concat(ids(cleared), ids(settled))));

            if (!refunds.isEmpty()) {
                findings.add(new Finding("REFUNDED", "INFO", "Refunded " + sum(refunds), ids(refunds)));
                if (sum(refunds).compareTo(captured) > 0)
                    findings.add(new Finding("REFUND_EXCEEDS_CAPTURE", "HIGH", "Refunded " + sum(refunds) + " exceeds captured " + captured, ids(refunds)));
            }

            // Ordering: the first event of each stage must not precede the first event of the previous stage.
            Instant previous = null;
            String previousStage = null;
            for (String stage : STAGES) {
                Optional<TxnEvent> first = unique.stream().filter(e -> stage.equals(e.eventType())).findFirst();
                if (first.isEmpty()) continue;
                if (previous != null && first.get().eventTimestamp().isBefore(previous))
                    findings.add(new Finding("OUT_OF_ORDER", "MEDIUM", stage + " is timestamped before " + previousStage, List.of(first.get().eventId())));
                previous = first.get().eventTimestamp();
                previousStage = stage;
            }
        }

        LifecycleRule ingestion = ruleByTarget.get("INGESTION");
        if (ingestion != null) {
            List<TxnEvent> late = unique.stream().filter(e -> Duration.between(e.eventTimestamp(), e.ingestionTimestamp())
                    .compareTo(Duration.ofHours(ingestion.slaHours())) > 0).toList();
            if (!late.isEmpty())
                findings.add(new Finding("LATE_EVENT", ingestion.severity(), late.size() + " event(s) ingested more than "
                        + ingestion.slaHours() + "h after they occurred", ids(late)));
        }

        String status = txn.transactionStatus();
        if (("SETTLED".equals(status) && !"PRESENT".equals(stages.get("SETTLEMENT")))
                || ("DECLINED".equals(status) && !approved.isEmpty() && declined.isEmpty()))
            findings.add(new Finding("CONFLICTING_RECORDS", "HIGH", "Transaction status " + status + " is not supported by its events", List.of()));

        return new Timeline(txn.transactionId(), events, stages, findings);
    }

    /** Missing next stage: MISSING once the SLA is breached, otherwise PENDING (delayed, still within SLA). */
    private static String missing(String stage, Instant since, Map<String, LifecycleRule> rules, Instant asOf,
                                  List<Finding> findings, List<String> evidence) {
        LifecycleRule rule = rules.get(stage);
        if (since == null || rule == null) return "MISSING";
        long hours = Duration.between(since, asOf).toHours();
        boolean breached = hours > rule.slaHours();
        // SETTLEMENT_PENDING is reserved for an explicit PENDING settlement record, so the within-SLA case gets its own code.
        String withinSla = "SETTLEMENT".equals(stage) ? "_AWAITED" : "_PENDING";
        findings.add(new Finding(stage + (breached ? "_MISSING" : withinSla), breached ? rule.severity() : "INFO",
                breached ? "No " + stage + " event " + hours + "h after " + rule.fromStage() + "; SLA is " + rule.slaHours() + "h (" + rule.ruleId() + ")"
                        : stage + " not yet received, " + hours + "h elapsed of a " + rule.slaHours() + "h SLA: delayed, not missing",
                evidence));
        return breached ? "MISSING" : "PENDING";
    }

    private static List<TxnEvent> of(List<TxnEvent> events, String type) {
        return events.stream().filter(e -> type.equals(e.eventType())).toList();
    }

    private static List<TxnEvent> ok(List<TxnEvent> events, String type) {
        return events.stream().filter(e -> type.equals(e.eventType()) && OK.contains(e.eventStatus())).toList();
    }

    private static BigDecimal sum(List<TxnEvent> events) {
        return events.stream().map(e -> nz(e.amount(), BigDecimal.ZERO)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal nz(BigDecimal v, BigDecimal dflt) { return v == null ? dflt : v; }

    private static List<String> ids(List<TxnEvent> events) { return events.stream().map(TxnEvent::eventId).toList(); }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }
}
