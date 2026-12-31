package com.intelcops.txnagent.domain;

import com.intelcops.txnagent.domain.Model.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Transactions, lifecycle and analytics. Every read is tenant-scoped. */
public class TransactionService {
    // ponytail: findings are computed in memory per request over at most SCAN_LIMIT transactions.
    // Fine for the simulator's hundreds of rows; materialise findings into a table once volumes need it.
    static final int SCAN_LIMIT = 20_000;
    private static final Set<String> NON_EXCEPTIONS = Set.of("AUTH_DECLINED", "REVERSED", "REFUNDED", "PARTIAL_CAPTURE",
            "MULTIPLE_CAPTURE", "CAPTURE_PENDING", "CLEARING_PENDING", "SETTLEMENT_AWAITED");

    private final TransactionDataPort port;
    private final Clock clock;

    public TransactionService(TransactionDataPort port, Clock clock) {
        this.port = port;
        this.clock = clock;
    }

    /** Codes that count as lifecycle exceptions, as opposed to normal informational outcomes. */
    public static boolean isException(Finding f) { return !NON_EXCEPTIONS.contains(f.code()); }

    public Optional<TxnDetail> detail(String tenant, String transactionId) {
        return port.findTransaction(tenant, transactionId).map(txn -> new TxnDetail(txn,
                LifecycleEngine.evaluate(txn, port.events(tenant, List.of(transactionId)), port.lifecycleRules(), clock.instant()),
                port.related(tenant, transactionId)));
    }

    public Optional<Timeline> timeline(String tenant, String transactionId) {
        return detail(tenant, transactionId).map(TxnDetail::timeline);
    }

    public List<RelatedTxn> related(String tenant, String transactionId) { return port.related(tenant, transactionId); }

    public Page<TxnSummary> search(String tenant, TxnQuery q, int defaultLimit, int maxLimit) {
        List<TxnSummary> all = summaries(tenant, q);
        if (q.exceptionCode() != null && !q.exceptionCode().isBlank())
            all = all.stream().filter(s -> matches(s, q.exceptionCode())).toList();
        int limit = q.limitOr(defaultLimit, maxLimit), offset = q.offsetOr0();
        return new Page<>(all.stream().skip(offset).limit(limit).toList(), all.size(), limit, offset);
    }

    /** "ANY" = any exception; otherwise an exact code or a prefix, so "CAPTURE" matches CAPTURE_MISSING and CAPTURE_PENDING. */
    static boolean matches(TxnSummary s, String code) {
        if (code == null || code.isBlank() || "ANY".equalsIgnoreCase(code)) return !s.exceptionCodes().isEmpty();
        String c = code.trim().toUpperCase();
        return s.findingCodes().stream().anyMatch(f -> f.equals(c) || f.startsWith(c + "_"));
    }

    private List<TxnSummary> summaries(String tenant, TxnQuery q) {
        List<Txn> txns = port.search(tenant, q, SCAN_LIMIT);
        Map<String, List<TxnEvent>> events = port.events(tenant, txns.stream().map(Txn::transactionId).toList())
                .stream().collect(Collectors.groupingBy(TxnEvent::transactionId));
        List<LifecycleRule> rules = port.lifecycleRules();
        return txns.stream().map(t -> {
            List<Finding> f = LifecycleEngine.evaluate(t, events.getOrDefault(t.transactionId(), List.of()), rules, clock.instant()).findings();
            return new TxnSummary(t, f.stream().map(Finding::code).distinct().toList(),
                    f.stream().filter(TransactionService::isException).map(Finding::code).distinct().toList());
        }).toList();
    }

    public Metrics metrics(String tenant, TxnQuery q) {
        List<TxnSummary> all = summaries(tenant, q);
        Map<String, BigDecimal> value = new TreeMap<>();
        Map<String, Long> byStatus = new TreeMap<>(), byCode = new TreeMap<>();
        for (TxnSummary s : all) {
            value.merge(s.transaction().currency(), s.transaction().amount(), BigDecimal::add);
            byStatus.merge(s.transaction().transactionStatus(), 1L, Long::sum);
            s.exceptionCodes().forEach(c -> byCode.merge(c, 1L, Long::sum));
        }
        return new Metrics(all.size(), port.countEvents(tenant), value, byStatus, byCode,
                all.stream().filter(s -> !s.exceptionCodes().isEmpty()).count(),
                byStatus.getOrDefault("SETTLED", 0L),
                byStatus.getOrDefault("DECLINED", 0L) + byStatus.getOrDefault("FAILED", 0L),
                port.orphanEvents(tenant).size());
    }

    /** Groups transactions by a dimension and ranks cohorts by how many carry the exception (any exception when null). */
    public Comparison compare(String tenant, String dimension, String exceptionCode, TxnQuery q) {
        Function<Txn, String> key = switch (dimension == null ? "" : dimension.toLowerCase()) {
            case "merchant" -> Txn::merchantName;
            case "payment_rail", "rail" -> Txn::paymentRail;
            case "source_system", "source" -> Txn::sourceSystem;
            case "status" -> Txn::transactionStatus;
            case "acquirer", "" -> Txn::acquirerId;
            default -> throw new IllegalArgumentException("Unsupported dimension '" + dimension
                    + "'. Use acquirer, merchant, payment_rail, source_system or status");
        };
        String code = exceptionCode == null || exceptionCode.isBlank() ? null : exceptionCode.toUpperCase();
        Map<String, List<TxnSummary>> groups = summaries(tenant, q).stream()
                .collect(Collectors.groupingBy(s -> key.apply(s.transaction()), TreeMap::new, Collectors.toList()));
        List<Cohort> cohorts = new ArrayList<>();
        groups.forEach((k, list) -> {
            List<TxnSummary> hit = list.stream().filter(s -> matches(s, code)).toList();
            // A cohort can mix currencies; value is reported for the cohort's dominant currency only.
            String currency = hit.stream().collect(Collectors.groupingBy(s -> s.transaction().currency(), Collectors.counting()))
                    .entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            BigDecimal value = hit.stream().filter(s -> s.transaction().currency().equals(currency))
                    .map(s -> s.transaction().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            cohorts.add(new Cohort(k, list.size(), hit.size(), value, currency,
                    BigDecimal.valueOf(hit.size() * 100L).divide(BigDecimal.valueOf(list.size()), 2, RoundingMode.HALF_UP),
                    hit.stream().limit(5).map(s -> s.transaction().transactionId()).toList()));
        });
        cohorts.sort(Comparator.comparingLong(Cohort::affected).reversed().thenComparing(Cohort::key));
        return new Comparison(dimension == null || dimension.isBlank() ? "acquirer" : dimension, code, cohorts,
                cohorts.isEmpty() || cohorts.getFirst().affected() == 0 ? null : cohorts.getFirst().key());
    }
}
