# ADR-002: System context and container architecture

| Field | Value |
|---|---|
| Status | Approved |
| Date | 2026-12-29 |
| Author | Engineering orchestrator (Claude Code) |
| Approver | Product owner, 2026-12-29 |
| Serves | PD-001 to PD-005; inception document v0.2 sections 4, 5, 7, 8, 9, 10, 11, 12 |
| Plane item | None yet |
| Related | [ADR-001](ADR-001-documentation-conventions.md); planned ADR-003 to ADR-015 (see section 15) |
| Affected Nx projects | None exist yet. Future: `platform-widget`, `platform-agent-web`, `platform-admin-web`, `platform-studio`, `platform-bff`, `platform-core`, `platform-agentos`, `platform-rag`, `platform-flyway`, `platform-infra` |

Source document: [`platform-intelcops-product-inception-v0.2.md`](../../product/platform-intelcops-product-inception-v0.2.md), called "the inception document" below.

## 1. How to read this ADR

Every statement of allocation carries one of four labels. This ADR was approved by the product owner on 2026-12-29. From that date every statement labelled **[PROPOSED]** is an approved decision; the label is kept to show which statements originated in this ADR rather than in the inception document. Statements labelled **[OPEN]** remain undecided.

| Label | Meaning |
|---|---|
| **[APPROVED]** | Restates a decision the inception document marks as approved. Not changed here. |
| **[BASELINE]** | Restates a baseline direction or recommendation from the inception document. Not yet approved. |
| **[PROPOSED]** | New in this ADR. Fills a gap the inception document leaves open. Approved with this ADR on 2026-12-29. |
| **[OPEN]** | Deliberately not decided here. Listed in section 12 with the ADR that will decide it. |

This ADR decides **who is responsible for what and who may talk to whom**. It does not choose protocols, products, token formats, schemas or deployment details.

## 2. Context

The inception document names the applications and infrastructure (section 7), the event flow (section 8) and four candidate integration ports (section 9). It does not say:

- which path a browser client takes to reach the platform;
- which component issues and validates each kind of token;
- where tenant context is established, and how it travels;
- which component owns each integration port, in particular `ModelProviderPort`;
- where the external AI data policy (PD-004) is enforced;
- where the trust boundaries are.

Identity, data-model, eventing and infrastructure work would each have to assume answers to these questions. This ADR gives one shared set of answers for review.

## 3. Decision drivers

1. Tenant isolation and authorization are foundational (principle 2). Tenant context comes from verified identity and membership, never from a client-supplied value (section 5.2).
2. Operating-mode invariants are enforced by Core domain policy, never by a feature flag alone (sections 4.1, 11).
3. Core is the only authority for business state. AgentOS must not mutate Core-owned state or bypass Core policy (section 9).
4. RAG and AgentOS implementations are replaceable (principle 6). A control that must always hold cannot live inside a replaceable component.
5. PD-004 is enforced on the server, with provider credentials on the server, behind `ModelProviderPort`.
6. Keep Core and BFF as modular monoliths; avoid adding services early (principle 5).

## 4. C4 Level 1: system context

```mermaid
flowchart TB
  customer["Customer<br/>guest or authenticated"]
  agent["Human agent or supervisor<br/>includes follow-up team"]
  tadmin["Tenant administrator<br/>and studio configurator"]
  operator["Platform operator"]

  subgraph tenantside["Tenant-controlled, external"]
    hostsite["Tenant website<br/>embeds the web-chat widget"]
    custidp["Customer identity source<br/>OPEN, ADR-005"]
  end

  pi(["Platform Intelcops"])

  wfidp["Workforce identity provider<br/>OPEN, ADR-005"]
  models["Platform-approved external<br/>model providers, PD-004"]
  channels["Future channel providers<br/>email, WhatsApp, Instagram"]
  obs["Observability backend<br/>OPEN, ADR-012"]

  customer -->|"visits"| hostsite
  hostsite -->|"widget chats over HTTPS and WebSocket"| pi
  agent -->|"handles conversations and follow-up requests"| pi
  tadmin -->|"configures tenant, policy, AI and knowledge"| pi
  operator -->|"approves providers, operates platform"| pi

  pi -->|"verifies workforce identity"| wfidp
  pi -->|"verifies customer identity"| custidp
  pi -->|"minimised prompts, only if tenant enabled"| models
  channels -.->|"future: inbound and outbound messages"| pi
  pi -.->|"traces, metrics, logs, no secrets or raw content"| obs
```

