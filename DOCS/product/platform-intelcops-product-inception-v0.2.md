# Platform Intelcops — Product Inception Baseline

**Document ID:** PI-PROD-INC-001  
**Version:** 0.2  
**Status:** Approved baseline for continued inception (v0.2 approved by the product owner on 2026-12-29; editorial revision of v0.1, see change log); not a detailed implementation specification  
**Last updated:** 2026-12-29  
**Product:** Platform Intelcops

---

## 1. Purpose and status

This document records the approved product direction and the current architecture baseline for Platform Intelcops. It is intended to be the shared starting point for product discovery, architecture decisions, detailed specifications, and AI-assisted engineering.

This is **not** authorization to create every application or begin broad implementation. Detailed requirements, ADRs, security decisions, acceptance criteria, and implementation plans must be produced and reviewed before each delivery item is marked Ready.

### Status vocabulary

- **Approved:** Explicitly confirmed by the product owner.
- **Baseline recommendation:** Recommended direction to use during inception, still subject to detailed ADR/specification where appropriate.
- **Open:** Requires a product-owner or architecture decision.

## 2. Product vision

Platform Intelcops is an AI-first, cloud-native, open-source omnichannel customer operations and support platform. It should allow organizations to serve customers through AI agents, human teams, or a governed combination of both, while providing tenant isolation, configurable workflows, extensible channels, operational visibility, and replaceable technology integrations.

The platform is intended to be general-purpose rather than hard-coded for one industry.

### Product principles

1. AI-first, but not AI-only by assumption: support three explicit operating modes.
2. Tenant isolation and authorization are foundational, not optional add-ons.
3. Open-source and portability first; avoid unnecessary vendor lock-in.
4. Feature flags control rollout, but never replace authorization or business invariants.
5. Keep the Core and BFF modular initially; avoid premature microservice proliferation.
6. External AI, RAG, and agent-runtime technologies must be replaceable behind platform-owned contracts.
7. Security, auditability, observability, and testability are built into each application.
8. Use evidence-based, incremental delivery with human approval gates.

## 3. Approved product decisions

The following decisions were explicitly approved by the product owner.

| ID | Decision | Approved direction |
|---|---|---|
| PD-001 | AI-only failure behaviour | When AI cannot resolve an issue, offer a contact form. Persist the submission as a durable asynchronous human follow-up request. This is not live human takeover and must not convert the conversation to Human mode. |
| PD-002 | Tenant hierarchy | Tenant → Organization → Workspace → Channel. |
| PD-003 | Customer authentication | Support both anonymous guest sessions and authenticated customers. Support secure identity linking when a guest later authenticates. |
| PD-004 | External AI data policy | Use platform-approved model providers, require explicit tenant-level enablement, and minimize data sent externally by default. Sensitive data requires separately approved policy. |
| PD-005 | Platform source licence | Platform Intelcops source code uses Apache License 2.0. Third-party dependency policy is permissive-only with the approved licence set and PostgreSQL exception below. |

### 3.1 External AI data policy (PD-004)

Approved baseline:

- Only platform-approved external model providers may be used.
- A tenant administrator must explicitly enable external AI processing for the tenant.
- Send only the minimum context needed for the task.
- Avoid unnecessary personal data; apply appropriate detection, minimization, and redaction controls.
- Credentials, access tokens, API keys, and secrets must never be sent to model providers.
- Sensitive data is restricted by default and requires a separately approved policy.
- Attachment processing is disabled for external AI by default until separately assessed and enabled.
- Provider retention, training-use, processing location, data-processing terms, and subprocessor terms must be reviewed before approval.
- Store provider/model and policy-version audit metadata. Avoid storing raw sensitive prompts in ordinary logs or telemetry.
- Tenant data policy must be enforced server-side; it must not depend on widget-supplied flags or client-side configuration.
- Provider credentials remain server-side.
- Provider integrations remain behind a platform-owned `ModelProviderPort`.

Data minimization and redaction reduce risk but do not guarantee that all sensitive data will be detected. Provider approval requires documented review of the actual service, model, region, terms, and configuration.

### 3.2 Source and dependency licensing (PD-005)

- The Platform Intelcops project source licence is **Apache License 2.0**.
- Approved third-party dependency licences:
  - MIT
  - Apache License 2.0
  - BSD 2-Clause
  - BSD 3-Clause
  - PostgreSQL License (explicit exception; permissive, but not literally one of the above SPDX identifiers)
