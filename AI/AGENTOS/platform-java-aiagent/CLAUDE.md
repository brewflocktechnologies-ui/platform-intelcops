# Working in this project

- Run and verify: see `localrun.md`. After any change: `.\mvnw.cmd -B test "-Dtest=UnitTests,Workbook*Test"`,
  `.\mvnw.cmd -B test "-Dtest=EndToEndIT"`, then `.\scripts\verify-local.ps1` against the running stack.
- The app calls only the LiteLLM alias `txn-agent`. Never call a provider SDK directly; `LlmGateway` is the only class that talks to a model.
- Tools are read-only (risk R0/R1). Never add a tool that mutates financial state.
- Every tool call goes through `ToolRegistry` (authorization, validation, audit) and runs as a Temporal activity.
- Workflow code must stay deterministic: no clocks, randomness or I/O outside activities.
- Money is `BigDecimal`/exact text end to end; the model must not do arithmetic on amounts.
- Secrets live only in `.env` (git-ignored). Never print or commit them. Never delete Docker volumes automatically.
- Do not claim something works unless it was run; record gaps in `docs/production-readiness/gap-register.md`.
- This is Nx project `platform-java-aiagent` inside the `platform-intelcops` repo; follow the root `CLAUDE.md` and `nxworkspace.md` too. Not a separate git repo.
- Every model call must go through `InvestigationActivitiesImpl.llmStep` so it is counted in `llm_spend` and checked against the budget.
- Requirement source: Plane INTELCOPS-21 (summary in `initprompt.md`).