### People

| Person | Uses the platform to | Source |
|---|---|---|
| Customer, anonymous guest | Chat through the widget with a server-issued guest session | [APPROVED] PD-003 |
| Customer, authenticated | Chat with a verified identity; may link an earlier guest conversation | [APPROVED] PD-003 |
| Human agent, supervisor | Handle conversations in Human Only and AI First modes; supervise and transfer | [BASELINE] sections 4.2, 4.3 |
| Follow-up team member | Work asynchronous follow-up requests from AI Agents Only conversations. Never joins the conversation | [APPROVED] PD-001 |
| Tenant administrator | Manage organizations, workspaces, channels, policy; enable or disable external AI | [APPROVED] PD-002, PD-004 |
| Studio configurator | Configure AI agents and knowledge | [BASELINE] section 7 |
| Platform operator | Approve model providers, operate the platform, perform audited cross-tenant administration | [APPROVED] PD-004; section 5.2 |

### External systems

| System | Relationship | Status |
|---|---|---|
| Tenant website | Hosts the widget. Its origin is validated but is not proof of identity | [BASELINE] section 5.3 |
| External model providers | Receive minimised model requests under PD-004 | [APPROVED] PD-004 |
| Workforce identity provider | Authenticates agents, administrators and operators | [OPEN] inception section 18 item 5 |
| Customer identity source | Establishes authenticated-customer identity through a trusted flow | [OPEN] inception section 18 item 5 |
| Future channel providers | Email, WhatsApp, Instagram through a connector framework | Future; out of scope here |
| Observability backend | Receives OpenTelemetry data | [OPEN] inception section 18 item 6 |

Plane, GitHub and developer AI agents are engineering systems. They are not part of the running product and must not share identities, secrets or environments with it (inception section 14.1).

## 5. C4 Level 2: containers

Solid arrows are synchronous calls. Dotted arrows are asynchronous messages.

```mermaid
flowchart TB
  subgraph Z1["Zone 1: untrusted clients, public internet"]
    widget["platform-widget<br/>Lit web components<br/>runs on tenant website"]
    spas["Workforce web apps<br/>platform-agent-web<br/>platform-admin-web<br/>platform-studio"]
  end

  subgraph Z2["Zone 2: edge"]
    traefik["Traefik<br/>TLS and routing"]
  end

  subgraph Z3["Zone 3: application"]
    bff["platform-bff<br/>Go modular monolith<br/>no business state"]
    centrifugo["Centrifugo<br/>realtime delivery"]
    core["platform-core<br/>Java modular monolith<br/>authoritative domain and policy"]
  end

  subgraph Z4["Zone 4: AI runtime, lower trust"]
    agentos["platform-agentos<br/>agent runtime"]
    rag["platform-rag<br/>knowledge and retrieval"]
  end

  subgraph Z5["Zone 5: data, private network"]
    pg[("PostgreSQL<br/>system of record, RLS")]
    nats[("NATS JetStream<br/>durable events")]
    valkey[("Valkey<br/>Centrifugo engine")]
    seaweed[("SeaweedFS<br/>objects")]
  end

  flyway["platform-flyway<br/>migration job<br/>owner credentials"]
  idp["Identity provider<br/>OPEN"]
  models["External model providers"]

  widget -->|"HTTPS"| traefik
  spas -->|"HTTPS"| traefik
  widget -->|"WebSocket"| traefik
  spas -->|"WebSocket"| traefik
  spas -->|"sign-in, OPEN"| idp

  traefik --> bff
  traefik --> centrifugo

  bff -->|"commands and queries<br/>carries end-user credential"| core

  core -->|"runtime role, tenant context per transaction"| pg
  core -.->|"outbox publisher"| nats
  nats -.->|"idempotent consumers"| core
  nats -.->|"ingestion work"| rag

  core -->|"server API publish"| centrifugo
  centrifugo --> valkey

  core -->|"AgentExecutionPort"| agentos
  agentos -->|"ModelProviderPort<br/>ToolExecutionPort<br/>execution events"| core
  agentos -->|"KnowledgePort query"| rag
  core -->|"KnowledgePort ingest and manage"| rag
  rag -->|"ModelProviderPort<br/>embeddings"| core

  core -->|"only egress to providers<br/>PD-004 enforced here"| models
  core -->|"verify tokens"| idp
  core --> seaweed
  rag --> seaweed
  flyway -->|"DDL, separate credentials"| pg
```

