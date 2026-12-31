package com.intelcops.txnagent.api;

import com.intelcops.txnagent.agent.InvestigationService;
import com.intelcops.txnagent.config.SecurityConfig.Users;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.evaluation.EvaluationService;
import com.intelcops.txnagent.guardrails.Guardrails;
import com.intelcops.txnagent.persistence.InvestigationStore;
import com.intelcops.txnagent.workflows.TemporalConfig;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@Profile("api")
@RequestMapping("/api/v1/investigations")
public class InvestigationController {
    static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "REFUSED", "CANCELLED", "REJECTED");

    public record StartRequest(@NotBlank @Size(max = 4000) String question, @Size(max = 5) List<String> transactionRefs,
                               @Size(max = 80) String sessionId, Boolean requireApproval, Boolean background) {}

    public record FeedbackRequest(@Min(-1) @Max(1) int rating, @Size(max = 1000) String comment) {}

    private final InvestigationService service;
    private final InvestigationStore store;
    private final Guardrails guardrails;
    private final EvaluationService evaluation;
    private final Users users;

    public InvestigationController(InvestigationService service, InvestigationStore store, Guardrails guardrails, EvaluationService evaluation, Users users) {
        this.service = service;
        this.store = store;
        this.guardrails = guardrails;
        this.evaluation = evaluation;
        this.users = users;
    }

    /** 202: the investigation runs as a durable workflow; follow it on the stream or by polling the detail. */
    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_investigate')")
    public ResponseEntity<Map<String, Object>> start(@Valid @RequestBody StartRequest req,
                                                     @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        UserContext user = users.current();
        if (!guardrails.tryAcquire(user)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded");
        var started = service.start(user, req.question(), req.transactionRefs(), req.sessionId(), idempotencyKey, "USER", null,
                Boolean.TRUE.equals(req.requireApproval()), Boolean.TRUE.equals(req.background()) ? TemporalConfig.BACKGROUND : TemporalConfig.INTERACTIVE);
        return ResponseEntity.accepted().body(Map.of("investigationId", started.investigationId(), "duplicate", started.duplicate()));
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public String list(@RequestParam(defaultValue = "50") @Max(200) int limit) { return store.listJson(users.current(), limit); }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public String detail(@PathVariable String id) {
        String json = store.detailJson(users.current(), uuid(id));
        if (json == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return json;
    }

    /**
     * Progress stream. The worker appends events to PostgreSQL and this tails them, resuming from Last-Event-ID.
     * ponytail: polls every 400ms per open stream; switch to LISTEN/NOTIFY or a broker if many streams are open at once.
     */
    @GetMapping(path = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String id, @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId) {
        UserContext user = users.current();
        String inv = uuid(id);
        if (store.access(user, inv).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        SseEmitter emitter = new SseEmitter(15 * 60_000L);
        Thread.startVirtualThread(() -> {
            long seq = lastEventId == null ? 0 : lastEventId;
            try {
                while (true) {
                    var events = store.eventsAfter(inv, seq);
                    for (var e : events) {
                        emitter.send(SseEmitter.event().id(String.valueOf(e.seq())).name(e.type()).data(e.payload(), MediaType.APPLICATION_JSON));
                        seq = e.seq();
                        if ("completed".equals(e.type())) { emitter.complete(); return; }
                    }
                    if (events.isEmpty() && TERMINAL.contains(String.valueOf(store.access(user, inv).orElseThrow().get("status")))) { emitter.complete(); return; }
                    Thread.sleep(400);
                }
            } catch (Exception e) {
                emitter.completeWithError(e); // client went away or timed out; it reconnects with Last-Event-ID
            }
        });
        return emitter;
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id) {
        access(id);
        service.cancel(uuid(id));
        return Map.of("investigationId", id, "cancelRequested", true);
    }

    @PostMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public Map<String, Object> decide(@PathVariable String id, @RequestParam boolean approved) {
        access(id);
        service.decide(uuid(id), approved, users.current().userId());
        return Map.of("investigationId", id, "approved", approved);
    }

    @GetMapping("/{id}/workflow")
    public Map<String, Object> workflow(@PathVariable String id) {
        Map<String, Object> row = access(id);
        return Map.of("workflowId", row.get("workflow_id"), "stage", service.stage(uuid(id)));
    }

    @PostMapping("/{id}/feedback")
    public Map<String, Object> feedback(@PathVariable String id, @Valid @RequestBody FeedbackRequest req) {
        UserContext user = users.current();
        if (req.rating() == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rating must be 1 or -1");
        if (!store.feedback(user, uuid(id), req.rating(), req.comment())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (req.rating() < 0) // operator feedback feeds the improvement loop as a proposal for human review
            evaluation.propose(user.tenantId(), "FEEDBACK", id, "operator-feedback", "Operator marked investigation " + id + " as unhelpful: "
                    + (req.comment() == null ? "(no comment)" : req.comment()), "Review the trace and tool audit, classify the failure and add a golden case that reproduces it.");
        return Map.of("investigationId", id, "recorded", true);
    }

    private Map<String, Object> access(String id) {
        return store.access(users.current(), uuid(id)).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static String uuid(String id) {
        try { return java.util.UUID.fromString(id).toString(); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
    }
}