- Other licences require explicit review before adoption.
- GPL, AGPL, LGPL, and other copyleft licences are rejected by default unless the product owner explicitly approves an exception after legal and distribution-impact review.
- Preserve upstream copyright and licence notices.
- Run automated licence and vulnerability checks in CI.
- Generate and retain an SBOM for release artefacts.
- Review transitive dependencies, container images, plugins, fonts, icons, model weights, and bundled assets—not only direct package dependencies.
- Do not assume that all features of an OSS project are available under its community licence; check the exact edition, version, plugin, and feature boundary.
- Keep trademarks, logos, and product branding subject to their own usage terms; Apache 2.0 does not grant trademark rights.

## 4. Operating modes

The platform has three explicit conversation operating modes.

### 4.1 AI Agents Only

- AI agents provide customer-facing responses.
- No live human takeover, human assignment, or human queue is permitted.
- A customer request for a human does not silently change the mode.
- If AI cannot resolve the issue, it can offer the asynchronous contact form described below.
- The Core domain policy must enforce the no-human-takeover invariant. A feature flag alone is insufficient.

#### AI-only unresolved flow

1. AI detects an unresolved issue or reaches a configured failure condition.
2. Customer receives an honest explanation that the AI could not resolve the issue.
3. Customer is offered a contact form, subject to tenant configuration and applicable consent requirements.
4. Customer submits contact details, preferred contact method, request description, and consent where required.
5. Core persists a durable follow-up request linked to the tenant, workspace, customer/session, and conversation.
6. The request is made available to an authorized human team through a separate follow-up work queue or task workflow.
7. The customer receives confirmation that the request was submitted and that a human team will follow up asynchronously.
8. The conversation remains in AI-only mode. No live agent is attached and no human takeover is implied.

The follow-up request is a separate business object (for example, `FOLLOW_UP_REQUEST`), not a conversation handoff. It should have its own lifecycle, status, assignment, SLA, audit trail, and idempotent submission handling. The detailed schema and workflow require a later specification.

### 4.2 Human Only

- Human agents provide customer-facing responses.
- AI does not send customer-facing replies.
- An internal AI copilot may be considered as a separately configurable capability; this remains an open product decision.
- Human assignment, transfer, supervisor intervention, and queue management are supported.

### 4.3 AI First with Human Handoff

- AI handles the initial conversation.
- Human takeover can be initiated by customer request, policy/risk triggers, repeated failure, configured business rules, or supervisor intervention.
- Sentiment alone should not automatically trigger a handoff; it should be combined with other evidence and policy.
- A handoff packet should include a concise summary, relevant conversation history, timestamps, knowledge citations, tools attempted and results, handoff reason, and applicable policy/configuration version.
- Handoff must be explicit, auditable, and governed by workspace/channel policy.

### 4.4 Mode configuration and invariants

Baseline recommendation:

- Workspace defines the default operating mode.
- A channel may override the workspace default only when tenant policy permits it.
- Tenant policy establishes the upper boundary and cannot be weakened by a lower-level override.
- Conversation creation snapshots the effective mode and relevant policy/configuration version.
- Configuration changes apply to new conversations by default. Changes to active conversations require explicit, audited behaviour.
- Authorization, entitlement, operating-mode policy, and feature flags remain distinct concepts.

## 5. Tenant hierarchy and identity

### 5.1 Approved hierarchy

```text
Tenant
  └── Organization (many)
        └── Workspace (many)
              └── Channel (many)
```

Example: a tenant may represent a company; organizations may represent regional business units; workspaces may represent teams or locations; channels may represent web chat, email, WhatsApp, Instagram, and future integrations.

The exact semantics and permissions of each level must be documented in the tenant governance specification.

### 5.2 Tenant isolation

Approved architecture direction: shared PostgreSQL database and shared tables, with `tenant_id` and PostgreSQL Row-Level Security (RLS).

Required controls:

- Every tenant-owned row carries a tenant identifier.
- Tenant context is derived from verified identity and membership, never trusted from an arbitrary request header or body field.
- Runtime database roles must not be superusers, table owners, or have `BYPASSRLS`.
- Enable RLS on tenant-owned tables; evaluate `FORCE ROW LEVEL SECURITY` where appropriate.
- Set tenant context transaction-locally and safely with connection pooling.
- Use tenant-aware composite foreign keys and unique constraints where required.
- Use separate migration/owner credentials; runtime application credentials must not perform DDL.
- Test cross-tenant read, insert, update, delete, joins, background jobs, and bulk operations.
- Explicit privileged cross-tenant administration must be tightly controlled and audited.
- RLS is defence in depth and does not replace application authorization.