OpenTelemetry export from every container is omitted from the diagram for readability.

### Example flow: guest message answered by AI

This shows the synchronous and asynchronous paths together. It is illustrative; the conversation specification will define the real flow.

```mermaid
sequenceDiagram
  participant W as platform-widget
  participant B as platform-bff
  participant C as platform-core
  participant P as PostgreSQL
  participant N as NATS JetStream
  participant A as platform-agentos
  participant R as platform-rag
  participant M as Model provider
  participant X as Centrifugo

  W->>B: send message with guest session credential
  B->>C: forward command and credential, no tenant asserted
  C->>C: verify session, derive tenant context, check mode policy
  C->>P: one transaction: set tenant context, save message and outbox row
  C-->>B: accepted
  B-->>W: accepted
  C-->>N: async: outbox publisher publishes event
  N-->>C: async: AI orchestration consumer receives event
  C->>A: AgentExecutionPort start with scoped execution context
  A->>R: KnowledgePort query within scope
  R-->>A: passages and citations
  A->>C: ModelProviderPort generate
  C->>C: PD-004 checks, minimise and redact, write audit record
  C->>M: request with server-side credential
  M-->>C: streamed output
  C-->>A: streamed output
  A-->>C: execution events and final result
  C->>X: publish transient progress
  X-->>W: transient progress
  C->>P: one transaction: mode policy check, save AI message and outbox row
  C-->>N: async: outbox publisher publishes event
  N-->>C: async: realtime consumer receives event
  C->>X: publish final message
  X-->>W: final message
```

## 6. Component ownership and boundaries

| Container | Owns | Must not |
|---|---|---|
| `platform-widget` | Customer chat UI; holds only its own guest or customer session credential | Choose or assert a tenant; hold secrets; carry policy flags that the server trusts |
| `platform-agent-web`, `platform-admin-web`, `platform-studio` | Workforce UIs | Hold secrets; enforce authorization (they may hide controls, the server decides) |
| Traefik | TLS termination and routing to BFF and Centrifugo only | Route to Core, AgentOS, RAG or any data store |
| `platform-bff` | The only HTTP entry for browsers. Request shaping and aggregation for each frontend, session mediation, rate limits, payload limits, origin pre-checks | Hold business state; decide authorization or operating mode; assert tenant identity to Core; connect to PostgreSQL |
| `platform-core` | All authoritative business state. Identity verification, membership, tenant context, authorization, entitlements, operating-mode policy, conversations, follow-up requests, audit records, transactional outbox, tenant AI policy | Trust a tenant identifier supplied by a client or by the BFF; let a feature flag be the only enforcement of an invariant |
| `platform-agentos` | Agent reasoning and orchestration behind `AgentExecutionPort` | Write Core-owned state; reach model providers directly; hold provider credentials; publish to clients; accept requests from browsers |
| `platform-rag` | Ingestion, indexing, retrieval and citations behind `KnowledgePort`, scoped by tenant and workspace | Reach model providers directly; accept a scope that was not issued by Core; accept requests from browsers |
| PostgreSQL | System of record | Be reachable by anything other than the containers shown connecting to it |
| NATS JetStream | Durable business events and work distribution | Be treated as the source of truth; carry realtime fan-out to browsers |
| Centrifugo with Valkey | Realtime delivery to authorized connected clients | Be treated as the conversation transcript; accept publishes from browsers |
| SeaweedFS | Attachment and knowledge objects | Be reachable from browsers directly in this baseline (see U-9) |
| `platform-flyway` | Schema and data migrations, with owner credentials | Run with runtime credentials; run as a long-lived service |

Allocation statements:

| ID | Statement | Label |
|---|---|---|
| D-1 | Browsers reach the platform only through Traefik, to the BFF (HTTP) and to Centrifugo (WebSocket). Core, AgentOS, RAG and the data stores are not routed at the edge | [PROPOSED] |
| D-2 | The BFF holds no business state and has no PostgreSQL access. Every command and query goes to Core | [PROPOSED] |
| D-3 | Core is the single authority for business state, authorization and operating-mode policy | [APPROVED] sections 4.1, 9, 11 |
| D-4 | Follow-up requests are a Core-owned business object with their own work queue, separate from conversation queues. Working a follow-up request never attaches a human to the conversation and never changes its mode | [APPROVED] PD-001 |
| D-5 | AgentOS and RAG sit in a lower-trust zone because they process untrusted content (customer text, ingested files, model output). They get no credentials for Core's database, for model providers or for Centrifugo | [PROPOSED] |
| D-6 | Every AI output that would reach a customer passes through Core before delivery, so that Core can apply operating-mode policy (for example, no AI customer-facing reply in Human Only mode) | [PROPOSED] |

