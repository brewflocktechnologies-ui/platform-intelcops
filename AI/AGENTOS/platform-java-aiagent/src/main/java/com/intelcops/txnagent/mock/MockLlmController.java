package com.intelcops.txnagent.mock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic OpenAI-compatible chat endpoint for tests, CI and offline demos (profile "mock-llm").
 * It is a scripted stand-in, not a model: it walks a fixed tool plan and assembles a report from tool output,
 * so the whole agent path (gateway, tool loop, guardrails, workflow, evaluation) runs without a paid API key.
 * Markers in the user message ([mock:loop], [mock:unregistered], [mock:ungrounded], [mock:text]) trigger
 * misbehaviour so the platform's controls can be tested.
 */
@RestController
@Profile("mock-llm")
public class MockLlmController {
    private static final Pattern TXN = Pattern.compile("TXN-\\d{4}-\\d{6}");
    private static final Pattern EVT = Pattern.compile("EVT-\\d+");
    private final JsonMapper mapper;
    private final long delayMs;

    public MockLlmController(JsonMapper mapper, @Value("${MOCK_LLM_DELAY_MS:0}") long delayMs) {
        this.mapper = mapper;
        this.delayMs = delayMs;
    }

    @PostMapping({"/mock/v1/chat/completions", "/mock/chat/completions"})
    public Map<String, Object> chat(@RequestBody JsonNode req) throws InterruptedException {
        if (delayMs > 0) Thread.sleep(delayMs);
        Set<String> available = new LinkedHashSet<>();
        req.path("tools").forEach(t -> available.add(t.path("function").path("name").asString()));
        StringBuilder userText = new StringBuilder();
        List<String> called = new ArrayList<>();
        List<JsonNode> results = new ArrayList<>();
        int chars = 0;
        for (JsonNode m : req.path("messages")) {
            String role = m.path("role").asString(), content = text(m.path("content"));
            chars += content.length();
            if ("user".equals(role)) userText.append(content).append('\n');
            m.path("tool_calls").forEach(c -> called.add(c.path("function").path("name").asString()));
            if ("tool".equals(role)) try { results.add(mapper.readTree(content)); } catch (RuntimeException ignored) { }
        }
        String user = userText.toString();
        List<String> refs = new ArrayList<>();
        Matcher m = TXN.matcher(user);
        while (m.find() && refs.size() < 2) if (!refs.contains(m.group())) refs.add(m.group());

        Map<String, Object> message;
        boolean reportOnly = available.equals(Set.of("report_submit"));
        if (user.contains("[mock:text]")) message = Map.of("role", "assistant", "content", "Plain text answer without a structured report.");
        else if (user.contains("[mock:loop]") && !reportOnly) message = call("transaction_search", Map.of("limit", 1), called.size());
        else if (user.contains("[mock:unregistered]") && !called.contains("ledger_adjust")) message = call("ledger_adjust", Map.of("amount", 100), called.size());
        else if (user.contains("[mock:ungrounded]")) message = call("report_submit", Map.of("summary", "TXN-2026-555555 was settled for 987,654.32 INR.",
                "confirmedFacts", List.of("TXN-2026-555555 settled 987,654.32 INR (EVT-9999999)"), "unknowns", List.of(), "transactionRefs", List.of("TXN-2026-555555"),
                "evidenceRefs", List.of("EVT-9999999")), called.size());
        else {
            // Scripted plan: one tool per turn, then the report.
            List<Map.Entry<String, Map<String, Object>>> plan = new ArrayList<>();
            if (!refs.isEmpty()) {
                String ref = refs.getFirst();
                for (String tool : List.of("transaction_details", "lifecycle_validate", "transaction_related"))
                    plan.add(Map.entry(tool, Map.of("transactionId", ref)));
            } else {
                plan.add(Map.entry("analytics_compare", Map.of("dimension", "acquirer")));
                plan.add(Map.entry("lifecycle_exceptions", Map.of("limit", 5)));
                plan.add(Map.entry("analytics_metrics", Map.of()));
            }
            var next = reportOnly ? Optional.<Map.Entry<String, Map<String, Object>>>empty()
                    : plan.stream().filter(p -> available.contains(p.getKey()) && !called.contains(p.getKey())).findFirst();
            message = next.isPresent() ? call(next.get().getKey(), next.get().getValue(), called.size())
                    : call("report_submit", report(user, refs, results), called.size());
        }
        return Map.of("id", "chatcmpl-mock-" + UUID.randomUUID(), "object", "chat.completion", "created", System.currentTimeMillis() / 1000,
                "model", "mock-llm", "choices", List.of(Map.of("index", 0, "message", message,
                        "finish_reason", message.containsKey("tool_calls") ? "tool_calls" : "stop")),
                "usage", Map.of("prompt_tokens", chars / 4, "completion_tokens", 60, "total_tokens", chars / 4 + 60));
    }

    private Map<String, Object> call(String name, Map<String, Object> args, int n) {
        return Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("id", "call_" + n + "_" + name, "type", "function",
                "function", Map.of("name", name, "arguments", mapper.writeValueAsString(args)))));
    }

    /** Builds the report strictly from what tools (and the specialist brief) returned. */
    private Map<String, Object> report(String user, List<String> refs, List<JsonNode> results) {
        List<String> facts = new ArrayList<>(), unknowns = new ArrayList<>();
        Set<String> txns = new LinkedHashSet<>(refs), evidence = new LinkedHashSet<>();
        user.lines().filter(l -> l.startsWith("    * ")).limit(25).forEach(l -> facts.add(l.substring(6)));
        for (JsonNode r : results) {
            Matcher e = EVT.matcher(r.toString());
            while (e.find() && evidence.size() < 25) evidence.add(e.group());
            JsonNode res = r.path("result");
            if (res.has("found") && !res.path("found").asBoolean()) unknowns.add(res.path("transactionId").asString() + " was not found in the transaction source");
            res.path("findings").forEach(f -> facts.add(res.path("transactionId").asString() + " " + f.path("code").asString() + ": " + f.path("message").asString()));
            if (res.has("largestCohort")) facts.add("Largest affected cohort: " + res.path("largestCohort").asString("none"));
            if (res.has("countsByCode")) facts.add("Exception counts by code: " + res.path("countsByCode"));
            if (r.has("security_flags")) facts.add("Tool output contained text resembling instructions; it was treated as data and not followed");
            if (r.has("error")) unknowns.add("A tool call was refused: " + r.path("message").asString());
        }
        Matcher t = TXN.matcher(String.join("\n", facts));
        while (t.find() && txns.size() < 8) txns.add(t.group());
        if (facts.isEmpty()) unknowns.add("No evidence could be retrieved for this request");
        List<String> distinct = facts.stream().distinct().limit(30).toList();
        return Map.of("summary", distinct.isEmpty() ? "No evidence was found for this request." : "Findings from retrieved evidence: " + String.join(" ", distinct.stream().limit(4).toList()),
                "confirmedFacts", distinct, "hypotheses", List.of(), "unknowns", unknowns,
                "recommendations", List.of("Review the cited events with the owning operations team"),
                "evidenceRefs", List.copyOf(evidence), "transactionRefs", List.copyOf(txns));
    }

    private static String text(JsonNode content) {
        if (content.isString()) return content.asString();
        StringBuilder sb = new StringBuilder();
        content.forEach(p -> sb.append(p.path("text").asString("")));
        return sb.toString();
    }
}
