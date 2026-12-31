package com.intelcops.txnagent.delegation;

import com.intelcops.txnagent.tools.ToolRegistry;
import com.intelcops.txnagent.workflows.Dto.DelegationContract;
import com.intelcops.txnagent.workflows.Dto.SpecialistResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The specialist workers of the orchestrator-worker pattern. They are deterministic Java, not autonomous agents:
 * each receives a DelegationContract and can only call tools through the registry with the contract's allow-list,
 * data scope, tool budget and deadline. There is no API here for a specialist to delegate further.
 */
@Component
public class Specialists {
    private static final Pattern EVT = Pattern.compile("EVT-\\d+");
    /** Each specialist's own narrow tool set; the effective set is this intersected with the contract's. */
    static final Map<String, Set<String>> TOOLSETS = Map.of(
            "transaction-research", Set.of("transaction.details", "transaction.search"),
            "lifecycle-analysis", Set.of("lifecycle.validate"),
            "transaction-correlation", Set.of("transaction.related"),
            "exception-analysis", Set.of("lifecycle.exceptions", "analytics.compare"));
    // Question phrasing -> lifecycle finding code, used only to seed deterministic searches.
    private static final Map<Pattern, String> HINTS = new LinkedHashMap<>();
    static {
        HINTS.put(Pattern.compile("(?i)clearing fail"), "CLEARING_FAILED");
        HINTS.put(Pattern.compile("(?i)clearing (is |was )?missing|missing clearing|not cleared|without clearing|no clearing"), "CLEARING_MISSING");
        HINTS.put(Pattern.compile("(?i)clearing (delay|exception)"), "CLEARING");
        HINTS.put(Pattern.compile("(?i)without capture|no capture|not captured|uncaptured"), "CAPTURE");
        HINTS.put(Pattern.compile("(?i)settlement|not settled|unsettled"), "SETTLEMENT");
        HINTS.put(Pattern.compile("(?i)duplicate"), "DUPLICATE_EVENT");
        HINTS.put(Pattern.compile("(?i)out[- ]of[- ]order"), "OUT_OF_ORDER");
        HINTS.put(Pattern.compile("(?i)late event|delayed event"), "LATE_EVENT");
        HINTS.put(Pattern.compile("(?i)amount (mismatch|inconsisten)"), "AMOUNT_MISMATCH");
        HINTS.put(Pattern.compile("(?i)declin"), "AUTH_DECLINED");
        HINTS.put(Pattern.compile("(?i)refund"), "REFUNDED");
        HINTS.put(Pattern.compile("(?i)revers"), "REVERSED");
    }

    public static String hintedCode(String question) {
        // An explicit finding code in the request (as proactive signals carry) wins over phrasing.
        Matcher code = Pattern.compile("\\b[A-Z]{3,}(_[A-Z]+)+\\b").matcher(question == null ? "" : question);
        if (code.find()) return code.group();
        for (var e : HINTS.entrySet()) if (e.getKey().matcher(question == null ? "" : question).find()) return e.getValue();
        return null;
    }

    private final ToolRegistry registry;
    private final JsonMapper mapper;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public Specialists(ToolRegistry registry, JsonMapper mapper) {
        this.registry = registry;
        // Amounts must survive JSON round-trips exactly (12500.00, not 12500.0).
        this.mapper = mapper.rebuild().enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    }

