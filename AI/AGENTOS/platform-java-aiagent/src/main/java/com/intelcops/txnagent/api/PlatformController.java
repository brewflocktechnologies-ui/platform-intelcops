package com.intelcops.txnagent.api;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.SecurityConfig.Users;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.domain.Model.*;
import com.intelcops.txnagent.domain.TransactionService;
import com.intelcops.txnagent.evaluation.EvaluationService;
import com.intelcops.txnagent.guardrails.Guardrails;
import com.intelcops.txnagent.mcp.McpServers;
import com.intelcops.txnagent.memory.MemoryService;
import com.intelcops.txnagent.persistence.InvestigationStore;
import com.intelcops.txnagent.playbook.Playbook;
import com.intelcops.txnagent.playbook.PlaybookRegistry;
import com.intelcops.txnagent.proactive.ProactiveService;
import com.intelcops.txnagent.tools.ToolRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Read APIs behind the dashboard plus the small set of administrative operations. */
@RestController
@Profile("api")
@RequestMapping("/api/v1")
public class PlatformController {
    private final TransactionService txns;
    private final InvestigationStore investigations;
    private final PlaybookRegistry playbooks;
    private final ToolRegistry tools;
    private final MemoryService memory;
    private final EvaluationService evaluation;
    private final ProactiveService proactive;
    private final Guardrails guardrails;
    private final McpServers mcpServers;
    private final AppProperties props;
    private final Users users;
    private final RestClient gateway;

    public PlatformController(TransactionService txns, InvestigationStore investigations, PlaybookRegistry playbooks, ToolRegistry tools,
                              MemoryService memory, EvaluationService evaluation, ProactiveService proactive, Guardrails guardrails,
                              McpServers mcpServers, AppProperties props, Users users,
                              @org.springframework.beans.factory.annotation.Value("${spring.ai.openai.base-url}") String gatewayUrl) {
        this.txns = txns;
        this.investigations = investigations;
        this.playbooks = playbooks;
        this.tools = tools;
        this.memory = memory;
        this.evaluation = evaluation;
        this.proactive = proactive;
        this.guardrails = guardrails;
        this.mcpServers = mcpServers;
        this.props = props;
        this.users = users;
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(java.time.Duration.ofSeconds(2));
        factory.setReadTimeout(java.time.Duration.ofSeconds(3));
        this.gateway = RestClient.builder().baseUrl(gatewayUrl.replaceFirst("/v1/?$", "")).requestFactory(factory).build();
    }

