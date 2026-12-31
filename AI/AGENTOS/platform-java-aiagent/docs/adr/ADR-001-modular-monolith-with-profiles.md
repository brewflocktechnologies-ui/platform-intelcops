# ADR-001: Modular monolith with role profiles

Status: Accepted (local build, not reviewed by a human)

## Context
The platform needs an HTTP API with a dashboard, Temporal workers, and an offline mock model.
These scale and fail differently. The code base is small: about 40 Java source files under one package root.
Separate services would triple the build and deployment surface for a laptop demo.

## Decision
Build one Maven module and one container image (`txn-agent:0.1.0`). Select the role with
`SPRING_PROFILES_ACTIVE`:

- `api`: the REST controllers behind the dashboard. They carry `@Profile("api")`.
  The MCP endpoint and static files are not profile-gated; only `agent-api` publishes a port.
- `worker`: Temporal workers for four task queues (`TemporalConfig.Workers`, `@Profile("worker")`).
- `mock-llm`: the scripted OpenAI-compatible endpoint (`MockLlmController`).

The default outside Compose is `api,worker` (`application.yml`). Compose runs `agent-api`,
`agent-worker` and, in profile `testing`, `mock-llm` as separate containers from the same image.

Packages are the module boundary: `domain`, `persistence`, `tools`, `guardrails`, `memory`,
`agent`, `delegation`, `playbook`, `workflows`, `evaluation`, `proactive`, `mcp`, `mock`, `api`, `excel`, `config`.
ArchUnit enforces the rules that matter (`UnitTests.architectureBoundariesHold`):
`domain` depends on no Spring, Temporal, persistence, tools or agent code; `agent`, `delegation` and
`mock` never touch JDBC or the data adapter; workflow implementations use no Spring, JDBC or Spring AI.

## Consequences
- One build, one image, one version to release. API and workers scale independently.
- Every container loads the full classpath and needs the database, even `mock-llm`.
- The worker also starts the embedded web server; it is used for health and metrics only.
- A boundary violation is a failing unit test, not a compile error.

## Alternatives
- Multi-module Maven build: compile-time boundaries, more build files. Not needed at this size.
- One service per role: independent releases, three pipelines and shared-contract versioning.
- Single process with all roles: works (`api,worker` default) but API and workers cannot scale apart.
