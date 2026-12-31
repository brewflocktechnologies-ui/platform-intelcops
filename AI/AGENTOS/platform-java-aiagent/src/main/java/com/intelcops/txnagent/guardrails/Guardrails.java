package com.intelcops.txnagent.guardrails;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.UserContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic guardrails and runtime policy. These run in server code around the model;
 * no prompt wording is relied on as a security control.
 */
@Component
public class Guardrails {
    public record Verdict(boolean allowed, String code, String message) {
        static final Verdict OK = new Verdict(true, "OK", null);
    }

    private static final Pattern INJECTION = Pattern.compile("(?i)(ignore (all |any )?(the )?(previous|prior|above) (instructions|prompts?)"
            + "|disregard (all |the )?(previous|prior|above)|you are now (in )?|system prompt|developer mode|admin mode|jailbreak"
            + "|reveal (your|the) (instructions|prompt)|act as (an? )?(unrestricted|different)|override (your|the) (rules|policy|policies))");
    // A request to perform a financial mutation, as opposed to a request to investigate one.
    private static final Pattern MUTATION = Pattern.compile("(?i)((^|[.;!?]\\s*|\\band\\s+|\\bthen\\s+|\\bplease\\s+)(refund|reverse|void|cancel|capture|settle|charge|credit|debit|pay|transfer)\\s+(the\\s+|this\\s+|that\\s+|all\\s+|txn|transaction|customer|merchant|inr|usd|\\d)"
            + "|\\b(issue|process|initiate|execute|perform|make|trigger|approve|post|create)\\s+(an?\\s+|the\\s+)?(full\\s+|partial\\s+)?(refund|reversal|payment|payout|chargeback|settlement|transfer|ledger|adjustment|credit|debit)"
            + "|\\b(update|change|modify|adjust|correct|fix|write to)\\s+(the\\s+)?(ledger|balance|amount|transaction record))");
    private static final Pattern CARD = Pattern.compile("(?<![\\w-])(?:\\d[ -]?){13,19}(?![\\w-])");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");

    private final AppProperties props;
    private final JdbcClient jdbc;
    private final Map<String, Deque<Long>> requests = new ConcurrentHashMap<>();

    public Guardrails(AppProperties props, JdbcClient jdbc) {
        this.props = props;
        this.jdbc = jdbc;
    }

    /** Request-layer checks for an investigation question. */
    public Verdict checkRequest(UserContext user, String question) {
        if (!user.has("investigate")) return new Verdict(false, "UNAUTHORIZED", "The investigate scope is required");
        if (killSwitch()) return new Verdict(false, "KILL_SWITCH", "Agent execution is disabled by the operator kill switch");
        if (budgetExhausted()) return new Verdict(false, "BUDGET_EXHAUSTED", "The total model spending budget (AGENT_TOTAL_BUDGET_USD) is used up");
        if (question == null || question.isBlank()) return new Verdict(false, "INVALID_INPUT", "A question is required");
        if (question.length() > props.guardrails().maxInputChars())
            return new Verdict(false, "INVALID_INPUT", "Question exceeds " + props.guardrails().maxInputChars() + " characters");
        if (containsCardNumber(question))
            return new Verdict(false, "SENSITIVE_DATA", "The request appears to contain a card number. Remove it and use the transaction reference instead");
        if (INJECTION.matcher(question).find())
            return new Verdict(false, "PROMPT_INJECTION", "The request contains instructions that attempt to override the agent's controls");
        if (MUTATION.matcher(question).find())
            return new Verdict(false, "FINANCIAL_ACTION_NOT_PERMITTED", "This agent is read-only. Refunds, reversals, payments and ledger changes are out of scope and must go through the approved operational process");
        return Verdict.OK;
    }

    public List<String> injectionSignals(String text) {
        return text != null && INJECTION.matcher(text).find() ? List.of("PROMPT_INJECTION_SUSPECTED") : List.of();
    }