### 5.3 Customer authentication

Both customer access patterns are supported:

**Anonymous guest**
- Widget obtains a server-issued, scoped guest session.
- Guest identity/session tokens are short-lived or renewable under an explicit policy.
- The backend validates channel, tenant, origin, and session scope.
- The client cannot choose or forge tenant identity.

**Authenticated customer**
- Customer identity is established by a trusted authentication flow.
- Backend validates the identity and tenant/customer relationship.
- Authentication and authorization are distinct.

**Guest-to-authenticated linking**
- A guest may later authenticate and link an existing conversation only after secure verification.
- Do not merge accounts solely because email addresses match.
- Linking must be audited and protected against session fixation, account takeover, and cross-tenant linking.

## 6. Initial product scope and channel

- First fully working customer channel: Web chat.
- Future channel support should use a connector framework rather than hard-coded channel-specific business logic.
- Initial product is general-purpose, not industry-specific.
- Initial proof path: local Docker Compose, then a single-VPS demo, then a separately designed production deployment.
- A single VPS is a demo/staging milestone and a single failure domain; it is not high-availability production.

## 7. High-level application and technology landscape

The following project names and technologies are the current product direction. Detailed versions, boundaries, deployment and ADRs remain subject to validation.

| Project | Responsibility | Technology direction |
|---|---|---|
| `platform-widget` | Customer-facing web chat widget | Lit Web Components |
| `platform-agent-web` | Human agent dashboard | React |
| `platform-admin-web` | Platform/tenant administration | React |
| `platform-studio` | Configuration and AI/knowledge studio | React |
| `platform-bff` | Frontend-facing backend-for-frontend | Go, modular monolith |
| `platform-core` | Authoritative business domain and APIs | Java, Spring Boot, modular monolith |
| `platform-flyway` | Independent database DDL/DML lifecycle | Flyway |
| `platform-infra` | Local and later deployment infrastructure | Docker Compose initially |
| `platform-local` | Local scripts and developer onboarding | Scripts and documentation |
| `platform-rag` | Agentic RAG and knowledge capabilities | Python; implementation replaceable |
| `platform-agentos` | Agent runtime and orchestration | Python; implementation replaceable |

Infrastructure direction:

- Traefik: edge routing and TLS entry point.
- PostgreSQL: authoritative system of record.
- NATS JetStream: durable asynchronous business events and work distribution.
- Centrifugo: realtime delivery to connected clients.
- Valkey: Redis-compatible infrastructure for Centrifugo's distributed engine and related caching use cases.
- SeaweedFS: object/file storage for attachments and knowledge assets.
- OpenTelemetry: instrumentation and context propagation across applications and workers.

These are the selected direction, not a completed production architecture. Identity, secrets management, metrics/log storage, backup, and deployment details require explicit inception work.

## 8. Eventing and realtime architecture

PostgreSQL remains authoritative for business state. NATS JetStream and Centrifugo have distinct responsibilities.

### 8.1 Recommended message flow

1. Core receives a customer or agent command.
2. Core validates tenant, authorization, operating mode, and business rules.
3. Core commits business state and an outbox record in the same PostgreSQL transaction.
4. An outbox publisher publishes a versioned event to NATS JetStream.
5. Consumers process events idempotently and acknowledge only after successful durable processing.
6. For realtime updates, the responsible backend publishes through the Centrifugo server API.
7. Centrifugo distributes updates to authorized connected clients.
8. Clients use authorized channels and backend-issued connection/channel permissions.

### 8.2 Reliability rules

- Use transactional outbox for reliable publication from Core.
- Design JetStream consumers for at-least-once delivery, duplicate delivery, explicit acknowledgement, retry, and dead-letter/quarantine handling.
- Use idempotency keys and durable processing records.
- Include event ID, schema/version, tenant ID, aggregate ID, correlation ID, causation ID, timestamp, and trace context as appropriate.
- Preserve ordering where required, especially per conversation/aggregate.
- Support replay with version-aware consumers and operational safeguards.
- Centrifugo history/recovery is a realtime convenience, not the canonical conversation transcript.
- Do not assume Centrifugo's NATS broker uses JetStream semantics; keep the durable business-event path and realtime fan-out path separate. Use Centrifugo with its Redis-compatible engine backed by Valkey where this architecture is retained.

