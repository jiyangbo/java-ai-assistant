package com.aiassistant.tool;

import com.aiassistant.agent.SystemPromptBuilder;
import com.aiassistant.session.SessionManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Sub-Agent 委托工具 —— 多 Agent 协作的核心
 *
 * 主 Agent (Orchestrator) 可以将子任务委托给独立的 Sub-Agent 执行。
 * 每个 Sub-Agent 拥有：
 *   - 独立的临时会话（不污染主会话）
 *   - 完整的工具访问权限
 *   - 专注的任务描述
 *
 * 典型用法：
 *   - 并行搜索多个信息源
 *   - 将复杂任务分解为独立子任务
 *   - 用不同"角色"的 Agent 相互验证结果
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentTool {

    private final ChatClient chatClient;
    private final SystemPromptBuilder systemPromptBuilder;
    // 注入所有工具（Sub-Agent 可用全套工具，与 AgentEngine 保持一致）
    private final ShellTool shellTool;
    private final WebFetchTool webFetchTool;
    private final SkillTool skillTool;
    private final DatabaseTool databaseTool;
    private final MemoryTool memoryTool;
    private final GitTool gitTool;
    private final CodeSandboxTool codeSandboxTool;
    private final SearchTool searchTool;
    private final HttpTool httpTool;
    private final BrowserTool browserTool;
    private final DocumentTool documentTool;
    private final ThinkTool thinkTool;
    private final FileShareTool fileShareTool;

    @Tool(description = """
            Delegate a subtask to an independent sub-agent that has its own isolated context.
            Use this when:
            - A task can be broken into independent parallel workstreams
            - You want to isolate a risky or exploratory operation
            - You need a fresh perspective on a specific sub-problem
            The sub-agent has access to all tools (exec, fetch, git, code, memory, database, etc.).
            Returns the sub-agent's complete response.
            """)
    public String delegateToSubAgent(
            @ToolParam(description = "Clear, specific task description for the sub-agent") String task,
            @ToolParam(description = "Additional context or constraints for the sub-agent (optional)",
                    required = false) String context
    ) {
        String subSessionId = "sub-" + UUID.randomUUID().toString().substring(0, 8);
        log.info("[orchestrator→{}] 委托子任务: {}", subSessionId, task);

        String fullTask = context != null && !context.isBlank()
                ? task + "\n\nContext:\n" + context
                : task;

        SystemMessage systemPrompt = buildSubAgentSystemPrompt();
        SessionManager tempSession = new SessionManager();
        List<Message> messages = tempSession.buildMessages(subSessionId, systemPrompt, fullTask);

        ToolCallback[] toolCallbacks = MethodToolCallbackProvider.builder()
                .toolObjects(shellTool, webFetchTool, skillTool, databaseTool,
                             memoryTool, gitTool, codeSandboxTool,
                             searchTool, httpTool, browserTool, documentTool, thinkTool, fileShareTool)
                .build()
                .getToolCallbacks();

        try {
            String result = chatClient.prompt()
                    .messages(messages)
                    .toolCallbacks(toolCallbacks)
                    .call()
                    .content();
            log.info("[{}] 子任务完成，结果长度: {}", subSessionId, result.length());
            return result;
        } catch (Exception e) {
            log.error("[{}] 子任务失败", subSessionId, e);
            return "Sub-agent error: " + e.getMessage();
        }
    }

    private SystemMessage buildSubAgentSystemPrompt() {
        SystemMessage base = systemPromptBuilder.build();
        String content = base.getText() + """

## Sub-Agent Mode
You are a sub-agent. Focus ONLY on the assigned task. Be thorough and return complete results.
Do not ask for clarification — make reasonable assumptions and proceed.
""";
        return new SystemMessage(content);
    }
}