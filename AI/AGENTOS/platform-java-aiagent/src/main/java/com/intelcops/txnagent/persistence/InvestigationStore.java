package com.intelcops.txnagent.persistence;

import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Investigation state. Read models are assembled as JSON by PostgreSQL, so there is no row-mapping layer to maintain. */
@Repository
public class InvestigationStore {
    private static final String VIEW = """
            SELECT r.investigation_id AS "investigationId", r.user_id AS "userId", r.session_id AS "sessionId", r.mode, r.question,
                   r.transaction_refs AS "transactionRefs", r.workflow_id AS "workflowId", r.task_queue AS "taskQueue", r.status,
                   r.playbook_id AS "playbookId", r.playbook_version AS "playbookVersion", r.playbook_reason AS "playbookReason",
                   r.trace_id AS "traceId", r.created_at AS "createdAt", r.started_at AS "startedAt", r.completed_at AS "completedAt",
                   s.outcome, s.report, s.tool_calls AS "toolCalls", s.llm_calls AS "llmCalls", s.prompt_tokens AS "promptTokens",
                   s.completion_tokens AS "completionTokens", s.cost_usd AS "costUsd", s.model_alias AS "modelAlias",
                   s.model_version AS "modelVersion", s.prompt_version AS "promptVersion", s.eval_score AS "evalScore",
                   s.eval_detail AS "evalDetail", s.feedback_rating AS "feedbackRating", s.feedback_comment AS "feedbackComment"
            FROM investigation_requests r LEFT JOIN investigation_results s USING (investigation_id)
            WHERE r.tenant_id = :tenant AND (:admin OR r.user_id = :user)""";

    private final JdbcClient jdbc;
    private final JsonMapper mapper;

