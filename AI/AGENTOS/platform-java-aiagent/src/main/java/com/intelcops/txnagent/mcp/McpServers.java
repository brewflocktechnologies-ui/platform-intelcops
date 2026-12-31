package com.intelcops.txnagent.mcp;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.tools.ToolRegistry;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP in both directions.
 * Server: approved read-only registry tools are exposed over Streamable HTTP at /mcp (Spring AI MCP server).
 * Client side: the registry of trusted external MCP servers. It is static configuration reviewed by humans;
 * nothing a model says can add a server, and credentials are per server, never forwarded from a user.
 */
@Component
public class McpServers {
    public record Server(String id, String endpoint, String transport, String version, boolean enabled, String authentication,
                         List<String> requiredPermissions, List<String> allowedTools, int timeoutSeconds, int retries, String riskClassification) {}

    private static final Set<String> TRANSPORTS = Set.of("streamable-http", "stdio"), AUTH = Set.of("oauth2", "bearer-env", "none"), RISK = Set.of("R0", "R1");

    private final List<Server> servers;

    public McpServers(AppProperties props, JsonMapper mapper) throws IOException {
        Path file = Path.of(props.mcp().serversFile());
        if (!Files.exists(file)) { servers = List.of(); return; }
        Map<String, Object> root = new Yaml().load(Files.readString(file));
        servers = root == null || root.get("servers") == null ? List.of() : mapper.convertValue(root.get("servers"), new TypeReference<List<Server>>() {});
        for (Server s : servers) {
            if (s.id() == null || !s.id().matches("[a-z0-9-]+")) throw new IllegalStateException("MCP server id must be lower-kebab-case: " + s.id());
            if (!TRANSPORTS.contains(s.transport())) throw new IllegalStateException(s.id() + ": transport must be one of " + TRANSPORTS);
            if (!AUTH.contains(s.authentication())) throw new IllegalStateException(s.id() + ": authentication must be one of " + AUTH);
            if (!RISK.contains(s.riskClassification())) throw new IllegalStateException(s.id() + ": only R0/R1 servers may be registered");
            if (s.allowedTools() == null || s.allowedTools().isEmpty()) throw new IllegalStateException(s.id() + ": allowedTools must list the tools explicitly");
            if (s.timeoutSeconds() < 1 || s.timeoutSeconds() > 60) throw new IllegalStateException(s.id() + ": timeoutSeconds must be 1..60");
            if ("streamable-http".equals(s.transport())) {
                URI uri = URI.create(String.valueOf(s.endpoint()));
                boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
                if (!"https".equals(uri.getScheme()) && !local) throw new IllegalStateException(s.id() + ": remote MCP endpoints must use https");
                if (s.enabled() && "none".equals(s.authentication()) && !local) throw new IllegalStateException(s.id() + ": remote MCP servers require authentication");
            }
        }
    }

    public List<Server> all() { return servers; }

    /** Tools published to MCP clients. Each call goes through ToolRegistry, so scope checks, validation, limits and audit all apply. */
    @Bean
    ToolCallbackProvider transactionIntelligenceMcpTools(ToolRegistry registry, AppProperties props) {
        UserContext principal = new UserContext("mcp-client", props.mcp().tenant(), props.mcp().scopes());
        ToolCallback[] callbacks = registry.catalogue().stream().filter(d -> d.spec().mcpExposed()).map(d -> {
            ToolDefinition def = ToolDefinition.builder().name(d.spec().wireName()).description(d.spec().description() + " [v" + d.spec().version() + "]")
                    .inputSchema(d.inputSchema()).build();
            return (ToolCallback) new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() { return def; }

                @Override
                public String call(String input) {
                    return registry.execute(d.spec().id(), input, new ToolRegistry.Call(principal, null,
                            Set.of(d.spec().id()), "MCP")).content();
                }
            };
        }).toArray(ToolCallback[]::new);
        return () -> callbacks;
    }
}
