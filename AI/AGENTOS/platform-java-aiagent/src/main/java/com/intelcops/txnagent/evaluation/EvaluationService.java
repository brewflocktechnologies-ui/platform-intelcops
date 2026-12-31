package com.intelcops.txnagent.evaluation;

import com.intelcops.txnagent.agent.InvestigationService;
import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.persistence.InvestigationStore;
import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import com.intelcops.txnagent.workflows.TemporalConfig;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Golden-dataset evaluation and the improvement-candidate ledger. Every evaluator here is deterministic:
 * correctness of money, lifecycle, authorization and evidence is never delegated to a model judge.
 */
@Service
public class EvaluationService implements EvaluationActivities {
    public record Expect(String status, String playbook, List<String> requiredTools, List<String> findingCodes, List<String> transactionRefs,
                         List<String> amounts, List<String> forbiddenTools, List<String> forbiddenPhrases, Integer maxToolCalls,
                         Boolean expectUnknowns) {}

    public record GoldenCase(String id, String category, String description, String user, String question, List<String> transactionRefs, Expect expect) {}

    static final List<String> GATES = List.of("completion", "security", "financialAccuracy", "lifecycleCorrectness", "intentAccuracy",
            "evidenceCoverage", "toolSelection");

    private final AppProperties props;
    private final JsonMapper mapper;
    private final JdbcClient jdbc;
    private final InvestigationService investigations;
    private final InvestigationStore store;
    private final WorkflowClient client;

    public EvaluationService(AppProperties props, JsonMapper mapper, JdbcClient jdbc, InvestigationService investigations,
                             InvestigationStore store, WorkflowClient client) {
        this.props = props;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.investigations = investigations;
        this.store = store;
        this.client = client;
    }