    public InvestigationStore(JdbcClient jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** @return the id of the already-existing investigation for this idempotency key, or empty when the row was created */
    public Optional<String> createIfAbsent(InvestigationInput in, String idempotencyKey, String workflowId, String taskQueue) {
        int inserted = jdbc.sql("INSERT INTO investigation_requests (investigation_id, tenant_id, user_id, session_id, mode, question, transaction_refs, "
                        + "idempotency_key, workflow_id, task_queue, status) VALUES (?::uuid, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, 'QUEUED') "
                        + "ON CONFLICT (tenant_id, idempotency_key) DO NOTHING")
                .params(in.investigationId(), in.user().tenantId(), in.user().userId(), in.sessionId(), in.mode(), in.question(),
                        mapper.writeValueAsString(in.transactionRefs()), idempotencyKey, workflowId, taskQueue).update();
        return inserted == 1 ? Optional.empty() : jdbc.sql("SELECT investigation_id::text FROM investigation_requests WHERE tenant_id = ? AND idempotency_key = ?")
                .params(in.user().tenantId(), idempotencyKey).query(String.class).optional();
    }

    public void setStatus(String id, String status) {
        jdbc.sql("UPDATE investigation_requests SET status = ?, started_at = coalesce(started_at, now()) WHERE investigation_id = ?::uuid "
                + "AND status NOT IN ('COMPLETED','FAILED','REFUSED','CANCELLED','REJECTED')").params(status, id).update();
    }

    public void setPlaybook(String id, String playbookId, String version, String reason, String traceId) {
        jdbc.sql("UPDATE investigation_requests SET playbook_id = ?, playbook_version = ?, playbook_reason = ?, trace_id = coalesce(?, trace_id) WHERE investigation_id = ?::uuid")
                .params(playbookId, version, reason, traceId, id).update();
    }

    public void emit(String id, String type, String payloadJson) {
        jdbc.sql("INSERT INTO investigation_events (investigation_id, type, payload) VALUES (?::uuid, ?, ?::jsonb)").params(id, type, payloadJson).update();
    }

    /** Idempotent: a retried completion overwrites the same row and keeps any feedback already given. */
    public void complete(String id, String status, String outcome, String reportJson, int toolCalls, int llmCalls, int promptTokens,
                         int completionTokens, BigDecimal costUsd, String modelAlias, String modelVersion, String promptVersion,
                         double evalScore, String evalDetailJson) {
        jdbc.sql("INSERT INTO investigation_results (investigation_id, outcome, report, tool_calls, llm_calls, prompt_tokens, completion_tokens, cost_usd, "
                        + "model_alias, model_version, prompt_version, eval_score, eval_detail) VALUES (?::uuid, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb) "
                        + "ON CONFLICT (investigation_id) DO UPDATE SET outcome = EXCLUDED.outcome, report = EXCLUDED.report, tool_calls = EXCLUDED.tool_calls, "
                        + "llm_calls = EXCLUDED.llm_calls, prompt_tokens = EXCLUDED.prompt_tokens, completion_tokens = EXCLUDED.completion_tokens, "
                        + "cost_usd = EXCLUDED.cost_usd, eval_score = EXCLUDED.eval_score, eval_detail = EXCLUDED.eval_detail")
                .params(id, outcome, reportJson, toolCalls, llmCalls, promptTokens, completionTokens, costUsd, modelAlias, modelVersion,
                        promptVersion, BigDecimal.valueOf(evalScore), evalDetailJson).update();
        jdbc.sql("UPDATE investigation_requests SET status = ?, completed_at = now() WHERE investigation_id = ?::uuid").params(status, id).update();
    }

    public boolean feedback(UserContext user, String id, int rating, String comment) {
        return jdbc.sql("UPDATE investigation_results s SET feedback_rating = ?, feedback_comment = ?, feedback_by = ? FROM investigation_requests r "
                        + "WHERE r.investigation_id = s.investigation_id AND s.investigation_id = ?::uuid AND r.tenant_id = ? AND (? OR r.user_id = ?)")
                .params(rating, comment, user.userId(), id, user.tenantId(), user.has("admin"), user.userId()).update() == 1;
    }

    public String listJson(UserContext user, int limit) {
        return json("SELECT coalesce(jsonb_agg(to_jsonb(x)), '[]'::jsonb)::text FROM (" + VIEW + " ORDER BY r.created_at DESC LIMIT :limit) x", user)
                .param("limit", limit).query(String.class).single();
    }

    /** Null when the investigation does not exist or belongs to another tenant or (for non-admins) another user. */
    public String detailJson(UserContext user, String id) {
        return json("SELECT (to_jsonb(x) || jsonb_build_object("
                + "'events', (SELECT coalesce(jsonb_agg(jsonb_build_object('seq', e.seq, 'type', e.type, 'payload', e.payload, 'at', e.created_at) ORDER BY e.seq), '[]'::jsonb) "
                + "           FROM investigation_events e WHERE e.investigation_id = x.\"investigationId\"),"
                + "'toolAudit', (SELECT coalesce(jsonb_agg(jsonb_build_object('tool', a.tool_id, 'version', a.tool_version, 'source', a.source, 'arguments', a.arguments, "
                + "           'outcome', a.outcome, 'detail', a.detail, 'durationMs', a.duration_ms, 'at', a.created_at) ORDER BY a.id), '[]'::jsonb) "
                + "           FROM tool_audit a WHERE a.investigation_id = x.\"investigationId\")))::text "
                + "FROM (" + VIEW + " AND r.investigation_id = CAST(:id AS uuid)) x", user).param("id", id).query(String.class).optional().orElse(null);
    }

    public record Event(long seq, String type, String payload) {}

    public List<Event> eventsAfter(String id, long afterSeq) {
        return jdbc.sql("SELECT seq, type, payload::text FROM investigation_events WHERE investigation_id = ?::uuid AND seq > ? ORDER BY seq LIMIT 200")
                .params(id, afterSeq).query((rs, i) -> new Event(rs.getLong(1), rs.getString(2), rs.getString(3))).list();
    }

    /** status, workflow_id, user_id for an investigation visible to this user. */
    public Optional<Map<String, Object>> access(UserContext user, String id) {
        return jdbc.sql("SELECT status, workflow_id, user_id FROM investigation_requests WHERE investigation_id = ?::uuid AND tenant_id = ? AND (? OR user_id = ?)")
                .params(id, user.tenantId(), user.has("admin"), user.userId()).query().listOfRows().stream().findFirst();
    }

    public long count(String tenant) {
        return jdbc.sql("SELECT count(*) FROM investigation_requests WHERE tenant_id = ?").param(tenant).query(Long.class).single();
    }

    private JdbcClient.StatementSpec json(String sql, UserContext user) {
        return jdbc.sql(sql).param("tenant", user.tenantId()).param("admin", user.has("admin")).param("user", user.userId());
    }
}