## 7. Communication

### 7.1 Synchronous

| From | To | Purpose | Label |
|---|---|---|---|
| Browser | Traefik, then BFF | All commands and queries over HTTPS | [PROPOSED] D-1 |
| Browser | Traefik, then Centrifugo | Receive realtime updates over WebSocket. Clients do not publish; commands go through the BFF so that Core validates each one | [PROPOSED] |
| BFF | Core | Commands and queries, carrying the end-user credential | [PROPOSED]; protocol [OPEN] ADR-003 |
| Core | PostgreSQL | Business state with the runtime role | [APPROVED] section 5.2 |
| Core | AgentOS | `AgentExecutionPort`: start, resume, cancel, receive events and result | [BASELINE] section 9; transport [OPEN] ADR-009 |
| AgentOS | Core | `ModelProviderPort`, `ToolExecutionPort`, handoff requests, execution events | [PROPOSED]; see section 10 |
| AgentOS | RAG | `KnowledgePort` query within the scope Core issued | [PROPOSED]; alternative in U-7 |
| Core | RAG | `KnowledgePort` ingest and management | [PROPOSED] |
| RAG | Core | `ModelProviderPort` for embeddings, when an external model is used | [PROPOSED] |
| Core | Model providers | Model requests. The only egress path to providers | [PROPOSED]; placement in Core approved as direction, see U-1 |
| Core | Centrifugo | Publish through the server API | [BASELINE] section 8.1 step 6; publisher location [PROPOSED] |
| Core, RAG | SeaweedFS | Store and read objects | [BASELINE] section 7 |
| Flyway | PostgreSQL | Migrations with owner credentials | [APPROVED] section 5.2 |

### 7.2 Asynchronous

| Publisher | Consumer | Purpose | Label |
|---|---|---|---|
| Core outbox publisher | NATS JetStream | Versioned business events, written to the outbox in the same transaction as the state change | [BASELINE] section 8 |
| NATS JetStream | Core consumers | AI orchestration, follow-up request processing, realtime delivery | [PROPOSED] |
| NATS JetStream | RAG | Ingestion work | [PROPOSED] |
| AgentOS, RAG | NATS JetStream | Only their own status subjects, with publish permissions limited to those subjects. A business-state change always goes back to Core as a command | [PROPOSED] |

Rules:

- The BFF is not a JetStream consumer in this baseline. [PROPOSED]
- Two kinds of realtime payload exist. [PROPOSED]
  - **State-derived updates** (new message, status change): Core commit, outbox, JetStream, Core realtime consumer, Centrifugo.
  - **Transient updates** (AI output in progress, typing): Core publishes to Centrifugo directly. They are not business state. The final message always follows the state-derived path.
- Consumers are idempotent and acknowledge only after durable processing. [BASELINE] section 8.2
- Centrifugo's own broker is never the durable path. [BASELINE] section 8.2

## 8. Identity and token issuance

| Credential | Who presents it | Issued by | Verified by | Label |
|---|---|---|---|---|
| Workforce identity token | Agent, administrator, operator | Identity provider | Core, on every request. The BFF may reject obviously invalid requests early but is not the authority | Issuer [OPEN] ADR-005; verification by Core [PROPOSED] |
| Guest session credential | Widget | Core, when the BFF forwards a session request. Core validates channel, tenant, origin and scope and records the session | Core | [PROPOSED]; format, lifetime and renewal [OPEN] ADR-005 |
| Authenticated-customer credential | Widget | A trusted authentication flow | Core, including the tenant and customer relationship | Flow [OPEN] ADR-005; verification by Core [PROPOSED] |
| Guest-to-customer link | Widget | Not a token. A Core command that requires both a valid guest session and a verified customer identity, is audited, and is never based on email match | Core | [APPROVED] PD-003; allocation to Core [PROPOSED] |
| Realtime connection and subscription permission | Browser | Backend-issued. Core makes the authorization decision about which channels a principal may use | Centrifugo | Decision by Core [PROPOSED]; mechanism [OPEN] ADR-008 |
| Execution context | AgentOS, RAG | Core, per execution: tenant, workspace, conversation, permitted tools and scope, expiry | Core and RAG | [PROPOSED]; format [OPEN] ADR-009 |
| Service identity | Every container | Platform infrastructure | The called service | Least privilege [BASELINE] section 10; mechanism [OPEN] ADR-011 |
| Model provider credential | Core model gateway only | Provider, stored through secrets management | Provider | [APPROVED] PD-004 server-side; platform-held key approved 2026-12-29 (D-10) |
| Database owner credential | Flyway only | Database administration | PostgreSQL | [APPROVED] section 5.2 |

