package com.aiassistant.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * MCP 服务器注册管理器
 * <p>
 * 负责：
 * - 持久化存储 MCP 服务器配置（{workspace-dir}/mcp-servers.json）
 * - 动态创建/关闭 McpSyncClient 连接
 * - 向 AgentEngine 提供所有已连接 MCP 服务器的工具回调
 */
@Slf4j
@Component
public class McpRegistryManager {

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private Path configFile;

    /**
     * 所有配置条目（持久化）
     */
    private final List<McpServerEntry> entries = Collections.synchronizedList(new ArrayList<>());

    /**
     * 活跃客户端连接 id -> client
     */
    private final Map<String, McpSyncClient> clients = new ConcurrentHashMap<>();

    /**
     * 活跃工具回调缓存 id -> callbacks
     */
    private final Map<String, ToolCallback[]> callbacksCache = new ConcurrentHashMap<>();

    /**
     * 连接状态 id -> "connected" | "error:<msg>" | "disconnected"
     */
    private final Map<String, String> statuses = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        configFile = Paths.get(workspaceDir, "mcp-servers.json");
        loadEntries();
        // 异步连接所有已启用的服务器，不阻塞应用启动
        entries.stream()
                .filter(McpServerEntry::isEnabled)
                .forEach(e -> CompletableFuture.runAsync(() -> connect(e)));
    }

    // ── 持久化 ────────────────────────────────────────────────────────────────

    private void loadEntries() {
        if (!Files.exists(configFile)) return;
        try {
            List<McpServerEntry> loaded = MAPPER.readValue(configFile.toFile(),
                    new TypeReference<List<McpServerEntry>>() {
                    });
            entries.clear();
            entries.addAll(loaded);
            log.info("[McpRegistry] 已加载 {} 个 MCP 服务器配置", entries.size());
        } catch (Exception e) {
            log.warn("[McpRegistry] 读取配置失败: {}", e.getMessage());
        }
    }

    private void persist() {
        try {
            Files.createDirectories(configFile.getParent());
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(configFile.toFile(), entries);
        } catch (Exception e) {
            log.error("[McpRegistry] 配置保存失败: {}", e.getMessage());
            throw new RuntimeException("MCP 配置保存失败: " + e.getMessage());
        }
    }

    // ── CRUD ──────────────────────────────────────────────────────────────────

    public List<McpServerEntry> getAll() {
        return new ArrayList<>(entries);
    }

    public McpServerEntry add(McpServerEntry entry) {
        entry.setId(UUID.randomUUID().toString());
        entries.add(entry);
        persist();
        if (entry.isEnabled()) {
            CompletableFuture.runAsync(() -> connect(entry));
        }
        return entry;
    }

    public McpServerEntry update(String id, McpServerEntry updated) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).getId().equals(id)) {
                updated.setId(id);
                entries.set(i, updated);
                persist();
                // 重新连接
                disconnect(id);
                if (updated.isEnabled()) {
                    CompletableFuture.runAsync(() -> connect(updated));
                } else {
                    statuses.put(id, "disconnected");
                }
                return updated;
            }
        }
        throw new NoSuchElementException("MCP 服务器不存在: " + id);
    }

    public void delete(String id) {
        boolean removed = entries.removeIf(e -> e.getId().equals(id));
        if (!removed) throw new NoSuchElementException("MCP 服务器不存在: " + id);
        persist();
        disconnect(id);
        statuses.remove(id);
    }

    public McpServerEntry setEnabled(String id, boolean enabled) {
        for (McpServerEntry entry : entries) {
            if (entry.getId().equals(id)) {
                entry.setEnabled(enabled);
                persist();
                if (enabled) {
                    CompletableFuture.runAsync(() -> connect(entry));
                } else {
                    disconnect(id);
                    statuses.put(id, "disconnected");
                }
                return entry;
            }
        }
        throw new NoSuchElementException("MCP 服务器不存在: " + id);
    }

    // ── 连接管理 ──────────────────────────────────────────────────────────────

    private void connect(McpServerEntry entry) {
        String id = entry.getId();
        log.info("[McpRegistry] 正在连接: {} ({})", entry.getName(), entry.getUrl());
        // 预检：有未解析的环境变量时直接标记 error，避免无谓的连接超时
        List<String> unresolved = detectUnresolvedVars(entry.getHeaders());
        if (!unresolved.isEmpty()) {
            statuses.put(id, "error:请求头中存在未解析的环境变量占位符: " + unresolved +
                    "。请在系统中设置这些变量，或直接填写实际值。");
            log.warn("[McpRegistry] {} 未设置环境变量 {}，跳过连接", entry.getName(), unresolved);
            return;
        }
        try {
            disconnect(id); // 先关闭旧连接
            McpSyncClient client = createClient(entry);
            client.initialize();
            ToolCallback[] cbs = buildToolCallbacks(client, entry.getName());
            clients.put(id, client);
            callbacksCache.put(id, cbs);
            statuses.put(id, "connected");
            log.info("[McpRegistry] 已连接 {} - {} 个工具", entry.getName(), cbs.length);
        } catch (Exception e) {
            log.warn("[McpRegistry] 标准 SSE 连接失败 {}，尝试兼容模式: {}", entry.getName(), e.getMessage());
            // 兼容模式：部分云端 MCP 服务（如 DashScope）SSE 连接在发送 endpoint 事件后即关闭，
            // 响应通过 HTTP POST body 返回而非 SSE 通道，使用 BodyFirstSseTransport 处理。
            try {
                McpSyncClient client = createCompatClient(entry);
                client.initialize();
                ToolCallback[] cbs = buildToolCallbacks(client, entry.getName());
                clients.put(id, client);
                callbacksCache.put(id, cbs);
                statuses.put(id, "connected");
                log.info("[McpRegistry] 兼容模式已连接 {} - {} 个工具", entry.getName(), cbs.length);
            } catch (Exception e2) {
                statuses.put(id, "error:" + e2.getMessage());
                log.warn("[McpRegistry] 兼容模式也失败 {}: {}", entry.getName(), e2.getMessage());
            }
        }
    }

    /**
     * 构建工具回调数组。
     * 优先使用 SyncMcpToolCallbackProvider（Spring AI 标准路径）；
     * 若抛出"Multiple tools with the same name"等异常（常见于 nextCursor="" 导致分页循环、
     * 或服务端返回中文/重复工具名），则降级为手动构建并自动去重。
     */
    private ToolCallback[] buildToolCallbacks(McpSyncClient client, String serverName) {
        try {
            return new SyncMcpToolCallbackProvider(List.of(client)).getToolCallbacks();
        } catch (Exception e) {
            log.warn("[McpRegistry] SyncMcpToolCallbackProvider 失败（{}），降级手动构建: {}",
                    serverName, e.getMessage());
            return buildToolCallbacksManual(client, serverName);
        }
    }

    /**
     * 手动构建工具回调：直接调用 listTools，正确处理分页（空 nextCursor 视为结束），
     * 并对重名工具去重（保留第一个）。
     */
    private ToolCallback[] buildToolCallbacksManual(McpSyncClient client, String serverName) {
        List<ToolCallback> callbacks = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            String cursor = null;
            do {
                McpSchema.ListToolsResult result = client.listTools(cursor);
                if (result == null || result.tools() == null) break;
                for (McpSchema.Tool tool : result.tools()) {
                    String name = sanitizeToolName(tool.name());
                    if (!seen.add(name)) {
                        log.warn("[McpRegistry] 跳过重名工具 '{}' (原始: '{}')", name, tool.name());
                        continue;
                    }
                    callbacks.add(createMcpToolCallback(client, tool, name));
                }
                // 将 nextCursor="" 视为无更多分页，避免无限循环
                String next = result.nextCursor();
                cursor = (next != null && !next.isEmpty()) ? next : null;
            } while (cursor != null);
        } catch (Exception e) {
            log.error("[McpRegistry] 手动构建工具回调失败 {}: {}", serverName, e.getMessage());
        }
        log.info("[McpRegistry] 手动构建完成 {} — {} 个工具", serverName, callbacks.size());
        return callbacks.toArray(new ToolCallback[0]);
    }

    /**
     * 将 MCP 工具名规范化为 LLM 可用的格式（仅保留 [a-zA-Z0-9_-]）
     */
    private static String sanitizeToolName(String name) {
        if (name == null || name.isBlank()) return "tool_" + System.nanoTime();
        String s = name.replaceAll("[^a-zA-Z0-9_-]", "_").replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (s.isEmpty()) return "tool_" + Math.abs(name.hashCode());
        if (Character.isDigit(s.charAt(0))) s = "_" + s;
        return s;
    }

    /**
     * 创建一个将调用委托给 MCP client.callTool() 的 ToolCallback
     */
    private ToolCallback createMcpToolCallback(McpSyncClient client,
                                               McpSchema.Tool tool,
                                               String sanitizedName) {
        String schemaJson;
        try {
            schemaJson = MAPPER.writeValueAsString(tool.inputSchema());
        } catch (Exception e) {
            schemaJson = "{\"type\":\"object\",\"properties\":{}}";
        }

        ToolDefinition definition = ToolDefinition.builder()
                .name(sanitizedName)
                .description(tool.description() != null && !tool.description().isBlank()
                        ? tool.description() : "MCP tool: " + tool.name())
                .inputSchema(schemaJson)
                .build();

        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                try {
                    Map<String, Object> args = (toolInput == null || toolInput.isBlank())
                            ? Map.of()
                            : MAPPER.readValue(toolInput, new TypeReference<Map<String, Object>>() {
                    });
                    McpSchema.CallToolResult result = client.callTool(
                            new McpSchema.CallToolRequest(tool.name(), args));
                    if (result == null || result.content() == null || result.content().isEmpty()) {
                        return "";
                    }
                    // 优先提取 text 字段，否则序列化整个 content 对象
                    return result.content().stream()
                            .map(c -> {
                                JsonNode node = MAPPER.valueToTree(c);
                                return node.has("text") ? node.get("text").asText()
                                        : node.toString();
                            })
                            .collect(Collectors.joining("\n"));
                } catch (Exception e) {
                    return "ERROR calling " + sanitizedName + ": " + e.getMessage();
                }
            }
        };
    }

    private void disconnect(String id) {
        McpSyncClient old = clients.remove(id);
        callbacksCache.remove(id);
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
    }

    private McpSyncClient createClient(McpServerEntry entry) {
        if (!"sse".equalsIgnoreCase(entry.getType())) {
            throw new UnsupportedOperationException("暂不支持 stdio 类型，敬请期待");
        }
        String url = entry.getUrl();
        if (url == null || url.isBlank()) throw new IllegalArgumentException("URL 不能为空");

        // 兼容用户填写完整 SSE URL（如 http://host:3001/sse）或仅填写 Base URL
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("无效的 URL: " + url);
        }
        int port = uri.getPort();
        String ssePath = (uri.getPath() == null || uri.getPath().isBlank()) ? "/sse" : uri.getPath();
        // 将 SSE 路径的父目录纳入 baseUrl，保证服务端返回相对路径时（如 messages?sessionId=xxx）
        // 能正确解析为完整 URL，而不是错误地拼接在 host 根路径下。
        int lastSlash = ssePath.lastIndexOf('/');
        String pathDir = lastSlash > 0 ? ssePath.substring(0, lastSlash + 1) : "/";
        String baseUrl = uri.getScheme() + "://" + uri.getHost()
                + (port != -1 ? ":" + port : "")
                + pathDir;
        log.debug("[McpRegistry] name={} baseUrl={}, ssePath={}", entry.getName(), baseUrl, ssePath);

        // 解析自定义 Headers（支持 ${ENV_VAR} 占位符替换）
        Map<String, String> resolvedHeaders = resolveHeaders(entry.getHeaders());
        var builder = HttpClientSseClientTransport.builder(baseUrl).sseEndpoint(ssePath);
        if (!resolvedHeaders.isEmpty()) {
            builder.customizeRequest(req -> resolvedHeaders.forEach(req::header));
            log.debug("[McpRegistry] 已为 {} 注入 {} 个请求头", entry.getName(), resolvedHeaders.size());
        }
        var transport = builder.build();
        return McpClient.sync(transport).requestTimeout(REQUEST_TIMEOUT).build();
    }

    /**
     * 创建兼容模式客户端：使用 BodyFirstSseTransport 替代标准 SDK Transport，
     * 适用于 SSE 连接发完 endpoint 事件后即关闭、响应在 POST body 里的服务（如 DashScope）。
     */
    private McpSyncClient createCompatClient(McpServerEntry entry) {
        if (!"sse".equalsIgnoreCase(entry.getType())) {
            throw new UnsupportedOperationException("暂不支持 stdio 类型，敬请期待");
        }
        String url = entry.getUrl();
        if (url == null || url.isBlank()) throw new IllegalArgumentException("URL 不能为空");

        Map<String, String> resolvedHeaders = resolveHeaders(entry.getHeaders());
        log.debug("[McpRegistry] 兼容模式 URL={}, headers={}", url, resolvedHeaders.keySet());

        BodyFirstSseTransport transport = new BodyFirstSseTransport(url, resolvedHeaders);
        return McpClient.sync(transport).requestTimeout(REQUEST_TIMEOUT).build();
    }

    /**
     * 解析 Headers Map，将 ${ENV_VAR} 替换为实际环境变量值。
     * 若环境变量不存在，保留原始占位符（不替换）。
     */
    private static final java.util.regex.Pattern ENV_PATTERN =
            java.util.regex.Pattern.compile("\\$\\{([^}]+)}");

    private Map<String, String> resolveHeaders(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        Map<String, String> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (value != null) {
                // 替换 ${VAR_NAME} → System.getenv("VAR_NAME")，找不到则保留原始占位符并打 WARN
                value = ENV_PATTERN.matcher(value).replaceAll(m -> {
                    String varName = m.group(1);
                    String envVal = System.getenv(varName);
                    if (envVal == null) envVal = System.getProperty(varName);
                    if (envVal == null) {
                        log.warn("[McpRegistry] 请求头占位符 ${{}} 未找到对应环境变量，将原样发送！" +
                                " 请在系统环境变量或 JVM 参数中设置该变量，或直接填写实际值。", varName);
                    }
                    return envVal != null
                            ? java.util.regex.Matcher.quoteReplacement(envVal)
                            : java.util.regex.Matcher.quoteReplacement(m.group(0));
                });
            }
            if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
                resolved.put(key, value);
            }
        }
        return resolved;
    }

    /**
     * 检测 headers 中所有未解析的 ${VAR} 占位符，返回变量名列表
     */
    private List<String> detectUnresolvedVars(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return List.of();
        List<String> unresolved = new ArrayList<>();
        for (String value : headers.values()) {
            if (value == null) continue;
            java.util.regex.Matcher m = ENV_PATTERN.matcher(value);
            while (m.find()) {
                String varName = m.group(1);
                if (System.getenv(varName) == null && System.getProperty(varName) == null) {
                    unresolved.add(varName);
                }
            }
        }
        return unresolved;
    }

    // ── 工具回调聚合 ──────────────────────────────────────────────────────────

    /**
     * 返回所有已连接 MCP 服务器的工具回调，供 AgentEngine 使用
     */
    public ToolCallback[] getAllToolCallbacks() {
        return callbacksCache.values().stream()
                .flatMap(Arrays::stream)
                .toArray(ToolCallback[]::new);
    }

    /**
     * 返回指定 MCP 服务器的工具回调（按 UUID，供内部使用）
     */
    public ToolCallback[] getToolCallbacksForServer(String serverId) {
        ToolCallback[] cbs = callbacksCache.get(serverId);
        return cbs != null ? cbs : new ToolCallback[0];
    }

    /**
     * 按服务器名称查找工具回调（用于 @mcp:名称 限定测试）。
     * 先精确匹配 name，再模糊匹配（contains）。
     */
    public ToolCallback[] getToolCallbacksForServerName(String name) {
        McpServerEntry entry = entries.stream()
                .filter(e -> e.getName().equals(name))
                .findFirst()
                .orElseGet(() -> entries.stream()
                        .filter(e -> e.getName().contains(name))
                        .findFirst().orElse(null));
        if (entry == null) {
            log.warn("[McpRegistry] 未找到名称匹配的 MCP 服务器: {}", name);
            return new ToolCallback[0];
        }
        return getToolCallbacksForServer(entry.getId());
    }

    // ── 测试连接（临时客户端，不影响正式连接池）───────────────────────────────

    public Map<String, Object> testConnection(String id) {
        McpServerEntry entry = entries.stream()
                .filter(e -> e.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException("MCP 服务器不存在: " + id));

        Map<String, Object> result = new LinkedHashMap<>();

        // 预检：检查 headers 中是否有未替换的 ${VAR} 占位符
        List<String> unresolvedVars = detectUnresolvedVars(entry.getHeaders());
        if (!unresolvedVars.isEmpty()) {
            result.put("success", false);
            result.put("error", "请求头中存在未解析的环境变量占位符: " + unresolvedVars +
                    "。请在系统环境变量中设置这些变量，或在请求头中直接填写实际值。");
            result.put("tools", List.of());
            result.put("toolCount", 0);
            return result;
        }

        McpSyncClient tempClient = null;
        try {
            // 先尝试标准 SSE transport，失败则自动降级到兼容模式
            try {
                tempClient = createClient(entry);
                tempClient.initialize();
            } catch (Exception stdErr) {
                log.debug("[McpRegistry] testConnection 标准模式失败，降级兼容模式: {}", stdErr.getMessage());
                if (tempClient != null) {
                    try {
                        tempClient.close();
                    } catch (Exception ignored) {
                    }
                }
                tempClient = createCompatClient(entry);
                tempClient.initialize();
            }

            McpSchema.ListToolsResult toolsResult = tempClient.listTools(null);
            List<Map<String, Object>> toolList = new ArrayList<>();
            for (McpSchema.Tool tool : toolsResult.tools()) {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("name", tool.name());
                t.put("description", tool.description());
                toolList.add(t);
            }
            result.put("success", true);
            result.put("tools", toolList);
            result.put("toolCount", toolList.size());
        } catch (Exception e) {
            result.put("success", false);
            result.put("error", e.getMessage());
            result.put("tools", List.of());
            result.put("toolCount", 0);
        } finally {
            if (tempClient != null) {
                try {
                    tempClient.close();
                } catch (Exception ignored) {
                }
            }
        }
        return result;
    }

    // ── 状态查询 ──────────────────────────────────────────────────────────────

    /**
     * 带运行时状态的条目列表，供前端展示
     */
    public List<Map<String, Object>> getAllWithStatus() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (McpServerEntry entry : entries) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", entry.getId());
            item.put("name", entry.getName());
            item.put("type", entry.getType());
            item.put("url", entry.getUrl());
            item.put("command", entry.getCommand());
            item.put("args", entry.getArgs());
            item.put("enabled", entry.isEnabled());
            item.put("description", entry.getDescription());

            String raw = statuses.getOrDefault(entry.getId(), entry.isEnabled() ? "connecting" : "disconnected");
            if (raw.startsWith("error:")) {
                item.put("status", "error");
                item.put("statusMsg", raw.substring(6));
                item.put("toolCount", 0);
            } else {
                item.put("status", raw);
                item.put("statusMsg", "");
                ToolCallback[] cbs = callbacksCache.get(entry.getId());
                item.put("toolCount", cbs != null ? cbs.length : 0);
            }
            result.add(item);
        }
        return result;
    }

    /**
     * 获取指定服务器的工具列表（来自缓存，无需重新连接）
     */
    public List<Map<String, Object>> getCachedTools(String id) {
        ToolCallback[] cbs = callbacksCache.get(id);
        if (cbs == null) return List.of();
        List<Map<String, Object>> tools = new ArrayList<>();
        for (ToolCallback cb : cbs) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", cb.getToolDefinition().name());
            t.put("description", cb.getToolDefinition().description());
            tools.add(t);
        }
        return tools;
    }

    // ── 原始 SSE 诊断 ─────────────────────────────────────────────────────────

    /**
     * 直接用 URLConnection 连接 SSE 端点，读取原始事件 + POST 响应体，
     * 用于排查协议兼容问题（不经过 MCP SDK）。
     * <p>
     * 返回字段：
     * sseEvents     - SSE 流中读取到的原始行（最多读 5 秒或 50 行）
     * endpointUrl   - 从 endpoint 事件解析出的消息端点 URL
     * postStatus    - POST 到消息端点后的 HTTP 状态码
     * postBody      - POST 响应体（前 2000 字符）
     * error         - 异常信息（若有）
     */
    public Map<String, Object> diagnose(String id) {
        McpServerEntry entry = entries.stream()
                .filter(e -> e.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException("MCP 服务器不存在: " + id));

        Map<String, Object> result = new LinkedHashMap<>();
        List<String> sseLines = new ArrayList<>();

        try {
            Map<String, String> resolvedHeaders = resolveHeaders(entry.getHeaders());

            // ── 1. 用 HttpURLConnection 打开 SSE 流 ──────────────────────────
            java.net.URL sseUrl = new java.net.URL(entry.getUrl());
            java.net.HttpURLConnection sseConn = (java.net.HttpURLConnection) sseUrl.openConnection();
            sseConn.setRequestMethod("GET");
            sseConn.setRequestProperty("Accept", "text/event-stream");
            sseConn.setRequestProperty("Cache-Control", "no-cache");
            resolvedHeaders.forEach(sseConn::setRequestProperty);
            sseConn.setConnectTimeout(10_000);
            sseConn.setReadTimeout(10_000);
            sseConn.connect();

            int sseStatus = sseConn.getResponseCode();
            result.put("sseStatus", sseStatus);
            result.put("sseContentType", sseConn.getContentType());

            // ── 2. 读取 SSE 流，最多 10 秒或 50 行，找 endpoint 事件 ─────────
            String endpointData = null;
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(sseConn.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {

                long deadline = System.currentTimeMillis() + 10_000;
                String lastEventType = "message";
                String line;
                while (sseLines.size() < 50 && System.currentTimeMillis() < deadline) {
                    line = reader.readLine();
                    if (line == null) break;
                    sseLines.add(line);
                    log.debug("[McpDiagnose] SSE line: {}", line);

                    if (line.startsWith("event:")) {
                        lastEventType = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        String data = line.substring(5).trim();
                        if ("endpoint".equals(lastEventType) && endpointData == null) {
                            endpointData = data;
                            log.info("[McpDiagnose] endpoint event data: {}", data);
                        }
                    }
                    // 如果找到 endpoint 且已读了几行，可以停止等待
                    if (endpointData != null && sseLines.size() >= 5) break;
                }
            }
            result.put("sseEvents", sseLines);
            result.put("endpointUrl", endpointData != null ? endpointData : "（未收到 endpoint 事件）");

            // ── 3. 向 endpoint 发 POST，读取响应体 ───────────────────────────
            if (endpointData != null) {
                // 解析 endpoint URL（可能是相对路径也可能是绝对路径）
                java.net.URL msgUrl;
                if (endpointData.startsWith("http://") || endpointData.startsWith("https://")) {
                    msgUrl = new java.net.URL(endpointData);
                } else {
                    // 相对路径，基于 SSE URL 所在目录拼接
                    java.net.URL base = new java.net.URL(entry.getUrl());
                    String basePath = base.getPath();
                    int lastSlash = basePath.lastIndexOf('/');
                    String dir = lastSlash >= 0 ? basePath.substring(0, lastSlash + 1) : "/";
                    msgUrl = new java.net.URL(base.getProtocol(), base.getHost(), base.getPort(),
                            endpointData.startsWith("/") ? endpointData : dir + endpointData);
                }
                log.info("[McpDiagnose] POST URL: {}", msgUrl);
                result.put("resolvedPostUrl", msgUrl.toString());

                String initJson = "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"id\":1," +
                        "\"params\":{\"protocolVersion\":\"2024-11-05\"," +
                        "\"capabilities\":{},\"clientInfo\":{\"name\":\"kayi-diagnose\",\"version\":\"1.0\"}}}";

                java.net.HttpURLConnection postConn = (java.net.HttpURLConnection) msgUrl.openConnection();
                postConn.setRequestMethod("POST");
                postConn.setRequestProperty("Content-Type", "application/json");
                resolvedHeaders.forEach(postConn::setRequestProperty);
                postConn.setDoOutput(true);
                postConn.setConnectTimeout(10_000);
                postConn.setReadTimeout(10_000);
                try (java.io.OutputStream os = postConn.getOutputStream()) {
                    os.write(initJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                int postStatus = postConn.getResponseCode();
                result.put("postStatus", postStatus);

                java.io.InputStream postIn = postStatus >= 400 ? postConn.getErrorStream() : postConn.getInputStream();
                String postBody = "";
                if (postIn != null) {
                    byte[] buf = postIn.readAllBytes();
                    postBody = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
                    if (postBody.length() > 2000) postBody = postBody.substring(0, 2000) + "...(truncated)";
                }
                result.put("postBody", postBody);
                log.info("[McpDiagnose] POST {} -> status={}, body={}", msgUrl, postStatus, postBody);
            }

        } catch (Exception e) {
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log.error("[McpDiagnose] 诊断失败", e);
        }

        result.put("sseLines", sseLines);
        return result;
    }

    /**
     * 手动重连指定服务器
     */
    public Map<String, Object> reconnect(String id) {
        McpServerEntry entry = entries.stream()
                .filter(e -> e.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException("MCP 服务器不存在: " + id));
        connect(entry);
        // 返回新状态
        String status = statuses.getOrDefault(id, "disconnected");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", "connected".equals(status));
        result.put("status", status.startsWith("error:") ? "error" : status);
        result.put("statusMsg", status.startsWith("error:") ? status.substring(6) : "");
        ToolCallback[] cbs = callbacksCache.get(id);
        result.put("toolCount", cbs != null ? cbs.length : 0);
        return result;
    }
}
