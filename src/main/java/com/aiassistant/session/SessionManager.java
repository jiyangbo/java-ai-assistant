package com.aiassistant.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 会话管理器 —— 管理多会话的对话历史
 *
 * - 每个 sessionId 独立维护一份消息历史
 * - 自动剪枝：超过 historyLimit 时删除最早的消息
 * - 会话持久化到磁盘（sessions-dir），重启后自动加载
 */
@Slf4j
@Service
public class SessionManager {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @Value("${A.session-history-limit:20}")
    private int historyLimit;

    @Value("${A.sessions-dir:${user.home}/.ai-assistant/sessions}")
    private String sessionsDir;

    // sessionId -> 消息历史（不含 SystemMessage）
    private final Map<String, Deque<Message>> sessionHistories = new ConcurrentHashMap<>();
    // sessionId -> 会话元数据
    private final Map<String, SessionMeta> sessionMetas = new ConcurrentHashMap<>();

    @Getter
    public static class SessionMeta {
        public final String sessionId;
        public String title;
        public final String createdAt;
        public String updatedAt;
        public int messageCount;

        public SessionMeta(String sessionId) {
            this.sessionId = sessionId;
            this.createdAt = LocalDateTime.now().format(FMT);
            this.updatedAt = this.createdAt;
            this.title = "新会话";
        }
    }

    // ── 磁盘序列化 DTO ─────────────────────────────────────────

    public static class SessionFile {
        public String sessionId;
        public String title;
        public String createdAt;
        public String updatedAt;
        public int messageCount;
        public List<MsgRecord> messages = new ArrayList<>();
    }

    public static class MsgRecord {
        public String role;    // "user" | "assistant"
        public String content;
    }

    // ── 启动时加载所有已持久化的会话 ──────────────────────────

    @PostConstruct
    public void loadAll() {
        Path dir = Paths.get(sessionsDir);
        log.info("会话目录: {}", dir.toAbsolutePath());
        if (!Files.exists(dir)) {
            log.info("会话目录不存在，跳过加载（首次启动）");
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> jsonFiles = files
                    .filter(p -> p.toString().toLowerCase().endsWith(".json"))
                    .toList();
            log.info("发现 {} 个会话文件", jsonFiles.size());
            for (Path file : jsonFiles) {
                loadFile(file);
            }
            log.info("成功加载 {} 个历史会话", sessionMetas.size());
        } catch (IOException e) {
            log.error("会话目录读取失败: {}", e.getMessage(), e);
        }
    }

    private void loadFile(Path file) {
        try {
            SessionFile sf = MAPPER.readValue(file.toFile(), SessionFile.class);
            if (sf.sessionId == null) {
                log.warn("会话文件缺少 sessionId，跳过: {}", file.getFileName());
                return;
            }

            SessionMeta meta = new SessionMeta(sf.sessionId);
            meta.title        = sf.title != null ? sf.title : "新会话";
            meta.updatedAt    = sf.updatedAt != null ? sf.updatedAt : meta.createdAt;
            meta.messageCount = sf.messageCount;
            sessionMetas.put(sf.sessionId, meta);

            Deque<Message> history = new ArrayDeque<>();
            if (sf.messages != null) {
                for (MsgRecord r : sf.messages) {
                    if (r.content == null || r.content.isEmpty()) continue;
                    history.add("user".equals(r.role)
                            ? new UserMessage(r.content)
                            : new AssistantMessage(r.content));
                }
            }
            sessionHistories.put(sf.sessionId, history);
            log.debug("加载会话: {} ({} 条消息)", sf.sessionId, history.size());
        } catch (Exception e) {
            log.warn("会话文件读取失败 {}: {}", file.getFileName(), e.getMessage());
        }
    }

    private void save(String sessionId) {
        try {
            SessionMeta meta    = sessionMetas.get(sessionId);
            Deque<Message> hist = sessionHistories.get(sessionId);
            if (meta == null) return;

            SessionFile sf   = new SessionFile();
            sf.sessionId     = meta.sessionId;
            sf.title         = meta.title;
            sf.createdAt     = meta.createdAt;
            sf.updatedAt     = meta.updatedAt;
            sf.messageCount  = meta.messageCount;
            sf.messages      = hist == null ? List.of() : hist.stream()
                    .filter(m -> m.getText() != null)
                    .map(m -> {
                        MsgRecord r = new MsgRecord();
                        r.role    = m instanceof UserMessage ? "user" : "assistant";
                        r.content = m.getText();
                        return r;
                    }).toList();

            Path dir  = Paths.get(sessionsDir);
            Path file = dir.resolve(sessionId + ".json");
            Files.createDirectories(dir);
            MAPPER.writeValue(file.toFile(), sf);
            log.debug("会话已保存: {} -> {}", sessionId, file.toAbsolutePath());
        } catch (Exception e) {
            log.error("会话保存失败 {}: {}", sessionId, e.getMessage(), e);
        }
    }

    /**
     * 获取或创建会话历史
     */
    public Deque<Message> getHistory(String sessionId) {
        sessionMetas.computeIfAbsent(sessionId, SessionMeta::new);
        return sessionHistories.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
    }