Principles [PROPOSED]:

1. **Core verifies the end user on every request.** The BFF forwards the user's credential. It does not replace it with its own assertion of who the user is. A compromised BFF therefore cannot act as an arbitrary tenant.
2. **One authority for platform-issued tokens.** Core issues guest sessions and execution contexts and decides realtime permissions.
3. **Authentication and authorization stay separate.** A valid credential proves identity. Core then checks membership and permission for the specific action.
4. **No signing key or secret in a browser.**

## 9. Tenant context

### 9.1 Establishment

| Principal | How Core derives tenant context | Label |
|---|---|---|
| Workforce user | From the verified identity and its membership records. A user with several memberships may send a selection of tenant, organization or workspace. Core treats it as a request and checks it against membership | [APPROVED] section 5.2; selection rule [PROPOSED] |
| Guest | From the guest session record, which Core created for one channel. Channel leads to workspace, organization and tenant | [PROPOSED] |
| Authenticated customer | From the verified identity and the tenant and customer relationship | [APPROVED] section 5.3 |
| Background work | From the event envelope of a trusted publisher, set again for each unit of work | [BASELINE] section 10 |
| Platform operator across tenants | Through a separate, explicit, audited privileged path | [APPROVED] section 5.2; design [OPEN] U-14 |

Tenant context is established once, in Core. No other component establishes it. A tenant identifier is a scope, not proof of authorization.

### 9.2 Propagation

| Hop | How tenant context travels | Label |
|---|---|---|
| Browser to BFF to Core | Inside the credential only. No tenant header or body field is trusted | [APPROVED] section 5.2 |
| Core to PostgreSQL | Set for the transaction only, safe with connection pooling; RLS applies | [APPROVED] section 5.2; mechanism [OPEN] ADR-004 |
| Core to JetStream | Tenant identifier in the event envelope, copied from the committed row by the outbox publisher. Publish permissions restrict who may write to each subject | [BASELINE] section 8.2; permissions [PROPOSED] |
| JetStream to consumer | Consumer sets tenant context from the envelope before any data access | [BASELINE] |
| Core to AgentOS and RAG | In the Core-issued execution context. AgentOS and RAG do not accept a tenant from any other source | [PROPOSED] |
| AgentOS to RAG | The same execution context is passed on. RAG checks it and applies tenant and workspace scope | [PROPOSED] |
| Core and RAG to SeaweedFS | Tenant in the object key or metadata. Access only through a backend that has already established tenant context | [BASELINE] section 10; layout [OPEN] |
| Core to Centrifugo | Tenant-scoped channel names. Subscription only with a Core-authorized permission | [PROPOSED]; naming [OPEN] ADR-008 |
| All to telemetry | Tenant as an operational dimension where cardinality allows. No customer content | [BASELINE] section 12 |

## 10. Ownership of the integration ports

"Contract owner" is the party that defines and versions the contract. The contracts are platform-owned in every case [BASELINE section 9]. Where contract definitions are stored is [OPEN] (ADR-003, ADR-009).

| Port | Called by | Implemented by | What stays in Core | Label |
|---|---|---|---|---|
| `AgentExecutionPort` | Core | `platform-agentos` | The decision to start an execution, the mode policy check, and acceptance of every result. A handoff is a request from AgentOS that Core accepts or denies | [PROPOSED] |
| `KnowledgePort` | Core (ingest, manage); AgentOS (query) | `platform-rag` | Authorization of who may ingest or query, and the issued scope | [PROPOSED] |
| `ModelProviderPort` | AgentOS, RAG | A model gateway module inside Core, with one adapter per approved provider | Everything: policy decision, enforcement, credentials, audit | Direction approved by the product owner on 2026-12-29 (U-1, option A) |
| `ToolExecutionPort` | AgentOS | Core | Authorization of each tool call, tenant and user context, audit, idempotency. A tool that changes business state is a Core command | [PROPOSED]; execution location of external tools [OPEN] |

