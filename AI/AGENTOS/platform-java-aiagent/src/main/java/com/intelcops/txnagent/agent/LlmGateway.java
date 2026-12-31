package com.intelcops.txnagent.agent;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.tools.ToolRegistry;
import com.intelcops.txnagent.workflows.Dto.LlmStep;
import com.intelcops.txnagent.workflows.Dto.Msg;
import com.intelcops.txnagent.workflows.Dto.ToolCall;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The only class that talks to a model. It calls the application-facing alias on the LiteLLM gateway through
 * Spring AI's OpenAI-compatible ChatModel; which provider and model sit behind the alias is LiteLLM configuration.
 * One call = one model turn: tool calls are returned to the workflow, never executed by the framework, so every
 * tool execution is a separately authorized, audited, durable activity.
 */
@Component
public class LlmGateway {
    public static final String REPORT_TOOL = "report_submit";
    static final String REPORT_SCHEMA = """
            {"type":"object","properties":{
              "summary":{"type":"string","description":"Direct answer to the user's question in 2-5 sentences. Quote amounts exactly as tool output shows them; never add, subtract or total amounts yourself"},
              "confirmedFacts":{"type":"array","items":{"type":"string"},"description":"Facts taken verbatim from tool output, each citing transaction or event ids"},
              "hypotheses":{"type":"array","items":{"type":"string"},"description":"Probable causes that the evidence suggests but does not prove"},
              "unknowns":{"type":"array","items":{"type":"string"},"description":"What could not be established and why"},
              "recommendations":{"type":"array","items":{"type":"string"},"description":"Read-only next steps for an operator. Never a financial action"},
              "evidenceRefs":{"type":"array","items":{"type":"string"},"description":"Every event id (EVT-...) from tool output that backs a finding, plus knowledge sources relied on. Empty only when the answer is purely aggregate or no events exist"},
              "transactionRefs":{"type":"array","items":{"type":"string"},"description":"Transaction ids (TXN-...) the report is about"}},
             "required":["summary","confirmedFacts","unknowns","evidenceRefs","transactionRefs"]}""";

    private final ChatModel chatModel;
    private final ToolRegistry registry;
    private final AppProperties props;

    public LlmGateway(ChatModel chatModel, ToolRegistry registry, AppProperties props) {
        this.chatModel = chatModel;
        this.registry = registry;
        this.props = props;
    }

    public LlmStep step(List<Msg> conversation, List<String> toolIds, boolean reportOnly) {
        List<ToolCallback> tools = new ArrayList<>();
        if (!reportOnly)
            registry.catalogue().stream().filter(d -> toolIds.contains(d.spec().id()))
                    .forEach(d -> tools.add(definitionOnly(d.spec().wireName(), d.spec().description(), d.inputSchema())));
        tools.add(definitionOnly(REPORT_TOOL, "Submit the final investigation report. Call this exactly once, when the investigation is complete.", REPORT_SCHEMA));

        ChatResponse response = chatModel.call(new Prompt(conversation.stream().map(LlmGateway::toSpring).toList(),
                OpenAiChatOptions.builder().model(props.llm().model()).maxTokens(props.llm().maxTokens()).toolCallbacks(tools).build()));

        AssistantMessage out = response.getResult().getOutput();
        var usage = response.getMetadata().getUsage();
        List<ToolCall> calls = out.getToolCalls().stream().map(c -> new ToolCall(c.id(), c.name(), c.arguments())).toList();
        return new LlmStep(new Msg("assistant", out.getText() == null ? "" : out.getText(), calls.isEmpty() ? null : calls, null, null),
                usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens(),
                usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens(),
                response.getMetadata().getModel());
    }

    private static Message toSpring(Msg m) {
        return switch (m.role()) {
            case "system" -> new SystemMessage(m.content());
            case "user" -> new UserMessage(m.content());
            case "assistant" -> AssistantMessage.builder().content(m.content()).toolCalls(m.toolCalls() == null ? List.of()
                    : m.toolCalls().stream().map(c -> new AssistantMessage.ToolCall(c.id(), "function", c.name(), c.arguments())).toList()).build();
            case "tool" -> ToolResponseMessage.builder().responses(List.of(
                    new ToolResponseMessage.ToolResponse(m.toolCallId(), m.toolName(), m.content()))).build();
            default -> throw new IllegalArgumentException("Unknown role " + m.role());
        };
    }

    /** A tool definition for the model to see. Execution always goes through ToolRegistry in its own activity. */
    private static ToolCallback definitionOnly(String name, String description, String schema) {
        ToolDefinition def = ToolDefinition.builder().name(name).description(description).inputSchema(schema).build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() { return def; }

            @Override
            public String call(String input) { throw new IllegalStateException("Tools are executed by ToolRegistry, not by the model client"); }
        };
    }
}
