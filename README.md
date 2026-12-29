# Platform Intelcops

Platform Intelcops is an AI-first, cloud-native, open-source omnichannel customer operations and support platform. Organizations can serve customers through AI agents, human teams, or a governed combination of both.

**Status:** inception. No business application exists yet. The repository currently holds the Nx workspace, a project scaffolding generator, and product and architecture documentation.

## Start here

| Document | Purpose |
|---|---|
| [`CLAUDE.md`](CLAUDE.md) | Entry point and rules for AI coding agents |
| [`nxworkspace.md`](nxworkspace.md) | Workspace structure, folder taxonomy, conventions and commands |
| [`DOCS/product/`](DOCS/product/) | Product inception baseline and approved product decisions |
| [`DOCS/README.md`](DOCS/README.md) | Documentation layout, ADR and specification conventions, indexes |

## Prerequisites

Versions are recorded in [`nxworkspace.md`](nxworkspace.md) section 2: Node.js, pnpm (pinned through `packageManager` in `package.json`) and Nx.

## Common commands

```powershell
pnpm install
pnpm exec nx show projects
pnpm exec nx test platform-generators
pnpm exec nx build platform-generators
```

New projects are created only with the workspace generator, and only after their requirements and specification are approved. See [`nxworkspace.md`](nxworkspace.md) section 5.

## Repository layout

The workspace uses a custom domain folder taxonomy (`FE/`, `BE/`, `AI/`, `DATA/`, `INFRA/`, and others) instead of the conventional Nx `apps/` and `libs/` folders. The taxonomy is described in [`nxworkspace.md`](nxworkspace.md) section 3 and must not be renamed or restructured without an approved architecture decision.

## How work is done

Work follows specification-driven development with human approval gates: discover, specify, design (ADRs), plan, implement, verify, review. Material product and architecture decisions are approved by a human before implementation. See [`nxworkspace.md`](nxworkspace.md) section 7.

## Licence

Source code is licensed under the [Apache License 2.0](LICENSE). Third-party dependencies must use a licence from the approved permissive set defined in the product inception document, section 3.2.