### Why `ModelProviderPort` is proposed inside Core

PD-004 has to hold whichever AgentOS or RAG implementation is in use. Three placements were considered.

| Option | Description | Assessment |
|---|---|---|
| A. Module inside Core (**approved direction**) | AgentOS and RAG call Core. Core checks policy, minimises, calls the provider, audits | Enforcement and credentials sit in the authoritative component. No new deployable, in line with principle 5. Costs: Core is in the path of every model call, including streaming; a slow provider consumes Core resources; one extra network hop. It is behind a port, so it can be moved to its own container later without changing callers |
| B. Separate model gateway container | A new deployable holds credentials and enforces policy, asking Core for the policy decision | Isolates load and failures from Core. Costs: a project that is not in the approved landscape (inception section 7), one more service to secure and operate, and policy split across two components |
| C. Adapter library inside AgentOS and RAG | The Python runtimes call providers directly after asking Core for policy | Simplest and fastest. Rejected as a recommendation: enforcement and provider credentials would live in the components that are meant to be replaceable, in the lower-trust zone, and each replacement would have to re-implement PD-004 |

Option A was approved by the product owner as the direction on 2026-12-29 (U-1). The module design, including bulkheads, timeouts, circuit breakers and the streaming path, still needs its own specification. If assumption A-2 proves false at the agreed scale targets, revisit option B through a superseding ADR.

## 11. PD-004 enforcement

Policy decision and enforcement are both in Core's model gateway module (under option A). AgentOS and RAG are expected to send minimal context, but the platform does not rely on them for any control.

| PD-004 requirement (inception section 3.1) | Enforced by | How |
|---|---|---|
| Only platform-approved providers | Core | Provider registry that only a platform operator can change. Unknown provider is refused. Network egress to providers is allowed from Core only |
| Explicit tenant-level enablement | Core | Tenant policy, off by default. Changed by a tenant administrator through `platform-admin-web`, BFF and a Core command. Checked on every model call |
| Minimum context | Core (control); AgentOS (first line) | AgentOS assembles only what the task needs. Core applies hard limits |
| Avoid personal data; detect, minimise, redact | Core | Redaction step before egress. Technique [OPEN]. Detection is not complete, as PD-004 itself states |
| No credentials, tokens, keys or secrets to providers | Core, and the architecture | AgentOS and RAG hold no provider or tool credentials (tools run behind `ToolExecutionPort`). Core scans for secrets before egress as a second check |
| Sensitive data restricted by default | Core | Refused unless a separately approved policy exists. Data classification [OPEN] inception section 18 item 8 |
| Attachments disabled by default | Core | Attachment content refused unless both the platform assessment and the tenant policy allow it |
| Provider terms, retention, region reviewed | Governance process; Core registry | A registry entry requires a reference to the documented review |
| Audit provider, model and policy version | Core | Immutable audit record per call, separate from telemetry |
| No raw sensitive prompts in logs or telemetry | Every container | Instrumentation rule. Verified by review and tests |
| Server-side enforcement, not widget flags | Core | The widget and BFF send no policy flags. Core reads tenant policy itself |
| Provider credentials server-side | Core | Held only by the model gateway module through secrets management [OPEN ADR-011] |
| Behind `ModelProviderPort` | Architecture | D-5 and the egress rule make the port the only route |

Embeddings requested by RAG from an external model are model calls and follow the same path.

### 11.1 Default provider, credentials, and tenants without enablement

Decided by the product owner on 2026-12-29. PD-004 is unchanged.

| ID | Decision | Notes |
|---|---|---|
| D-7 | Until a tenant administrator explicitly enables external AI, the tenant can use Human Only mode only. AI Agents Only and AI First with Human Handoff are unavailable | Keeps the PD-004 opt-in. Enforced by Core domain policy, not by a feature flag: Core refuses to configure a workspace or channel with an AI mode, and refuses to create a conversation in one, while enablement is off |
| D-8 | Enablement is one explicit, audited consent step by the tenant administrator, offered when an AI mode is first chosen | Consent wording and the audit record belong in the tenant governance specification |
| D-9 | Claude (Anthropic) is the platform default model provider | It counts as platform-approved only after the documented review PD-004 requires: retention, training use, processing region, data-processing and subprocessor terms, and the exact service, model and configuration. **That review has not been done** |
| D-10 | The platform holds the provider credential. Tenants do not supply their own key in this baseline | One server-side API key, held only by Core's model gateway module through secrets management (ADR-011). Never sent to AgentOS, RAG, the BFF or a browser |

