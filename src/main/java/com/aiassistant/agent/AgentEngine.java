package com.aiassistant.agent;

import com.aiassistant.session.SessionManager;
import com.aiassistant.tool.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;

import jakarta.annotation.PostConstruct;

import java.util.*;

/**
 * Agent 核心引擎 —— 驱动 Tool-Use 自主决策循环
 * <p>
 * <p>
 * 关键设计：sessionCallbacks() 包装器
 * 每次流式请求都会创建一批"会话感知的工具回调"。
 * 包装器在调用真正的工具方法前：
 * 1. 将 sessionId 写入 SessionContext（ThreadLocal），供确认门使用
 * 2. 向前端推送 tool_start 事件（工具名称 + 输入摘要）
 * 3. 若 confirm-dangerous-tools=true，对危险工具暂停等待用户确认
 * 4. 工具执行完成后推送 tool_done 事件（输出摘要）
 * 这样工具类本身无需修改，完全解耦。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentEngine {

    private final ChatClient chatClient;
    private final SessionManager sessionManager;
    private final SystemPromptBuilder systemPromptBuilder;
    private final ToolEventBus toolEventBus;
    private final ConfirmationGate confirmationGate;
    private final SettingsManager settingsManager;

    private final ShellTool shellTool;
    private final WebFetchTool webFetchTool;
    private final SkillTool skillTool;
    private final DatabaseTool databaseTool;
    private final MemoryTool memoryTool;
    private final GitTool gitTool;
    private final CodeSandboxTool codeSandboxTool;
    private final SubAgentTool subAgentTool;
    private final TaskPlannerTool taskPlannerTool;
    private final BrowserTool browserTool;
    private final HttpTool httpTool;
    private final SearchTool searchTool;
    private final DocumentTool documentTool;
    private final ThinkTool thinkTool;
    private final FileShareTool fileShareTool;
    private final ChartTool chartTool;
    private final Html2PptxTool html2PptxTool;

    // 可选：MCP Client 提供的外部工具（McpClientConfig 注册，未配置时不注入）
    @Autowired(required = false)
    @Qualifier("mcpToolCallbacks")
    private List<ToolCallback> mcpToolCallbacks;

    // 可选：动态 MCP 注册管理器（McpRegistryManager 提供运行时管理的工具）
    @Autowired(required = false)
    private com.aiassistant.mcp.McpRegistryManager mcpRegistryManager;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // 基础 callbacks（启动时扫描一次），每次请求包装为会话感知版本
    private ToolCallback[] baseCallbacks;

    @PostConstruct
    private void init() {
        List<Object> toolObjects = new ArrayList<>(Arrays.asList(
                shellTool, webFetchTool, skillTool, databaseTool,
                memoryTool, gitTool, codeSandboxTool, subAgentTool, taskPlannerTool,
                browserTool, httpTool, searchTool, documentTool, fileShareTool, thinkTool, chartTool,
                html2PptxTool));
        ToolCallback[] local = MethodToolCallbackProvider.builder()
                .toolObjects(toolObjects.toArray())
                .build()
                .getToolCallbacks();

        List<ToolCallback> all = new ArrayList<>(Arrays.asList(local));

        if (mcpToolCallbacks != null && !mcpToolCallbacks.isEmpty()) {
            all.addAll(mcpToolCallbacks);
            log.info("[AgentEngine] 已加载 {} 个 MCP 外部工具", mcpToolCallbacks.size());
        }

        baseCallbacks = all.toArray(new ToolCallback[0]);
        log.info("[AgentEngine] 工具总数: {}", baseCallbacks.length);
    }

    /**
     * 为每次流式请求创建会话感知的工具回调数组。
     * <p>
     * 包装器确保：
     * - SessionContext.set(sessionId) 在工具执行线程上调用（解决跨线程 ThreadLocal 问题）
     * - tool_start / tool_done 事件通过 ToolEventBus 推送到前端
     * - 危险工具在执行前等待用户确认（当 confirm-dangerous-tools=true 时）
     */
    private ToolCallback[] sessionCallbacks(String sessionId) {
        return sessionCallbacks(sessionId, null);
    }

    /**
     * @param mcpServerName 非 null 时：只加载该 MCP 服务器的工具（用于 @mcp:名称 限定测试）；
     *                      本地工具不包含在内，强制 AI 使用指定服务器的工具
     */
    private ToolCallback[] sessionCallbacks(String sessionId, String mcpServerName) {
        List<ToolCallback> raw;

        if (mcpRegistryManager != null && mcpServerName != null && !mcpServerName.isBlank()) {
            // @mcp 限定模式：只提供目标 MCP 服务器的工具，不含本地工具
            ToolCallback[] targeted = mcpRegistryManager.getToolCallbacksForServerName(mcpServerName);
            if (targeted.length > 0) {
                log.info("[AgentEngine] @mcp:{} 限定模式，仅提供 {} 个 MCP 工具", mcpServerName, targeted.length);
                raw = Arrays.asList(targeted);
            } else {
                log.warn("[AgentEngine] @mcp:{} 未找到可用工具，降级为全量工具", mcpServerName);
                raw = buildAllCallbacks();
            }
        } else {
            raw = buildAllCallbacks();
        }

        // 统一包装：所有路径都经过 session 感知包装器
        return wrapCallbacks(sessionId, raw);
    }

    /** 组装本地工具 + 全部动态 MCP 工具的原始列表（未包装） */
    private List<ToolCallback> buildAllCallbacks() {
        List<ToolCallback> all = new ArrayList<>(Arrays.asList(baseCallbacks));
        if (mcpRegistryManager != null) {
            ToolCallback[] dynamic = mcpRegistryManager.getAllToolCallbacks();
            if (dynamic.length > 0) {
                all.addAll(Arrays.asList(dynamic));
                log.debug("[AgentEngine] 追加 {} 个动态 MCP 工具", dynamic.length);
            }
        }
        return all;
    }

    /**
     * 将原始 ToolCallback 列表包装为 session 感知版本：
     * - SessionContext.set(sessionId)
     * - tool_start / tool_done 事件推送
     * - 危险工具确认门
     */
    private ToolCallback[] wrapCallbacks(String sessionId, List<ToolCallback> raw) {
        return raw.stream()
                .map(cb -> new ToolCallback() {
                    @Override
                    public ToolDefinition getToolDefinition() {
                        return cb.getToolDefinition();
                    }

                    @Override
                    public String call(String toolInput) {
                        SessionContext.set(sessionId);
                        String toolName = cb.getToolDefinition().name();

                        if ("think".equals(toolName)) {
                            String reasoning = extractParam(toolInput, "reasoning");
                            toolEventBus.emit(sessionId,
                                    new ToolEventBus.ToolEvent(toolName, "think", reasoning));
                            return cb.call(toolInput);
                        }

                        String inputSummary = summarize(toolName, toolInput, 150);
                        toolEventBus.emit(sessionId,
                                new ToolEventBus.ToolEvent(toolName, "start", inputSummary));

                        Set<String> dangerousTools = new HashSet<>(Arrays.asList(
                                settingsManager.getString("dangerous-tools",
                                        "exec,writeFile,gitRun,deleteMemory,queryDatabase").split(",")));
                        if (dangerousTools.contains(toolName)) {
                            if (!confirmationGate.request(sessionId, toolName, inputSummary)) {
                                String cancelMsg = "Operation cancelled by user.";
                                toolEventBus.emit(sessionId,
                                        new ToolEventBus.ToolEvent(toolName, "done", cancelMsg));
                                return cancelMsg;
                            }
                        }

                        long startTime = System.currentTimeMillis();
                        String result;
                        try {
                            result = cb.call(toolInput);
                        } catch (Exception e) {
                            long durationMs = System.currentTimeMillis() - startTime;
                            String errMsg = "ERROR: " + e.getMessage();
                            toolEventBus.emit(sessionId,
                                    new ToolEventBus.ToolEvent(toolName, "done", errMsg, durationMs));
                            throw e;
                        }

                        long durationMs = System.currentTimeMillis() - startTime;
                        String doneSummary = truncate(result, 150);
                        toolEventBus.emit(sessionId,
                                new ToolEventBus.ToolEvent(toolName, "done", doneSummary, durationMs));
                        return result;
                    }
                })
                .toArray(ToolCallback[]::new);
    }

    /**
     * 从 tool input JSON 提取指定参数值（用于 think 工具等）
     */
    private String extractParam(String toolInput, String paramName) {
        try {
            Map<String, Object> params = MAPPER.readValue(toolInput, new TypeReference<Map<String, Object>>() {});
            Object val = params.get(paramName);
            return val != null ? val.toString() : toolInput;
        } catch (Exception e) {
            return toolInput;
        }
    }

    /**
     * 从 tool input JSON 提取用户友好的摘要
     */
    private String summarize(String toolName, String toolInput, int maxLen) {
        try {
            Map<String, Object> params = MAPPER.readValue(toolInput,
                    new TypeReference<Map<String, Object>>() {
                    });
            String desc = switch (toolName) {
                case "exec" -> "$ " + params.getOrDefault("command", toolInput);
                case "writeFile" -> "write → " + params.getOrDefault("path", toolInput);
                case "readFile" -> "read  → " + params.getOrDefault("path", toolInput);
                case "gitRun" -> "git " + params.getOrDefault("args", toolInput);
                case "fetchPage" -> params.getOrDefault("url", toolInput).toString();
                case "webSearch" -> "🔍 " + params.getOrDefault("query", toolInput);
                case "runCode" -> params.getOrDefault("language", "") + ": " +
                        truncate(params.getOrDefault("code", "").toString(), 80);
                case "queryDatabase" -> truncate(params.getOrDefault("sql", toolInput).toString(), 100);
                case "deleteMemory" -> "delete key: " + params.getOrDefault("key", toolInput);
                case "saveMemory" -> "save key: " + params.getOrDefault("key", toolInput);
                case "httpRequest" -> params.getOrDefault("method", "?") + " " + params.getOrDefault("url", "");
                case "readSkill" -> "📖 加载技能：" + params.getOrDefault("name", toolInput);
                default -> toolInput;
            };
            return truncate(desc, maxLen);
        } catch (Exception e) {
            return truncate(toolInput, maxLen);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    // ── 同步接口 ──────────────────────────────────────────────────────────────

    public String chat(String sessionId, String userInput) {
        log.info("[{}] 用户: {}", sessionId, userInput);
        SystemMessage systemPrompt = systemPromptBuilder.build();
        List<Message> messages = sessionManager.buildMessages(sessionId, systemPrompt, userInput);

        String reply;
        try {
            String raw = chatClient.prompt()
                    .messages(messages)
                    .toolCallbacks(baseCallbacks) // 同步接口不推 SSE，用基础 callbacks
                    .call()
                    .content();
            reply = raw != null ? raw : "";
        } catch (Exception e) {
            log.error("[{}] LLM 调用失败", sessionId, e);
            reply = "Sorry, an error occurred: " + e.getMessage();
        }

        sessionManager.appendUser(sessionId, userInput);
        sessionManager.appendAssistant(sessionId, reply);
        log.info("[{}] AI: {}", sessionId, reply);
        return reply;
    }

    // ── 流式接口 ──────────────────────────────────────────────────────────────

    public Flux<String> streamChat(String sessionId, String userInput) {
        return streamChat(sessionId, userInput, null, null, null, null);
    }

    public Flux<String> streamChat(String sessionId, String userInput, String imageBase64, String imageMimeType) {
        return streamChat(sessionId, userInput, imageBase64, imageMimeType, null, null);
    }

    /**
     * 流式对话 —— 支持可选的图片附件（多模态）及注解限定
     *
     * @param imageBase64   Base64 编码的图片数据（可为 null）
     * @param imageMimeType 图片 MIME 类型，如 "image/jpeg"（可为 null）
     * @param mcpServerName @mcp:名称 指定时非 null，限定工具范围到该 MCP 服务器（按名称匹配）
     * @param skillHint     @skill:xxx 指定时非 null，将该 Skill 全文注入 System Prompt
     */
    public Flux<String> streamChat(String sessionId, String userInput,
                                   String imageBase64, String imageMimeType,
                                   String mcpServerName, String skillHint) {

        log.info("[{}] 流式请求: {} {} mcpServer={} skillHint={}",
                sessionId, userInput, imageBase64 != null ? "[含图片]" : "", mcpServerName, skillHint);

        SystemMessage systemPrompt = systemPromptBuilder.build(skillHint);

        // 构建当前轮的用户消息（支持多模态）
        Message currentUserMsg = buildUserMessage(sessionId, userInput, imageBase64, imageMimeType);
        List<Message> messages = sessionManager.buildMessages(sessionId, systemPrompt, currentUserMsg);

        StringBuilder fullReply = new StringBuilder();

        return chatClient.prompt()
                .messages(messages)
                .toolCallbacks(sessionCallbacks(sessionId, mcpServerName))
                .stream()
                .content()
                .doOnNext(fullReply::append)
                .doOnComplete(() -> {
                    String reply = fullReply.toString();
                    // 历史中存纯文本版本（图片不持久化，避免历史过大）
                    sessionManager.appendUser(sessionId, userInput);
                    sessionManager.appendAssistant(sessionId, reply);
                    log.info("[{}] 流式完成，总长度: {} 字符", sessionId, reply.length());
                })
                .doOnError(e -> log.error("[{}] 流式调用失败", sessionId, e));
    }

    private Message buildUserMessage(String sessionId, String userInput,
                                     String imageBase64, String imageMimeType) {
        if (imageBase64 == null || imageBase64.isBlank() || imageMimeType == null) {
            return new UserMessage(userInput);
        }
        try {
            byte[] imageBytes = Base64.getDecoder().decode(imageBase64);
            Media media = new Media(MimeType.valueOf(imageMimeType), new ByteArrayResource(imageBytes));
            log.info("[{}] 多模态消息，图片: {} bytes", sessionId, imageBytes.length);
            return UserMessage.builder().text(userInput).media(media).build();
        } catch (Exception e) {
            log.warn("[{}] 图片解码失败，降级为纯文本: {}", sessionId, e.getMessage());
            return new UserMessage(userInput);
        }
    }

    public void clearSession(String sessionId) {
        sessionManager.clearSession(sessionId);
    }
}