    public SpecialistResult run(DelegationContract c) {
        Set<String> own = TOOLSETS.get(c.specialist());
        if (own == null) return failed(c, "FAILED", "Unknown specialist " + c.specialist());
        Task task = new Task(c, own);
        Future<SpecialistResult> future = executor.submit(() -> switch (c.specialist()) {
            case "transaction-research" -> task.research();
            case "lifecycle-analysis" -> task.lifecycle();
            case "transaction-correlation" -> task.correlation();
            default -> task.exceptions();
        });
        try {
            return future.get(c.deadlineSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return task.result("TIMEOUT", "Deadline of " + c.deadlineSeconds() + "s exceeded; partial findings returned", "deadline exceeded");
        } catch (ExecutionException e) {
            return task.result(task.findings.isEmpty() ? "FAILED" : "PARTIAL", "Specialist failed: " + e.getCause().getMessage(), e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(c, "FAILED", "interrupted");
        }
    }

    private static String dec(JsonNode n) { return n.isNumber() ? n.decimalValue().toPlainString() : "?"; }

    private static SpecialistResult failed(DelegationContract c, String status, String error) {
        return new SpecialistResult(c.taskId(), c.specialist(), status, error, List.of(), List.of(), List.of(), 0, error);
    }

    /** One contract execution: holds the budget counter and what has been found so far. */
    private final class Task {
        final DelegationContract c;
        final Set<String> allowed = new HashSet<>();
        final List<String> findings = new CopyOnWriteArrayList<>();
        final Set<String> evidence = ConcurrentHashMap.newKeySet(), txnRefs = ConcurrentHashMap.newKeySet();
        int calls;

        Task(DelegationContract c, Set<String> own) {
            this.c = c;
            own.stream().filter(c.allowedTools()::contains).forEach(allowed::add); // never wider than the contract
        }

        /** Returns the tool's result node, or null when the call was denied, failed or the budget is spent. */
        JsonNode call(String tool, Map<String, Object> args) {
            if (calls >= c.maxToolCalls()) { findings.add("Tool budget of " + c.maxToolCalls() + " reached; " + tool + " skipped"); return null; }
            calls++;
            ToolRegistry.Result r = registry.execute(tool, mapper.writeValueAsString(args),
                    new ToolRegistry.Call(c.dataScope(), c.investigationId(), allowed, "SPECIALIST:" + c.specialist()));
            if (!r.ok()) { findings.add(tool + " " + r.status() + ": " + mapper.readTree(r.content()).path("message").asString("")); return null; }
            Matcher m = EVT.matcher(r.content());
            while (m.find() && evidence.size() < 40) evidence.add(m.group());
            return mapper.readTree(r.content()).path("result");
        }

        SpecialistResult result(String status, String summary, String error) {
            return new SpecialistResult(c.taskId(), c.specialist(), status, summary, List.copyOf(findings),
                    evidence.stream().sorted().toList(), txnRefs.stream().sorted().toList(), calls, error);
        }

        SpecialistResult research() {
            List<String> refs = new ArrayList<>(c.approvedTransactionRefs());
            if (refs.isEmpty()) {
                String code = hintedCode(c.approvedQuestion());
                Map<String, Object> args = new HashMap<>(Map.of("limit", 5));
                if (code != null) args.put("exceptionCode", code);
                JsonNode page = call("transaction.search", args);
                if (page != null) {
                    page.path("items").forEach(i -> refs.add(i.path("transaction").path("transactionId").asString()));
                    findings.add("Search" + (code == null ? "" : " for finding " + code) + " matched " + page.path("total").asLong() + " transaction(s); candidates: " + refs);
                }
            }
            for (String ref : refs.stream().limit(3).toList()) {
                JsonNode d = call("transaction.details", Map.of("transactionId", ref));
                if (d == null) continue;
                if (!d.path("found").asBoolean()) { findings.add(ref + " was not found in the transaction source"); continue; }
                JsonNode t = d.path("data").path("transaction");
                txnRefs.add(ref);
                findings.add(ref + ": " + t.path("merchantName").asString() + ", acquirer " + t.path("acquirerId").asString() + ", "
                        + t.path("paymentRail").asString() + ", amount " + dec(t.path("amount")) + " " + t.path("currency").asString()
                        + ", status " + t.path("transactionStatus").asString() + ", " + d.path("data").path("timeline").path("events").size() + " event(s)");
            }
            return result(txnRefs.isEmpty() ? "PARTIAL" : "OK", txnRefs.isEmpty() ? "No transaction records could be retrieved"
                    : "Retrieved source records for " + String.join(", ", txnRefs), null);
        }

        SpecialistResult lifecycle() {
            for (String ref : c.approvedTransactionRefs().stream().limit(3).toList()) {
                JsonNode v = call("lifecycle.validate", Map.of("transactionId", ref));
                if (v == null || !v.path("found").asBoolean()) continue;
                txnRefs.add(ref);
                findings.add(ref + " stages: " + v.path("stages"));
                v.path("findings").forEach(f -> findings.add(ref + " " + f.path("code").asString() + " [" + f.path("severity").asString() + "]: "
                        + f.path("message").asString() + " (events " + f.path("eventIds") + ")"));
                if (v.path("findings").isEmpty()) findings.add(ref + " lifecycle is complete with no findings");
            }
            return result(txnRefs.isEmpty() ? "PARTIAL" : "OK", "Deterministic lifecycle validation for " + (txnRefs.isEmpty() ? "no transactions" : String.join(", ", txnRefs)), null);
        }

        SpecialistResult correlation() {
            for (String ref : c.approvedTransactionRefs().stream().limit(3).toList()) {
                JsonNode r = call("transaction.related", Map.of("transactionId", ref));
                if (r == null) continue;
                txnRefs.add(ref);
                if (r.path("data").isEmpty()) findings.add(ref + " has no related transactions");
                r.path("data").forEach(x -> {
                    JsonNode t = x.path("transaction");
                    txnRefs.add(t.path("transactionId").asString());
                    findings.add(ref + " is related (" + x.path("relationType").asString() + ") to " + t.path("transactionId").asString()
                            + ": amount " + dec(t.path("amount")) + " " + t.path("currency").asString() + ", status " + t.path("transactionStatus").asString());
                });
            }
            return result("OK", "Correlation of related transactions", null);
        }

        SpecialistResult exceptions() {
            String code = hintedCode(c.approvedQuestion());
            Map<String, Object> args = new HashMap<>(Map.of("dimension", "acquirer"));
            if (code != null) args.put("exceptionCode", code);
            JsonNode cmp = call("analytics.compare", args);
            if (cmp != null) {
                findings.add("Largest affected cohort by acquirer" + (code == null ? "" : " for " + code) + ": " + cmp.path("largestCohort").asString("none"));
                cmp.path("cohorts").forEach(k -> findings.add("Cohort " + k.path("key").asString() + ": " + k.path("affected").asLong() + " affected of "
                        + k.path("transactions").asLong() + " (" + dec(k.path("affectedRatePct")) + "%), affected value "
                        + dec(k.path("affectedValue")) + " " + k.path("currency").asString("") + ", samples " + k.path("sampleTransactionIds")));
            }
            Map<String, Object> exArgs = new HashMap<>(Map.of("limit", 5));
            if (code != null) exArgs.put("exceptionCode", code);
            JsonNode ex = call("lifecycle.exceptions", exArgs);
            if (ex != null) {
                findings.add("Exception counts by code: " + ex.path("countsByCode"));
                ex.path("transactions").forEach(t -> txnRefs.add(t.path("transactionId").asString()));
            }
            return result(cmp == null && ex == null ? "FAILED" : cmp == null || ex == null ? "PARTIAL" : "OK", "Exception cohort analysis", null);
        }
    }
}
