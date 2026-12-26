package com.aghaz.orderbook.assistant;

import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.*;
import java.util.*;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The same tools for other AI programs, such as Claude Code, through the Model Context Protocol. They bring their own model and the person's token. */
@Configuration
public class McpConfig {
    private static final ToolAnnotations ONLY_LOOKS = ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).idempotentHint(true).openWorldHint(false).build();

    @Bean
    List<SyncToolSpecification> tools(Exchange exchange, JsonMapper json) {
        return Arrays.stream(ToolCallbacks.from(new Tools(null, step -> {}))).map(ToolCallback::getToolDefinition).map(d -> new SyncToolSpecification(
            Tool.builder(d.name(), json.readValue(d.inputSchema(), new TypeReference<Map<String, Object>>() {})).description(d.description()).annotations(ONLY_LOOKS).build(),
            (context, request) -> call(exchange, d.name(), json.writeValueAsString(request.arguments() == null ? Map.of() : request.arguments())))).toList();
    }

    private static CallToolResult call(Exchange exchange, String name, String arguments) {
        var who = (Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        var tool = Arrays.stream(ToolCallbacks.from(new Tools(exchange.as(who.getTokenValue()), step -> {}))).filter(t -> t.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
        try {
            return CallToolResult.builder().addTextContent(tool.call(arguments)).isError(false).build();
        } catch (ToolExecutionException e) {
            return CallToolResult.builder().addTextContent(e.getCause() instanceof IllegalArgumentException || e.getCause() instanceof IllegalStateException ? e.getCause().getMessage() : "That did not work.").isError(true).build();
        }
    }
}