Consequences of D-10:

- The platform pays for all model usage, so per-tenant usage metering and quotas are needed from the first slice. `ModelProviderPort` already requires usage, cost and quota handling (inception section 9).
- All tenants share one provider account and its rate limits. One tenant's load can affect others unless Core applies per-tenant limits.
- Key rotation and leak response are platform operations and need a procedure.

## 12. Security and trust boundaries

| ID | Boundary | Main threats | Controls in this architecture |
|---|---|---|---|
| TB-1 | Public internet to edge | Forged tenant, stolen or fixed session, abuse, oversized payloads, hostile origin | TLS at Traefik; rate and payload limits at BFF; Core validates session, channel and origin; no tenant accepted from client |
| TB-2 | Edge to application | Direct access to internal services | Only BFF and Centrifugo are routed |
| TB-3 | BFF to Core | Compromised BFF impersonating users or tenants | Core verifies the end-user credential itself; BFF has no database access; service identity required |
| TB-4 | Core to AI runtime | Prompt injection, hostile ingested files, model output driving actions | Lower-trust zone; no database, provider or Centrifugo credentials; scoped, expiring execution context; every tool call and result authorized by Core |
| TB-5 | Platform to model providers | Data leaving the platform | Single egress in Core; PD-004 controls in section 11 |
| TB-6 | Application to data stores | Lateral movement, cross-tenant read | Private network; separate least-privilege credentials per service; RLS as defence in depth |
| TB-7 | Runtime to migration credentials | Runtime performing DDL or bypassing RLS | Owner credentials only in the Flyway job; runtime role is not owner, superuser or `BYPASSRLS` |
| TB-8 | Tenant to tenant (logical, everywhere) | Cross-tenant access through any hop | Tenant context established once in Core and propagated as in section 9; cross-tenant tests at each hop |
| TB-9 | Product runtime to developer AI agents | Shared identities or secrets | Fully separate identities, secrets, tools and environments (inception section 14.1) |

The inception document requires a threat model (section 10). This table is its starting point, not a substitute.

## 13. Assumptions

| ID | Assumption | If false |
|---|---|---|
| A-1 | One BFF deployable serves both the widget and the workforce apps, as separate modules | U-2 applies; D-1 still holds with two deployables |
| A-2 | Core can proxy streamed model output with acceptable latency and resource use at first-slice scale. Scale targets are not yet defined (inception section 18 item 2) | Choose option B for `ModelProviderPort` |
| A-3 | The outbox publisher and the JetStream consumers named in section 7.2 are Core modules | They become a separate worker process built from the Core codebase; ownership does not change (U-13) |
| A-4 | Local Docker Compose can approximate the zones with separate networks. It cannot enforce everything a production platform can | Zone 4 and egress controls need verification in the infrastructure ADRs |
| A-5 | The identity provider, whichever is chosen, issues credentials that Core can verify without calling the BFF | Section 8 principle 1 needs redesign |
| A-6 | The technologies in inception section 7 remain the direction. Their licences and edition boundaries have not been verified in this ADR | Each is checked against PD-005 in the ADR that adopts it |

## 14. Alternatives considered

| Topic | Alternative | Why not proposed |
|---|---|---|
| Client entry | Widget calls a public Core API directly | Exposes the authoritative service to anonymous internet traffic and bypasses the frontend-facing role the inception document gives the BFF |
| Identity between BFF and Core | BFF verifies the user and passes identity in internal headers | Makes the BFF a trusted identity asserter; a BFF compromise becomes a tenant-isolation breach |
| Guest sessions | BFF issues guest sessions | Splits token authority and puts tenant and channel validation outside the authoritative component |
| Realtime publishing | BFF consumes JetStream and publishes to Centrifugo | Reasonable, and keeps frontend-specific shaping in the BFF. Not proposed for the first slice because it gives the BFF event consumers and channel-authorization knowledge. Left open in U-6 |
| AI output delivery | AgentOS streams to Centrifugo directly | Bypasses Core's operating-mode check on customer-facing AI output (D-6) |
| Model access | Options B and C in section 10 | See section 10 |
| Knowledge queries | AgentOS reaches RAG only through Core | Stronger control, extra hop on every retrieval. Left open in U-7 |

## 15. Unresolved decisions