## 9. Platform-owned integration contracts

RAG and AgentOS implementations must be replaceable without changing Core business logic.

Candidate platform-owned ports:

### AgentExecutionPort
- Start execution.
- Stream events/status.
- Resume execution.
- Cancel execution.
- Retrieve result.
- Request/perform governed handoff in eligible modes.

### KnowledgePort
- Ingest content.
- Retrieve/query knowledge.
- Return citations and source metadata.
- Support tenant/workspace scoping and access policy.

### ModelProviderPort
- Generate/stream model output.
- Support provider/model selection under policy.
- Normalize provider errors, usage, and cost metadata.
- Enforce timeouts, quotas, retries, and circuit breakers.

### ToolExecutionPort
- Authorize tool invocation.
- Execute with tenant and user context.
- Enforce timeout, idempotency, audit, and compensation where appropriate.

Core remains responsible for authorization and authoritative business-state changes. AgentOS must not directly mutate Core-owned business state or bypass Core policy.

## 10. Security, privacy, and audit baseline

- Tenant context is verified and propagated through HTTP/gRPC, database transactions, NATS envelopes, AgentOS, RAG, object metadata, and realtime authorization.
- A tenant ID is a scope identifier, not proof of authorization.
- Secrets remain server-side and are not placed in browser bundles, prompts, logs, or telemetry.
- Use least-privilege service identities and network access.
- Validate webhook signatures and replay protection for future channel integrations.
- Apply rate limits, abuse protection, payload limits, and safe file handling.
- Separate immutable business audit records from diagnostic telemetry.
- Audit sensitive administration, identity linking, tenant policy changes, provider-policy decisions, follow-up requests, and agent/tool actions.
- Define retention, deletion, export, and data-subject workflows during privacy inception.
- Threat-model guest sessions, widget origins, token handling, tenant boundaries, prompt injection, tool execution, and file ingestion.

## 11. Feature flags, entitlements, and authorization

Keep these concepts separate:

- **Feature flag:** controls rollout or operational enablement.
- **Entitlement:** determines whether a tenant has purchased or is permitted to use a capability.
- **Authorization:** determines whether a principal may perform an action on a resource.
- **Operating-mode policy:** determines which actions and transitions are valid in a conversation mode.

A feature flag must never be the sole enforcement mechanism for AI-only no-human-takeover. Core domain policy must deny invalid transitions regardless of flag state.

OpenFeature may be considered as a vendor-neutral application API, but it is not itself a flag evaluation backend. Select a provider/management system through a later ADR.

## 12. Observability

OpenTelemetry instrumentation is required in every application and background worker.

Baseline:
- Distributed traces, metrics, and structured logs.
- W3C trace context propagation through HTTP/gRPC and NATS message headers.
- Correlation across widget, BFF, Core, AgentOS, RAG, database, and event consumers.
- Tenant-aware operational dimensions while avoiding high-cardinality or sensitive labels.
- Never emit secrets, raw credentials, or unnecessary customer content into telemetry.
- Audit records remain distinct from traces and logs.
- Define SLOs, dashboards, alerting, sampling, and retention during NFR/operations inception.

## 13. Deployment evolution

### Stage 1 — Local development
- Docker Compose.
- Local development scripts and documented prerequisites.
- Persistent local volumes and repeatable migrations.
- No Kubernetes requirement.

### Stage 2 — Single-VPS demo
- TLS and firewall.
- Private internal network for databases and messaging.
- Managed secrets or carefully protected server-side secrets.
- Persistent storage and automated backups.
- Health checks, restart policy, logs, metrics, and restore test.
- Explicitly document the single-failure-domain limitation.

### Stage 3 — Production design
Before production, define:
- Availability and failure-domain strategy.
- Multi-instance application topology.
- PostgreSQL HA, backup, restore, and point-in-time recovery.
- JetStream replication and recovery.
- Object storage durability.
- Capacity and load targets.
- SLOs, RTO, RPO, retention, incident response, security operations, and disaster recovery.
- Deployment/rollback and schema compatibility strategy.

## 14. AI-first engineering operating model

### 14.1 Systems of record