    @GetMapping("/me")
    public UserContext me() { return users.current(); }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        UserContext u = users.current();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metrics", txns.metrics(u.tenantId(), null));
        out.put("investigations", investigations.count(u.tenantId()));
        String gatewayStatus;
        try {
            gateway.get().uri("/health/liveliness").retrieve().toBodilessEntity();
            gatewayStatus = "UP";
        } catch (RuntimeException e) {
            gatewayStatus = "DOWN";
        }
        // Gateway liveness only says the proxy is running. Whether the model answers is proven by a completed investigation.
        out.put("model", Map.of("gateway", props.llm().gateway(), "alias", props.llm().model(), "configuredModel", props.llm().modelVersion(),
                "gatewayStatus", gatewayStatus, "killSwitch", guardrails.killSwitch()));
        var spend = guardrails.spend();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("spentUsd", spend.spentUsd());
        s.put("budgetUsd", spend.budgetUsd());
        s.put("remainingUsd", spend.remainingUsd());
        s.put("exhausted", spend.exhausted());
        s.put("llmCalls", spend.llmCalls());
        s.put("promptTokens", spend.promptTokens());
        s.put("completionTokens", spend.completionTokens());
        s.put("inputCostPerMtok", props.llm().inputCostPerMtok());
        s.put("outputCostPerMtok", props.llm().outputCostPerMtok());
        out.put("spend", s);
        return out;
    }

    @GetMapping("/transactions")
    @PreAuthorize("hasAuthority('SCOPE_txn:read')")
    public Page<TxnSummary> transactions(@RequestParam(required = false) String transactionId, @RequestParam(required = false) String merchant,
                                         @RequestParam(required = false) String acquirerId, @RequestParam(required = false) String paymentRail,
                                         @RequestParam(required = false) String eventType, @RequestParam(required = false) String status,
                                         @RequestParam(required = false) BigDecimal minAmount, @RequestParam(required = false) BigDecimal maxAmount,
                                         @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                         @RequestParam(required = false) String exceptionCode, @RequestParam(defaultValue = "25") int limit,
                                         @RequestParam(defaultValue = "0") int offset) {
        return txns.search(users.current().tenantId(), new TxnQuery(transactionId, merchant, acquirerId, paymentRail, eventType, status, minAmount,
                maxAmount, from, to, exceptionCode, limit, offset), 25, 200);
    }

    @GetMapping("/transactions/{id}")
    @PreAuthorize("hasAuthority('SCOPE_txn:read')")
    public TxnDetail transaction(@PathVariable String id) {
        return txns.detail(users.current().tenantId(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/analytics/compare")
    @PreAuthorize("hasAuthority('SCOPE_analytics:read')")
    public Comparison compare(@RequestParam(defaultValue = "acquirer") String dimension, @RequestParam(required = false) String exceptionCode) {
        return txns.compare(users.current().tenantId(), dimension, exceptionCode, null);
    }

    @GetMapping("/playbooks")
    public Collection<Playbook> playbooks() { return playbooks.all(); }

    @GetMapping("/tools")
    public Collection<ToolRegistry.Descriptor> tools() { return tools.catalogue(); }

    @GetMapping("/mcp/servers")
    public List<McpServers.Server> mcpServers() { return mcpServers.all(); }

    @GetMapping("/knowledge")
    @PreAuthorize("hasAuthority('SCOPE_knowledge:read')")
    public List<MemoryService.Item> knowledge(@RequestParam(required = false) String query, @RequestParam(required = false) String status) {
        UserContext u = users.current();
        if (query != null && !query.isBlank()) return memory.search(u, query, 8);
        // Only administrators see items that are pending review or rejected.
        return memory.list(u, u.has("admin") ? status : "APPROVED");
    }

    @PostMapping("/knowledge/{id}/review")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public Map<String, Object> reviewMemory(@PathVariable UUID id, @RequestParam String status) {
        if (!memory.review(users.current(), id, status)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("id", id, "status", status);
    }

    @PostMapping("/admin/knowledge/ingest")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public Map<String, Object> ingest() throws IOException { return Map.of("sections", memory.ingestKnowledge()); }

    @GetMapping("/admin/kill-switch")
    public Map<String, Object> killSwitch() { return Map.of("engaged", guardrails.killSwitch()); }

    @PostMapping("/admin/kill-switch")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public Map<String, Object> setKillSwitch(@RequestParam boolean engaged) {
        guardrails.setKillSwitch(engaged, users.current().userId());
        return Map.of("engaged", engaged);
    }

    /** The synthetic event producer for proactive investigations (Mode C). */
    @PostMapping("/events/synthetic")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public ProactiveService.Signal syntheticEvent(@RequestParam(defaultValue = "CLEARING_DELAY") String type, @RequestParam(required = false) String acquirerId) {
        return proactive.onEvent(users.current().tenantId(), type, acquirerId);
    }

    @PostMapping("/evaluations/runs")
    @PreAuthorize("hasAuthority('SCOPE_eval:run')")
    public Map<String, Object> startEvaluation() { return Map.of("runId", evaluation.startRun(users.current())); }

    @GetMapping(path = "/evaluations/runs", produces = MediaType.APPLICATION_JSON_VALUE)
    public String evaluationRuns() { return evaluation.runsJson(users.current().tenantId()); }

    @GetMapping(path = "/evaluations/runs/{runId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public String evaluationRun(@PathVariable UUID runId) {
        String json = evaluation.runJson(users.current().tenantId(), runId.toString());
        if (json == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return json;
    }

    @GetMapping("/evaluations/cases")
    public List<EvaluationService.GoldenCase> goldenCases() { return evaluation.cases(); }

    @GetMapping(path = "/improvements", produces = MediaType.APPLICATION_JSON_VALUE)
    public String improvements() { return evaluation.candidatesJson(users.current().tenantId()); }

    @PostMapping("/improvements/{id}/review")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public Map<String, Object> reviewImprovement(@PathVariable UUID id, @RequestParam String status) {
        if (!Set.of("APPROVED", "REJECTED").contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be APPROVED or REJECTED");
        if (!evaluation.reviewCandidate(users.current(), id.toString(), status)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("id", id, "status", status);
    }

    @RestControllerAdvice
    static class Errors {
        @ExceptionHandler(IllegalArgumentException.class)
        ProblemDetail badRequest(IllegalArgumentException e) { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage()); }

        @ExceptionHandler(IllegalStateException.class)
        ProblemDetail unavailable(IllegalStateException e) { return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()); }
    }
}