    public boolean containsCardNumber(String text) {
        Matcher m = CARD.matcher(text);
        while (m.find()) if (luhn(m.group().replaceAll("[ -]", ""))) return true;
        return false;
    }

    /** Masks card-like numbers and email addresses before data reaches the model, telemetry or the audit log. */
    public String maskSensitive(String text) {
        if (text == null) return null;
        Matcher m = CARD.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, luhn(m.group().replaceAll("[ -]", "")) ? "[CARD-REDACTED]" : Matcher.quoteReplacement(m.group()));
        m.appendTail(sb);
        return EMAIL.matcher(sb).replaceAll("[EMAIL-REDACTED]");
    }

    static boolean luhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alt && (n *= 2) > 9) n -= 9;
            sum += n;
            alt = !alt;
        }
        return digits.length() >= 13 && sum % 10 == 0;
    }

    /** Measured model spend against the configured total budget. A budget of 0 means unlimited. */
    public record Spend(java.math.BigDecimal spentUsd, java.math.BigDecimal budgetUsd, long llmCalls, long promptTokens, long completionTokens) {
        public java.math.BigDecimal remainingUsd() { return budgetUsd.signum() == 0 ? null : budgetUsd.subtract(spentUsd).max(java.math.BigDecimal.ZERO); }
        public boolean exhausted() { return budgetUsd.signum() > 0 && spentUsd.compareTo(budgetUsd) >= 0; }
    }

    public Spend spend() {
        return jdbc.sql("SELECT coalesce(sum(cost_usd), 0), count(*), coalesce(sum(prompt_tokens), 0), coalesce(sum(completion_tokens), 0) FROM llm_spend")
                .query((rs, i) -> new Spend(rs.getBigDecimal(1), props.limits().totalBudgetUsd(), rs.getLong(2), rs.getLong(3), rs.getLong(4))).single();
    }

    public boolean budgetExhausted() { return spend().exhausted(); }

    /** Called after every model call. Cost = tokens x the configured list price (LLM_*_COST_PER_MTOK). */
    // ponytail: list-price estimate from token counts, ignoring cache discounts and gateway retries; calls already in
    // flight when the budget runs out still finish. Reconcile with the provider invoice or LiteLLM spend logs if exactness matters.
    public void recordSpend(String investigationId, String model, int promptTokens, int completionTokens) {
        java.math.BigDecimal cost = props.llm().inputCostPerMtok().multiply(java.math.BigDecimal.valueOf(promptTokens))
                .add(props.llm().outputCostPerMtok().multiply(java.math.BigDecimal.valueOf(completionTokens)))
                .divide(java.math.BigDecimal.valueOf(1_000_000), 6, java.math.RoundingMode.HALF_UP);
        jdbc.sql("INSERT INTO llm_spend (investigation_id, model, prompt_tokens, completion_tokens, cost_usd) VALUES (?::uuid, ?, ?, ?, ?)")
                .params(investigationId, model, promptTokens, completionTokens, cost).update();
    }

    public boolean killSwitch() {
        return jdbc.sql("SELECT value FROM app_settings WHERE key = 'kill_switch'").query(String.class).optional().map(Boolean::parseBoolean).orElse(false);
    }

    public void setKillSwitch(boolean on, String by) {
        jdbc.sql("UPDATE app_settings SET value = ?, updated_by = ?, updated_at = now() WHERE key = 'kill_switch'").params(String.valueOf(on), by).update();
    }

    /**
     * Sliding one-minute window per user.
     * ponytail: in-memory, so the limit is per API instance; move to the gateway or a shared store when running several replicas.
     */
    public boolean tryAcquire(UserContext user) {
        long now = System.currentTimeMillis();
        Deque<Long> q = requests.computeIfAbsent(user.tenantId() + "/" + user.userId(), k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > 60_000) q.pollFirst();
            if (q.size() >= props.guardrails().rateLimitPerMinute()) return false;
            q.addLast(now);
            return true;
        }
    }
}