| ID | Question | Decided in | Inception reference |
|---|---|---|---|
| U-1 | Placement of `ModelProviderPort`: **Resolved 2026-12-29:** Core module (option A) approved as the direction by the product owner | This ADR | Section 9 |
| U-2 | One BFF deployable for customer and workforce traffic, or two | ADR-003 | Section 7 |
| U-3 | BFF to Core protocol, contract format, and how the end-user credential is carried | ADR-003 | — |
| U-4 | Workforce identity provider and protocol; authenticated-customer flow | ADR-005 | Section 18 item 5 |
| U-5 | Guest session format, lifetime, renewal; origin validation method | ADR-005 | Section 5.3 |
| U-6 | Centrifugo permission mechanism, channel naming, and which component publishes | ADR-008 | Section 8 |
| U-7 | Port transports; AgentOS to RAG directly or through Core; execution-context format | ADR-009 | Section 9 |
| U-8 | RAG storage (vector index, own database or schema) and its tenant isolation | ADR-009 or a RAG ADR | — |
| U-9 | Object access path: through a backend, or time-limited direct links | Infrastructure ADR | Section 7 |
| U-10 | Service-to-service authentication and secrets management | ADR-011 | Section 18 item 6 |
| U-11 | Behaviour of AI modes for a tenant that has not enabled external AI. **Resolved 2026-12-29:** AI modes are unavailable until the tenant enables external AI; then the platform's Claude credential is used. See section 11.1 | This ADR | PD-004 |
| U-17 | What happens to active AI conversations, and to workspaces configured with an AI mode, when a tenant later disables external AI | ADR-006 | Section 18 item 7 |
| U-18 | Whether tenants may later supply their own provider key or choose another approved provider | **Product owner** | PD-004 |
| U-12 | Which application the follow-up team uses, and how the customer is contacted (a messaging provider would be a new external system) | Follow-up request specification | Section 18 item 9 |
| U-13 | Outbox publisher and consumers in the Core process or in a separate worker process | ADR-007 | Section 8 |
| U-14 | Design of privileged cross-tenant administration | ADR-004 and tenant governance specification | Section 5.2 |
| U-15 | Any Valkey use beyond the Centrifugo engine | ADR-008 | Section 7 |
| U-16 | Observability backend | ADR-012 | Section 18 item 6 |

Planned ADRs referenced above: ADR-003 BFF and Core protocol; ADR-004 tenant isolation; ADR-005 identity and tokens; ADR-006 operating-mode enforcement; ADR-007 outbox and JetStream; ADR-008 realtime; ADR-009 AgentOS and RAG ports; ADR-010 Flyway; ADR-011 secrets; ADR-012 observability; ADR-013 feature flags; ADR-014 licence and SBOM tooling; ADR-015 branching and release. These numbers are a proposal and none of these ADRs exists yet.

## 16. Consequences

Easier:

- One place (Core) to test tenant isolation, authorization, operating-mode invariants and PD-004.
- AgentOS and RAG can be replaced without re-implementing any security control.
- Later ADRs start from a shared topology.

Harder:

- Core is in the path of every command, every model call and every customer-facing AI output. Its availability and performance bound the whole platform. It needs bulkheads, timeouts and circuit breakers around model calls from the start.
- Streamed AI output crosses Core twice (provider to Core to AgentOS, then AgentOS events to Core to Centrifugo). The latency cost is unmeasured.
- The BFF adds a hop and must stay free of business logic, which needs discipline in review.
- The execution context becomes a security-critical credential. A design error there weakens zone 4.

## 17. Licence check

None introduced. Every technology named here comes from inception section 7. Licences and edition boundaries were not verified in this ADR (assumption A-6).

## 18. Verification

When implementation begins, the following show that the architecture is being followed:

- Network test: Core, AgentOS, RAG and data stores are unreachable from the edge; zone 4 has no route to model providers or to Core's database.
- Negative tests: a request with a forged tenant value is refused; a request from the BFF without a valid end-user credential is refused.
- Mode-invariant tests at Core: no human attachment in AI Agents Only; no AI customer-facing message in Human Only, whatever the flag state.
- PD-004 tests: model call refused when tenant enablement is off, when the provider is not approved, and when attachment content is present by default; an audit record exists for every permitted call.
- Cross-tenant tests at every hop in section 9.2.
- Nx project graph, once projects exist: no dependency from AgentOS or RAG on Core internals, only on published contracts.