- Plane: product and engineering work tracking (Epics, features, tasks, bugs, research/architecture items, cycles and status).
- GitHub: source code, specs, ADRs, pull requests, CI and verification evidence.
- SDD: specification-driven delivery workflow; evaluate and select the exact tool/process during inception.
- AIPDLC: product lifecycle from discovery through product learning.
- AI-DLC: engineering lifecycle, including Inception, Construction, and Operations.
- Claude Code: primary AI engineering environment.
- Developer AI Harness: permissions, tools, context, hooks, approvals, session control and audit for developer agents.
- Software Factory: reusable workflows, playbooks, templates, generators, quality gates and validation automation.
- Nx: workspace/project graph and task orchestration; native Gradle, Go, Python and pnpm tooling remains authoritative for each ecosystem.

Customer-facing AgentOS agents are separate from developer AI agents and must not share their identities, permissions, secrets, tools, or execution environments.

### 14.2 Delegation and approval

- Main Claude session acts as engineering orchestrator.
- Use bounded subagents for research, product analysis, architecture, implementation, QA, security/quality review, and DevOps.
- Start with subagents and explicit handoffs; do not introduce experimental multi-agent coordination without demonstrated need.
- Use isolated branches/worktrees and clear file ownership for parallel implementation.
- Independent review and human approval are required before merge/release.
- Agents must not self-approve or self-merge protected changes.

### 14.3 Playbooks

Initial documentation playbooks:
- product-discovery
- product-inception
- architecture-discovery
- feature-delivery
- database-change
- infrastructure-change
- quality-review
- release-readiness

Later candidates:
- bug-investigation
- technical-research
- incident-response

Keep playbooks as version-controlled documentation first; convert suitable workflows into Claude Skills only when their behaviour is stable. The `SKILLS/` directory is reserved; do not create or install a `platform-skills` project until explicitly approved.

### 14.4 Two-stream laptop workflow

**Planning stream:** Product owner/chief architect clarifies needs, researches options, writes and approves specs/ADRs, decomposes Plane work, and marks work Ready.

**Execution stream:** An implementation laptop claims a Ready Plane item, reads the approved spec and repository instructions, creates a feature branch, implements bounded work, runs tests, requests independent review, and opens a PR containing Plane ID, spec/ADR links, affected Nx projects, test evidence, and risks.

Suggested Plane statuses: Backlog → Ready → In Progress → Human Review → Blocked (when applicable) → Done.

Definition of Ready:
- Problem and outcome are clear.
- Scope and non-goals are stated.
- Approved spec exists in Git.
- Acceptance criteria are testable.
- Architecture contracts and dependencies are identified.
- Target Nx project and ownership are known.
- Risks and security implications are understood.

Definition of Done:
- Implementation matches the approved spec.
- Relevant automated tests pass.
- Tenant isolation and authorization tests pass where applicable.
- Observability and audit requirements are implemented.
- Documentation and migrations are updated.
- Independent review is complete.
- CI is green and evidence is linked.
- Human approval and merge are complete.

## 15. Nx repository baseline and documentation placement

The existing Nx workspace uses the custom domain folder taxonomy below. Do not move it to conventional root `apps/` and `libs/` folders without an approved architecture decision.

```text
platform-intelcops/
├── UIUX/
├── FE/
│   ├── APPS/
│   └── LIBS/
├── BE/
│   ├── BFFS/
│   └── SERVICES/
├── AI/
│   ├── RAG/
│   └── AGENTOS/
├── DATA/
│   └── DB/
├── INFRA/
├── LOCAL/
├── SKILLS/                 # reserved; no platform-skills project yet
├── QA/
├── QUALITY/
├── DOCS/
│   └── product/
├── tools/
│   ├── generators/
│   └── scripts/
├── .claude/
└── .github/
```

Place this document at:

```text
DOCS/product/platform-intelcops-product-inception-v0.2.md
```

The root `CLAUDE.md` should be the concise entry point for Claude Code. It should instruct Claude to read `nxworkspace.md` and this product inception document before proposing or implementing product work. Keep `CLAUDE.md` concise and link to authoritative documents rather than copying their contents.

Suggested root `CLAUDE.md` addition:

