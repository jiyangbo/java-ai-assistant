package com.aiassistant.mcp;

import com.aiassistant.tool.*;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MCP Server 配置 —— 将本 Agent 的工具暴露为 MCP 协议端点
 *
 * 外部 MCP 客户端（Cursor、Claude Desktop、VS Code 等）可通过以下方式接入：
 *   HTTP SSE:  http://localhost:8080/mcp/sse
 *
 * Claude Desktop 配置示例 (claude_desktop_config.json):
 * {
 *   "mcpServers": {
 *     "java-ai-assistant": {
 *       "url": "http://localhost:8080/mcp/sse"
 *     }
 *   }
 * }
 *
 * 暴露的工具：exec, readFile, writeFile, fetchPage, gitRun,
 *             runCode, saveMemory, recallMemory, listMemories, searchMemory
 */
@Configuration
@RequiredArgsConstructor
public class McpServerConfig {

    private final ShellTool shellTool;
    private final WebFetchTool webFetchTool;
    private final GitTool gitTool;
    private final CodeSandboxTool codeSandboxTool;
    private final MemoryTool memoryTool;
    private final DatabaseTool databaseTool;

    /**
     * 注册暴露给 MCP 客户端的工具列表
     * SubAgentTool 和 TaskPlannerTool 不暴露（它们是 Agent 内部协作机制，
     * 外部 MCP 客户端直接调用没有意义）
     */
    @Bean
    public ToolCallback[] mcpToolCallbacks() {
        return MethodToolCallbackProvider.builder()
                .toolObjects(shellTool, webFetchTool, gitTool,
                             codeSandboxTool, memoryTool, databaseTool)
                .build()
                .getToolCallbacks();
    }
}