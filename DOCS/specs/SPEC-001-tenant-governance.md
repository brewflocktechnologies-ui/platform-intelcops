# SPEC-001: Tenant governance

| Field | Value |
|---|---|
| Status | Draft (started to record decided inputs; most sections not yet written) |
| Date | 2026-12-29 |
| Author | Engineering orchestrator (Claude Code) |
| Approver | Pending: product owner |
| Serves | PD-002, PD-004; inception document v0.2 sections 5.1, 5.2, 11; Epic 1 (Platform Foundation and Tenant Governance) |
| Plane item | None yet |
| Depends on | [ADR-002](../architecture/adr/ADR-002-system-context-and-container-architecture.md) (Proposed); planned ADR-004 (tenant isolation), ADR-005 (identity), ADR-010 (Flyway) |
| Affected Nx projects | None exist yet. Future: `platform-core`, `platform-flyway`, `platform-admin-web` |

This specification follows [`spec-template.md`](../templates/spec-template.md). Sections of the template that are not listed below have not been started.

## Problem and outcome

The inception document approves the hierarchy Tenant → Organization → Workspace → Channel but leaves the meaning and permissions of each level to this specification (section 5.1). Until they are defined, no tenant-scoped feature can be specified.

Outcome: each level has a defined purpose, ownership, permissions and policy role, and a tenant can be provisioned, configured and governed in a testable way.

## Scope (planned)

- Meaning, ownership and permissions of Tenant, Organization, Workspace and Channel.
- Tenant provisioning and lifecycle.
- Membership and roles for workforce users.
- Tenant policy, including external AI enablement.
- Entitlements at tenant level.
- Seeded tenants for non-production environments.
- Privileged cross-tenant administration (ADR-002 item U-14).

## Non-goals

- Customer (guest and authenticated) identity: covered by a customer identity specification and ADR-005.
- Operating-mode precedence between tenant, workspace and channel: covered by the operating-modes specification and ADR-006.
- Billing.

## Requirements recorded so far

These come from product-owner decisions on 2026-12-29. They are inputs to this specification and are not complete.

### External AI enablement (from ADR-002 section 11.1)

| ID | Requirement |
|---|---|
| FR-1 | External AI is off for a new tenant. |
| FR-2 | While external AI is off, the tenant can use Human Only mode only. Core refuses to configure a workspace or channel with an AI mode and refuses to create a conversation in one. This is domain policy, not a feature flag. |
| FR-3 | A tenant administrator enables external AI through one explicit consent step, offered when an AI mode is first chosen. |
| FR-4 | Enablement and disablement are written to the audit record with the administrator, time and policy version. |

### Seeded tenants for non-production environments

| ID | Requirement |
|---|---|
| FR-5 | Local, test and demo environments are seeded with a default tenant, identifier `platform-intelcops-tenant`, for testing. |
| FR-6 | The default tenant has every entitlement granted and external AI enabled. The seed creates the same enablement audit record that FR-4 requires for any tenant. |
| FR-7 | The default tenant is an ordinary tenant. No code path treats its identifier specially. It is subject to the same Row-Level Security, authorization, entitlement checks and operating-mode policy as every other tenant. |
| FR-8 | The default tenant has no cross-tenant access. |
| FR-9 | A second seeded tenant exists with restricted entitlements and external AI off, so that cross-tenant isolation and FR-2 can be tested. Its identifier is to be decided. |
| FR-10 | Seeded tenants and their credentials are never created in production. Seed data lives in an environment-specific migration location that production does not run. |
| FR-11 | Seeded tenants hold synthetic data only. |
| FR-12 | The default tenant has a model-usage quota, because it uses the platform's real provider credential. |
| FR-13 | Automated tests in CI use a stubbed model provider, not the real one. |

## Acceptance criteria recorded so far

| ID | Covers | Given / When / Then |
|---|---|---|
| AC-1 | FR-2 | Given a tenant with external AI off, when an administrator sets a workspace to an AI mode, then Core refuses, whatever the feature-flag state. |
| AC-2 | FR-7, FR-8 | Given a session in the default tenant, when it reads, writes or joins data of the second tenant, then every attempt fails. |
| AC-3 | FR-7 | Given the Core source, when searched for the default tenant identifier, then it appears only in seed data and tests. |
| AC-4 | FR-10 | Given a production migration run, when it completes, then no seeded tenant exists. |

## Risks and open questions

| ID | Risk or question | Owner | Needed before |
|---|---|---|---|
| Q-1 | Identifier and exact entitlements of the second seeded tenant | Product owner | Approval |
| Q-2 | Is the single-VPS demo "non-production" for FR-10? It is internet-facing, so default credentials there are a risk | Product owner | Approval |
| Q-3 | Size of the default tenant's model-usage quota | Product owner | Approval |
| Q-4 | What Organization and Workspace each own: users, roles, policy, billing | Product owner | Approval |
| Q-5 | Effect of disabling external AI on active AI conversations (ADR-002 item U-17) | ADR-006 | Approval |
| Q-6 | Consent wording for FR-3 | Product owner | Approval |