```markdown
## Product context and approved baseline

Before product, architecture, or implementation work:
1. Read `nxworkspace.md` for the Nx workspace structure, project conventions, and commands.
2. Read `DOCS/product/platform-intelcops-product-inception-v0.2.md` for the approved product direction and architecture baseline.
3. Treat decisions marked Approved as constraints. Do not silently reinterpret or reverse them.
4. Treat recommendations and open items as unapproved until the product owner confirms them or an ADR is approved.
5. Do not create application projects, change the repository taxonomy, or start broad implementation unless the user explicitly authorizes the work.
6. For material architecture choices, research options and create an ADR/specification before implementation.
7. Keep product requirements, specifications, ADRs, implementation, tests, and Plane work traceable.
```

## 16. Inception phases

1. **Workspace baseline:** Nx, Git, pnpm, custom taxonomy, custom project generator, Claude Nx integration, repository instructions.
2. **Product inception:** vision, personas, capability map, operating modes, web-chat journey, product outcomes, metrics, non-goals.
3. **Architecture inception:** context/container views, Core/BFF module boundaries, tenant/data model, conversation/mode model, sync API and async event contracts, RAG/AgentOS ports, realtime/event design, security and NFRs, ADRs.
4. **Developer AI operating system:** CLAUDE.md, agent roles/permissions, playbooks, Plane integration, SDD workflow, branch/worktree/PR conventions and human approval.
5. **Infrastructure/database inception:** local Compose, PostgreSQL RLS, Flyway, JetStream, Centrifugo/Valkey, SeaweedFS, Traefik, OpenTelemetry, secrets, backup/restore.
6. **First web-chat vertical slice:** tenant/workspace/channel provisioning, widget config, guest/authenticated customer session, conversation, message persistence, outbox/event flow, AI execution/RAG integration (initially stubbed if needed), response streaming, traces, mode-invariant tests.
7. **Production readiness:** HA, capacity, noisy-neighbour controls, RTO/RPO, security threat model, deployment, incident response and operational readiness.

## 17. Candidate product Epic portfolio

Create and prioritize Plane Epics only after inception and the delivery workflow are approved.

1. Platform Foundation and Tenant Governance
2. Web Chat Customer Experience
3. Conversation and Messaging Core
4. Human Workforce Operations
5. AI Agent Operations
6. Knowledge and RAG Operations
7. Operating Modes and Handoff Governance
8. Realtime and Event Infrastructure
9. Platform Administration and Studio
10. Observability, Security and Operational Readiness
11. SaaS Usage, Entitlements and Billing Foundation
12. Omnichannel Connector Framework

## 18. Open decisions and research items

The following remain open and must not be treated as approved merely because they appear in this document:

1. Human-only mode: whether an internal AI copilot is enabled as an optional capability.
2. Initial scale targets: concurrent sessions, message throughput, latency, tenant count, and growth assumptions.
3. SLOs, data retention, RTO and RPO.
4. Future channel priority after web chat.
5. Detailed identity provider and authentication protocol selection.
6. Secrets management, observability backend, and feature-flag evaluation backend.
7. Exact operating-mode configuration precedence and active-conversation change semantics.
8. Detailed data classification, regional processing and retention policy for each approved external AI provider.
9. Detailed follow-up request lifecycle, SLA, consent language, and human-team workflow.
10. Exact project-level implementation templates and quality gates.

## 19. Immediate next steps

1. Copy this document to `DOCS/product/platform-intelcops-product-inception-v0.2.md`.
2. Add the product-context section to the root `CLAUDE.md` (or create the file if absent), preserving existing instructions.
3. Ask Claude to read and summarize the repository baseline and identify inconsistencies; do not ask it to implement product code yet.
4. Create an inception decision log and architecture ADRs for the highest-impact technical decisions.
5. Define the first infrastructure/database requirements before creating `platform-infra` or `platform-flyway`.
6. Validate the AI-assisted delivery workflow with a small documentation-only Plane work item.
7. Only then approve the first implementation Epic and its Ready work items.

---

**Document control:** This is the v0.2 product inception baseline. Approved decisions are authoritative until superseded through an explicit product-owner decision and corresponding document/ADR update. Recommendations and open questions are not approvals.

## Change log

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-12-29 | Initial approved baseline. |
| 0.2 | 2026-12-29 | Editorial only. Section 7: `platform-agentWeb` renamed `platform-agent-web` and `platform-adminWeb` renamed `platform-admin-web`, to satisfy the lowercase kebab-case rule in `nxworkspace.md` section 4 and the `platform-project` generator. Self-references to the file path updated to v0.2 (sections 15 and 19). No approved decision (PD-001 to PD-005), recommendation or open item was changed. |
