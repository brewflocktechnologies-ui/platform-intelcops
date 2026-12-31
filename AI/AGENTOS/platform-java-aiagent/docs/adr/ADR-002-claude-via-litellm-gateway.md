# ADR-002: Claude through a LiteLLM gateway

Status: Accepted (local build, not reviewed by a human)

## Context
The requirement says Claude must be reached exclusively through LiteLLM, with configurable models
and providers. The provider key must not reach the Java services or the browser. An offline
route is also needed so tests and demos run without a provider key.

## Decision
- The application asks for one alias, `txn-agent` (`agent.llm.model`, env `LLM_MODEL_ALIAS`).
- It talks to LiteLLM with Spring AI's OpenAI-compatible `ChatModel`. `LlmGateway` is the only class
  that calls a model.
- LiteLLM maps the alias to `anthropic/<ANTHROPIC_MODEL_ID>` in `infra/litellm/config.yaml`.
  The upstream name is composed in `compose.yaml` as `TXN_AGENT_UPSTREAM_MODEL`.
- `ANTHROPIC_API_KEY` is passed to the `litellm` container only. Compose blanks it in the Java
  containers. The app authenticates to the gateway with `LITELLM_MASTER_KEY`.
- `LITELLM_CONFIG=config.mock.yaml` points the same alias at the `mock-llm` container
  (Compose profile `testing`). No provider key is used on that route.
- LiteLLM runs without a database. `turn_off_message_logging: true` keeps prompts out of gateway logs.
- Token usage comes back from the gateway. Cost is computed in the app from
  `LLM_INPUT_COST_PER_MTOK` and `LLM_OUTPUT_COST_PER_MTOK`; `.env.example` sets 2 and 10.

## Consequences
- Changing the model or provider is a config change. No Java change.
- The offline route exercises gateway auth, alias routing and the tool-call wire format.
- The Anthropic route was verified on 2027-01-01 with `claude-sonnet-5-6`: `verify-local.ps1` passed
  and the golden suite went 19/23, then 23/23 after one schema and one scorer change. One run only.
- LiteLLM returns the alias as the model name, so investigations record `txn-agent`, not the upstream id.
- The master key is used as the application key. There are no virtual keys, per-key budgets or
  spend logs, because the gateway has no database.
- The fallback entry in `config.yaml` is a commented example. No fallback is configured.
- With prices set, the cost budgets work and each call is recorded (ADR-009). A price of 0 disables them.

## Alternatives
- Anthropic SDK or Spring AI Anthropic starter in the app: simpler, breaks the gateway requirement
  and puts the provider key in the Java process.
- A stub `ChatModel` bean for tests: faster, but skips the HTTP path and LiteLLM entirely.
