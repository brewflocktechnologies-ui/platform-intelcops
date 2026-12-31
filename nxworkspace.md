# Nx Workspace Baseline — Platform Intelcops

**Repository:** `platform-intelcops`  
**Current integration branch:** `dev`  
**Baseline date:** 2026-12-29  
**Purpose:** One-time orientation document for developers and AI coding agents working in this workspace.

> This document records the workspace as it exists today and the engineering approach intended for future work. It is not a specification for a particular application or infrastructure project.

## 1. Workspace purpose

`platform-intelcops` is a single Git repository and an Nx integrated workspace for a polyglot platform. Nx provides project discovery, dependency visibility, task orchestration, affected-project analysis, and generators. It does **not** replace each project's native build, test, packaging, versioning, release, or deployment tools.

All projects in this workspace share one Git repository, branch structure, commit history, and pull-request process. Projects must retain independent build and release lifecycles where applicable. Do not create nested Git repositories for individual projects.

## 2. Current toolchain baseline

| Component | Current verified version / setting |
|---|---|
| Nx | `24.2.1` |
| Node.js | `24.18.0` |
| pnpm | `12.29.0` |
| TypeScript | `6.0.3` |
| Claude Code | `2.1.351` |
| Nx default base branch | `dev` |
| Nx Cloud | Not configured at this stage |

Nx's official Claude Code integration is configured through the repository's `.claude/settings.json`. The `nx` plugin is enabled. Do not install or configure other AI agents unless the team explicitly decides to support them.

`SKILLS/platform-skills` is reserved for a future centralized platform skills plugin. It is intentionally deferred and is not part of the current setup.

## 3. Repository directory taxonomy

Use the existing directory names and locations. Do not rename or replace them with the conventional Nx `apps/` and `libs/` layout.

| Location | Intended responsibility |
|---|---|
| `UIUX/` | User experience and user-interface design work |
| `FE/APPS/` | Frontend applications |
| `FE/LIBS/` | Reusable frontend libraries |
| `BE/BFFS/` | Backend-for-frontend applications |
| `BE/SERVICES/` | Backend services |
| `AI/RAG/` | Retrieval-augmented generation components |
| `AI/AGENTOS/` | Agent operating systems, runtimes, and orchestration components |
| `DATA/DB/` | Database-related projects and assets |
| `INFRA/` | Infrastructure and deployment projects |
| `LOCAL/` | Local development environments and tooling |
| `SKILLS/` | Reserved for shared AI skills; integration deferred |
| `QA/` | Test engineering and automation |
| `QUALITY/` | Quality engineering, standards, and gates |
| `DOCS/` | Architecture, specifications, ADRs, and engineering documentation |
| `tools/generators/` | Workspace-owned Nx generators |
| `tools/scripts/` | Reusable repository automation scripts |

A project belongs in the most specific applicable location. Not every directory is necessarily an Nx project. Register actual projects with Nx; do not create placeholder project registrations for category folders.

## 4. Project naming and Nx conventions

- New platform projects use the `platform-` prefix and lowercase kebab-case, for example `platform-core`.
- Nx project names must be unique across the workspace.
- Put each project's `project.json` and native build configuration inside that project's directory.
- Use Nx tags to express architectural metadata such as domain, area, language, lifecycle, and project type.
- Model real project dependencies in the Nx project graph. Do not invent dependencies merely to connect directories.
- Keep shared libraries deliberate and small. Do not introduce shared code until there is a real reuse or dependency requirement.

## 5. Custom Nx generator

The workspace-owned Nx plugin is located at `tools/generators/` and registered as `platform-generators`. It exposes the `platform-project` generator:

```powershell
pnpm exec nx g @platform-intelcops/platform-generators:platform-project <project-name> `
  --domain=<DOMAIN> `
  [--subdomain=<SUBDOMAIN>] `
  --language=<LANGUAGE> `
  --projectType=<application|library> `
  --lifecycle=<deployable|publishable|internal> `
  [--description="Project description"] `
  --dry-run
