package com.aiassistant.mcp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * MCP Client 配置 —— 作为 MCP 客户端连接外部 MCP Server，将其工具注入 AgentEngine
 *
 * 使用方式（application.yml）：
 *   spring:
 *     ai:
 *       mcp:
 *         client:
 *           enabled: true
 *           connections:
 *             my-mcp-server:
 *               type: sse
 *               url: http://localhost:3001/sse
 *
 * Spring AI MCP Client starter 会自动配置 SyncMcpToolCallbackProvider，
 * 本类通过 ApplicationContext 找到这些 ToolCallbackProvider 并暴露为具名 Bean，
 * 供 AgentEngine 使用 @Qualifier("mcpToolCallbacks") 注入。
 *
 * 依赖：pom.xml 需添加 spring-ai-starter-mcp-client。
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.client.enabled", havingValue = "true")
public class McpClientConfig {

    /**
     * 收集 MCP client auto-config 注册的所有 ToolCallbackProvider，
     * 合并为一个 List<ToolCallback> 供 AgentEngine 注入。
     *
     * Spring AI MCP client starter 会注册 SyncMcpToolCallbackProvider（或 AsyncMcpToolCallbackProvider）
     * 作为 ToolCallbackProvider 类型的 bean。
     */
    @Bean("mcpToolCallbacks")
    public List<ToolCallback> mcpToolCallbacks(ApplicationContext ctx) {
        Map<String, ToolCallbackProvider> providers = ctx.getBeansOfType(ToolCallbackProvider.class);
        List<ToolCallback> callbacks = providers.values().stream()
                .flatMap(p -> Arrays.stream(p.getToolCallbacks()))
                .toList();
        if (callbacks.isEmpty()) {
            log.warn("[McpClientConfig] 未发现 MCP 工具，请检查 spring.ai.mcp.client.connections 配置");
        } else {
            log.info("[McpClientConfig] 已加载 {} 个 MCP 外部工具", callbacks.size());
        }
        return callbacks;
    }
}