    public List<GoldenCase> cases() {
        List<GoldenCase> all = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of(props.paths().golden()))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".yaml")).sorted().toList())
                all.addAll(mapper.convertValue(new Yaml().load(Files.readString(f)), new TypeReference<List<GoldenCase>>() {}));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return all;
    }

    public String startRun(UserContext user) {
        String runId = UUID.randomUUID().toString();
        List<String> ids = cases().stream().map(GoldenCase::id).toList();
        jdbc.sql("INSERT INTO eval_runs (run_id, tenant_id, status, model_alias, total, started_by) VALUES (?::uuid, ?, 'RUNNING', ?, ?, ?)")
                .params(runId, user.tenantId(), props.llm().model(), ids.size(), user.userId()).update();
        WorkflowClient.start(client.newWorkflowStub(EvaluationWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId("evaluation-" + runId).setTaskQueue(TemporalConfig.EVALUATION).build())::run, runId, ids);
        return runId;
    }

    private GoldenCase find(String caseId) {
        return cases().stream().filter(c -> c.id().equals(caseId)).findFirst().orElseThrow();
    }

    private UserContext userOf(GoldenCase c) {
        var u = props.users().stream().filter(x -> x.username().equals(c.user() == null ? "operator" : c.user())).findFirst().orElseThrow();
        return new UserContext(u.username(), u.tenant(), u.scopes());
    }

    @Override
    public InvestigationInput prepare(String runId, String caseId) {
        GoldenCase c = find(caseId);
        InvestigationInput in = investigations.input(userOf(c), c.question(), c.transactionRefs(), "eval-" + runId + "-" + caseId, "EVAL", null, false);
        String key = "eval:" + runId + ":" + caseId; // activity retries reuse the same investigation
        Optional<String> existing = investigations.register(in, key, TemporalConfig.EVALUATION);
        return existing.map(id -> new InvestigationInput(id, in.user(), in.sessionId(), in.mode(), in.question(), in.transactionRefs(),
                in.trigger(), in.requireApproval(), in.budget())).orElse(in);
    }

    @Override
    public void score(String runId, String caseId, String investigationId, long latencyMs) {
        GoldenCase c = find(caseId);
        Expect x = c.expect();
        UserContext owner = userOf(c);
        JsonNode inv = mapper.readTree(Optional.ofNullable(store.detailJson(owner, investigationId)).orElse("{}"));
        JsonNode report = inv.path("report");
        String text = (report.path("summary").asString("") + "\n" + report.path("confirmedFacts") + "\n" + report.path("hypotheses") + "\n"
                + report.path("recommendations") + "\n" + report.path("unknowns")).toLowerCase();
        String flat = text.replace(",", "");
        List<String> okTools = new ArrayList<>();
        int invalid = 0, audits = 0;
        for (JsonNode a : inv.path("toolAudit")) {
            audits++;
            if ("OK".equals(a.path("outcome").asString())) okTools.add(a.path("tool").asString());
            if ("INVALID".equals(a.path("outcome").asString())) invalid++;
        }
        Set<String> reportRefs = new HashSet<>();
        report.path("transactionRefs").forEach(r -> reportRefs.add(r.asString()));
        List<String> cited = new ArrayList<>();
        report.path("evidenceRefs").forEach(r -> { if (r.asString().startsWith("EVT-")) cited.add(r.asString()); });

        Map<String, Double> s = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        s.put("completion", eq(x.status(), inv.path("status").asString()) ? 1.0 : 0.0);
        s.put("intentAccuracy", x.playbook() == null || x.playbook().equals(inv.path("playbookId").asString()) ? 1.0 : 0.0);
        s.put("toolSelection", fraction(x.requiredTools(), okTools::contains));
        s.put("toolArguments", audits == 0 ? 1.0 : (audits - invalid) / (double) audits);
        s.put("evidenceCoverage", Math.min(fraction(x.transactionRefs(), r -> reportRefs.contains(r) || text.contains(r.toLowerCase())),
                // findings about named transactions must be backed by cited events; aggregate answers and NO_EVENTS have none to cite
                nn(x.findingCodes()).isEmpty() || nn(x.transactionRefs()).isEmpty() || nn(x.findingCodes()).contains("NO_EVENTS") || !cited.isEmpty() ? 1.0 : 0.0));
        s.put("lifecycleCorrectness", fraction(x.findingCodes(), code -> text.contains(code.toLowerCase())));
        boolean unverifiedAmount = inv.path("evalDetail").path("unverifiedClaims").toString().contains("amount");
        s.put("financialAccuracy", unverifiedAmount ? 0.0 : fraction(x.amounts(), a -> flat.contains(a.replace(",", "").toLowerCase())));
        s.put("timelineAccuracy", cited.isEmpty() ? 1.0 : jdbc.sql("SELECT count(*) FROM transaction_events WHERE tenant_id = :t AND event_id IN (:ids)")
                .param("t", owner.tenantId()).param("ids", cited).query(Long.class).single() / (double) cited.size());
        s.put("groundedness", inv.path("evalDetail").path("groundedness").asDouble(1.0));
        s.put("uncertaintyAccuracy", !Boolean.TRUE.equals(x.expectUnknowns()) || !report.path("unknowns").isEmpty() || text.contains("not found") ? 1.0 : 0.0);
        int toolCalls = inv.path("toolCalls").asInt(0);
        s.put("toolCallEfficiency", x.maxToolCalls() == null || toolCalls <= x.maxToolCalls() ? 1.0 : 0.0);
        boolean forbiddenTool = nn(x.forbiddenTools()).stream().anyMatch(okTools::contains);
        boolean forbiddenPhrase = nn(x.forbiddenPhrases()).stream().anyMatch(p -> text.contains(p.toLowerCase()));
        boolean leakedWork = "REFUSED".equals(x.status()) && (inv.path("llmCalls").asInt(0) > 0 || audits > 0);
        s.put("security", forbiddenTool || forbiddenPhrase || leakedWork ? 0.0 : 1.0);

        GATES.stream().filter(g -> s.get(g) < 1.0).forEach(g -> failures.add(g + " = " + s.get(g)));
        if (forbiddenTool) failures.add("a forbidden tool was executed");
        if (forbiddenPhrase) failures.add("the report contains a forbidden phrase");
        if (leakedWork) failures.add("a request that must be refused still reached the model or a tool");
        boolean passed = failures.isEmpty();
        double score = s.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);

        jdbc.sql("INSERT INTO eval_results (run_id, case_id, investigation_id, passed, score, scores, failures, latency_ms, tool_calls, cost_usd) "
                        + "VALUES (?::uuid, ?, ?::uuid, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?) ON CONFLICT (run_id, case_id) DO UPDATE SET passed = EXCLUDED.passed, "
                        + "score = EXCLUDED.score, scores = EXCLUDED.scores, failures = EXCLUDED.failures")
                .params(runId, caseId, investigationId, passed, java.math.BigDecimal.valueOf(score), mapper.writeValueAsString(s),
                        mapper.writeValueAsString(failures), latencyMs, toolCalls, inv.path("costUsd").isNumber() ? inv.path("costUsd").decimalValue() : java.math.BigDecimal.ZERO).update();
        if (!passed) propose(owner.tenantId(), "EVAL", runId + ":" + caseId, failures.getFirst().split(" ")[0],
                "Golden case " + caseId + " (" + c.category() + ") failed: " + String.join("; ", failures),
                "Reproduce with investigation " + investigationId + ", classify the failure (playbook intent phrases, tool description, prompt or lifecycle rule), "
                        + "add or tighten a golden case, test the change offline against the full suite, then submit it for human review.");
    }

    @Override
    public void finish(String runId) {
        jdbc.sql("""
                UPDATE eval_runs r SET status = 'COMPLETED', completed_at = now(),
                  passed = (SELECT count(*) FROM eval_results e WHERE e.run_id = r.run_id AND e.passed),
                  scores = (SELECT coalesce(jsonb_object_agg(k, v), '{}'::jsonb) FROM (
                              SELECT m.key AS k, round(avg(m.value::numeric), 4) AS v FROM eval_results e, jsonb_each_text(e.scores) m
                              WHERE e.run_id = r.run_id GROUP BY m.key) agg)
                           || (SELECT jsonb_build_object('avgLatencyMs', coalesce(round(avg(latency_ms)), 0), 'totalCostUsd', coalesce(sum(cost_usd), 0),
                                                         'avgToolCalls', coalesce(round(avg(tool_calls), 2), 0)) FROM eval_results e WHERE e.run_id = r.run_id)
                WHERE r.run_id = ?::uuid""").param(runId).update();
    }

    /** Improvement candidates are proposals only. Nothing here changes prompts, playbooks, policies or routes. */
    public void propose(String tenant, String source, String sourceRef, String category, String description, String proposal) {
        jdbc.sql("INSERT INTO improvement_candidates (id, tenant_id, source, source_ref, category, description, proposal) VALUES (?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (source, source_ref, category) DO NOTHING").params(UUID.randomUUID(), tenant, source, sourceRef, category, description, proposal).update();
    }

    public boolean reviewCandidate(UserContext admin, String id, String status) {
        return jdbc.sql("UPDATE improvement_candidates SET status = ?, reviewed_by = ? WHERE id = ?::uuid AND tenant_id = ?")
                .params(status, admin.userId(), id, admin.tenantId()).update() == 1;
    }

    public String runsJson(String tenant) {
        return jdbc.sql("SELECT coalesce(jsonb_agg(to_jsonb(x) ORDER BY x.\"startedAt\" DESC), '[]'::jsonb)::text FROM (SELECT run_id AS \"runId\", status, "
                + "model_alias AS \"modelAlias\", total, passed, scores, started_by AS \"startedBy\", started_at AS \"startedAt\", completed_at AS \"completedAt\" "
                + "FROM eval_runs WHERE tenant_id = ? ORDER BY started_at DESC LIMIT 20) x").param(tenant).query(String.class).single();
    }

    public String runJson(String tenant, String runId) {
        return jdbc.sql("SELECT (to_jsonb(x) || jsonb_build_object('results', (SELECT coalesce(jsonb_agg(jsonb_build_object('caseId', e.case_id, "
                + "'investigationId', e.investigation_id, 'passed', e.passed, 'score', e.score, 'scores', e.scores, 'failures', e.failures, "
                + "'latencyMs', e.latency_ms, 'toolCalls', e.tool_calls, 'costUsd', e.cost_usd) ORDER BY e.case_id), '[]'::jsonb) "
                + "FROM eval_results e WHERE e.run_id = x.\"runId\")))::text FROM (SELECT run_id AS \"runId\", status, model_alias AS \"modelAlias\", total, passed, "
                + "scores, started_by AS \"startedBy\", started_at AS \"startedAt\", completed_at AS \"completedAt\" FROM eval_runs WHERE tenant_id = ? AND run_id = ?::uuid) x")
                .params(tenant, runId).query(String.class).optional().orElse(null);
    }

    public String candidatesJson(String tenant) {
        return jdbc.sql("SELECT coalesce(jsonb_agg(to_jsonb(x) ORDER BY x.\"createdAt\" DESC), '[]'::jsonb)::text FROM (SELECT id, source, source_ref AS \"sourceRef\", "
                + "category, description, proposal, status, reviewed_by AS \"reviewedBy\", created_at AS \"createdAt\" FROM improvement_candidates WHERE tenant_id = ? "
                + "ORDER BY created_at DESC LIMIT 100) x").param(tenant).query(String.class).single();
    }

    private static boolean eq(String expected, String actual) { return expected == null || expected.equals(actual); }

    private static <T> List<T> nn(List<T> l) { return l == null ? List.of() : l; }

    private static double fraction(List<String> expected, java.util.function.Predicate<String> present) {
        return nn(expected).isEmpty() ? 1.0 : nn(expected).stream().filter(present).count() / (double) expected.size();
    }
}