```

The generator validates the `platform-*` naming convention, supported domain/subdomain combinations, language, project type, lifecycle, duplicate Nx project names, and non-empty target directories. It creates the Nx `project.json` registration and a project `README.md`.

**Current limitation:** The generator does not create runnable Java, Go, Python, frontend, database, or infrastructure implementations. It does not assume native build files, Docker configuration, CI/CD workflows, versioning, or deployment. Add technology-specific templates only after their conventions and requirements have been agreed.

### Current generator validation

The following checks have passed without relying on the Nx task cache:

```powershell
pnpm exec nx test platform-generators --skip-nx-cache
pnpm exec nx build platform-generators --skip-nx-cache
```

The generator has nine passing unit tests. Its TypeScript build passes. A dry-run for `BE/SERVICES/platform-core` showed the expected `project.json` and `README.md` creation, and `Test-Path .\BE\SERVICES\platform-core` returned `False`; no application was created.

### Windows / Node TypeScript loader note

On the current Windows and Node.js setup, Nx initially displayed a Node warning when loading the generator's TypeScript ESM source from the plugin package. The following process-scoped setting made the dry-run use Nx's `ts-node/esm` loader and complete without that warning:

```powershell
$env:NX_PREFER_NODE_STRIP_TYPES = "false"
```

This is an observed workaround for the current environment, not a permanent machine-wide setting or a reason to change the plugin's `type` or TypeScript module settings without further validation. The loader's informational message is expected when this workaround is used.

## 6. Build, test, and release independence

- Preserve each project's native toolchain. Examples include Gradle for Java, Go modules and Go tooling for Go, pnpm for JavaScript/TypeScript projects, and the selected Python tooling for Python projects.
- Nx may orchestrate native commands through project targets; it must not force all projects into one build system.
- Each deployable project owns its build, test, packaging, versioning, release conditions, image (where applicable), environment configuration, and deployment workflow.
- A change to one project should not automatically release unrelated projects.
- Shared contracts or libraries create explicit dependencies; affected-project validation should follow those real dependencies.
- GitHub Actions workflow files belong under `.github/workflows/`. Project-specific scripts and deployment configuration may live in the relevant project directory.

## 7. Intended engineering approach: AI-first, SDD, and AI-DLC

The workspace is intended to use an **AI-first, agentic engineering approach** with **Specification-Driven Development (SDD)** and an **AI-Driven Development Lifecycle (AI-DLC)**. These are complementary:

- **SDD defines what to build:** requirements, scope, constraints, interfaces, acceptance criteria, and non-functional requirements are written and reviewed before implementation.
- **AI-DLC defines how work proceeds:** AI agents assist across discovery, specification, design, planning, implementation, verification, and operational learning, with explicit human decision and approval gates.
- **Agentic execution delegates bounded work:** specialized agents may research, inspect, implement, test, and review within an agreed scope. The coordinating agent keeps decisions and deliverables coherent.

### Expected workflow for each significant change

1. **Discover:** Inspect the relevant repository state, existing conventions, dependencies, and constraints. Do not assume functionality or architecture that is not evidenced.
2. **Specify:** Write or update a specification with goals, non-goals, requirements, constraints, edge cases, and measurable acceptance criteria.
3. **Design:** Evaluate options, document material decisions as ADRs, and identify security, data, integration, and operational impacts.
4. **Plan:** Break the approved design into small, verifiable tasks. Identify dependencies, responsible agents, and human approval points.
5. **Implement:** Use AI agents for bounded implementation tasks. Keep changes scoped, reviewable, and aligned with the approved specification and design.
6. **Verify:** Run relevant tests, static checks, builds, security checks, and integration tests. Report exact commands and results; never claim a check passed unless it ran successfully.
7. **Review and release:** Human reviewers approve material architecture, security, data-model, migration, and release decisions. Release only the affected project according to its own lifecycle.
8. **Learn:** Record operational feedback, defects, and approved changes in specifications, ADRs, and engineering documentation.

### Human approval and safety boundaries

AI-first does not mean unsupervised production changes. Obtain explicit human approval before destructive operations, production deployment, credential or permission changes, irreversible data changes, and database migration or rollback actions. Agents must not silently change approved requirements, architecture decisions, security controls, or release policies.

## 8. Current scope and next foundations

No business application has been created yet. The `platform-core` generator example was a dry-run only.

**Update 2027-01-01:** the first registered project is `platform-java-aiagent` at `AI/AGENTOS/platform-java-aiagent` (Plane INTELCOPS-21), a local demonstration build of a Java transaction-investigation agent. It was scaffolded with the `platform-project` generator and keeps its native Maven build; Nx targets wrap Maven, Docker Compose and the project's PowerShell scripts. See its `README.md` and `localrun.md`.

The intended order for upcoming foundation work is:

1. **Infrastructure:** gather requirements and design local development, container, environment, deployment, and operational foundations.
2. **Database:** define PostgreSQL responsibilities, database and schema organization, ownership, access, and local/test environments.
3. **Flyway:** define migration ownership, naming, repeatability, validation, testing, forward-fix, recovery, and release procedures.
4. **First project:** scaffold and implement the first repository only after its requirements, specification, architecture, and acceptance criteria are agreed.

Do not create `platform-core` or any other application just because it appeared in a generator example. Wait for the actual project requirements.

## 9. Instructions for AI coding agents

Before making workspace-wide changes:

1. Read this `nxworkspace.md` file and the relevant project documentation.
2. Inspect the current Git status and preserve existing user changes.
3. Use the installed Nx version and existing package manager; do not upgrade tooling without a stated reason.
4. Preserve the custom directory taxonomy and independent project lifecycles.
5. Follow SDD and the AI-DLC workflow for significant work.
6. Prefer repository evidence and official documentation over assumptions.
7. Keep changes small, run relevant verification, and report limitations honestly.
8. Do not create application, infrastructure, or database projects until their requirements are supplied and agreed.

This file is a one-time workspace orientation baseline. Update it only when workspace-wide structure, tooling, or engineering principles materially change. Project-specific requirements belong in their own specifications and documentation.