    /**
     * 获取所有会话元数据（按最后更新时间倒序）
     */
    public List<SessionMeta> listSessionMetas() {
        return sessionMetas.values().stream()
                .sorted(Comparator.comparing((SessionMeta m) -> m.updatedAt).reversed())
                .toList();
    }

    /**
     * 获取会话的对话历史摘要（用于 UI 显示）
     */
    public List<Map<String, String>> getHistorySummary(String sessionId) {
        Deque<Message> history = sessionHistories.get(sessionId);
        if (history == null) return List.of();
        return history.stream()
                .filter(m -> m.getText() != null && !m.getText().isEmpty())
                .map(m -> {
                    Map<String, String> map = new java.util.LinkedHashMap<>();
                    map.put("role", m instanceof UserMessage ? "user" : "assistant");
                    map.put("content", m.getText());
                    return map;
                }).toList();
    }

    /**
     * 追加用户消息
     */
    public void appendUser(String sessionId, String text) {
        append(sessionId, new UserMessage(text));
    }

    /**
     * 追加 AI 回复
     */
    public void appendAssistant(String sessionId, String text) {
        append(sessionId, new AssistantMessage(text));
    }

    /**
     * 获取用于发送给 LLM 的完整消息列表（历史 + 当前用户消息）
     */
    public List<Message> buildMessages(String sessionId, SystemMessage systemPrompt, String userInput) {
        return buildMessages(sessionId, systemPrompt, new UserMessage(userInput));
    }

    /**
     * 获取用于发送给 LLM 的完整消息列表（历史 + 预构建的当前消息）
     * 用于多模态场景（UserMessage 可携带图片等 Media）。
     */
    public List<Message> buildMessages(String sessionId, SystemMessage systemPrompt, Message currentUserMessage) {
        List<Message> messages = new ArrayList<>();
        messages.add(systemPrompt);
        messages.addAll(getHistory(sessionId));
        messages.add(currentUserMessage);
        return messages;
    }

    /**
     * 清空某个会话（同时删除磁盘文件）
     */
    public void clearSession(String sessionId) {
        sessionHistories.remove(sessionId);
        sessionMetas.remove(sessionId);
        try {
            Files.deleteIfExists(Paths.get(sessionsDir, sessionId + ".json"));
        } catch (IOException e) {
            log.warn("会话文件删除失败 {}: {}", sessionId, e.getMessage());
        }
        log.info("会话已清空: {}", sessionId);
    }

    /**
     * 重命名会话标题
     */
    public boolean renameSession(String sessionId, String newTitle) {
        SessionMeta meta = sessionMetas.get(sessionId);
        if (meta == null) return false;
        meta.title = newTitle.length() > 50 ? newTitle.substring(0, 50) : newTitle;
        meta.updatedAt = LocalDateTime.now().format(FMT);
        save(sessionId);
        log.info("会话重命名: {} -> {}", sessionId, meta.title);
        return true;
    }

    /**
     * 列出所有活跃会话
     */
    public Set<String> listSessions() {
        return sessionHistories.keySet();
    }

    /**
     * 将会话历史导出为 Markdown 字符串
     */
    public String exportMarkdown(String sessionId) {
        SessionMeta meta = sessionMetas.get(sessionId);
        Deque<Message> history = sessionHistories.get(sessionId);

        StringBuilder sb = new StringBuilder();
        String title = meta != null ? meta.title : "会话导出";
        sb.append("# ").append(title).append("\n\n");
        if (meta != null) {
            sb.append("_创建时间: ").append(meta.createdAt)
              .append("  ·  最后更新: ").append(meta.updatedAt).append("_\n\n");
            sb.append("---\n\n");
        }
        if (history != null) {
            for (Message msg : history) {
                String text = msg.getText();
                if (text == null || text.isEmpty()) continue;
                if (msg instanceof UserMessage) {
                    sb.append("**User**\n\n").append(text).append("\n\n---\n\n");
                } else {
                    sb.append("**Assistant**\n\n").append(text).append("\n\n---\n\n");
                }
            }
        }
        return sb.toString();
    }

    /**
     * 获取会话消息数量
     */
    public int getMessageCount(String sessionId) {
        Deque<Message> history = sessionHistories.get(sessionId);
        return history == null ? 0 : history.size();
    }

    private void append(String sessionId, Message message) {
        Deque<Message> history = getHistory(sessionId);
        history.addLast(message);

        // 更新元数据
        SessionMeta meta = sessionMetas.computeIfAbsent(sessionId, SessionMeta::new);
        meta.updatedAt = LocalDateTime.now().format(FMT);
        meta.messageCount = history.size();
        // 用第一条用户消息作为会话标题
        if (message instanceof UserMessage && meta.title.equals("新会话")) {
            String text = message.getText();
            meta.title = text.length() > 30 ? text.substring(0, 30) + "…" : text;
        }

        // 剪枝：超过限制时删除最早的一对消息（user + assistant）
        while (history.size() > historyLimit * 2) {
            history.pollFirst(); // 删 user
            if (!history.isEmpty()) {
                history.pollFirst(); // 删 assistant
            }
        }

        log.debug("会话 {} 历史长度: {}", sessionId, history.size());

        // 持久化到磁盘
        save(sessionId);
    }
}
