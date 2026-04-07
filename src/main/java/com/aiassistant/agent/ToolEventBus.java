package com.aiassistant.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 工具调用事件总线 —— 将工具执行事件实时推送到对应 SSE 会话
 *
 * 事件 phase 约定：
 *   "start"      —— 工具开始执行
 *   "done"       —— 工具执行完成
 *   "confirm"    —— 需要用户确认
 *   "file_ready" —— 文件/图表已生成，携带下载信息（前端直接渲染卡片）
 */
@Slf4j
@Component
public class ToolEventBus {

    /**
     * @param fileToken  非 null 时表示这是一个 file_ready 事件，值为 /api/file/{token}
     * @param fileName   原始文件名，用于卡片显示
     * @param fileType   "download"（PPT/Word/Excel 等二进制）或 "preview"（HTML/图片可在线查看）
     * @param durationMs 工具执行耗时（毫秒），done 事件时有效，其余为 0
     */
    public record ToolEvent(String tool, String phase, String summary,
                            String fileToken, String fileName, String fileType,
                            long durationMs) {

        /** 普通工具事件（无文件附件）*/
        public ToolEvent(String tool, String phase, String summary) {
            this(tool, phase, summary, null, null, null, 0L);
        }

        /** 普通工具事件（含耗时，用于 done 事件）*/
        public ToolEvent(String tool, String phase, String summary, long durationMs) {
            this(tool, phase, summary, null, null, null, durationMs);
        }

        /** 文件就绪事件 */
        public static ToolEvent fileReady(String tool, String token, String fileName, String fileType) {
            return new ToolEvent(tool, "file_ready", "文件已生成: " + fileName,
                    token, fileName, fileType, 0L);
        }

        /** 中间进度事件（长耗时工具使用） */
        public static ToolEvent progress(String tool, String message) {
            return new ToolEvent(tool, "progress", message, null, null, null, 0L);
        }

        public boolean isFileReady() {
            return "file_ready".equals(phase) && fileToken != null;
        }
    }

    private final ConcurrentHashMap<String, Consumer<ToolEvent>> sinks = new ConcurrentHashMap<>();

    public void register(String sessionId, Consumer<ToolEvent> sink) {
        sinks.put(sessionId, sink);
    }

    public void unregister(String sessionId) {
        sinks.remove(sessionId);
    }

    public void emit(String sessionId, ToolEvent event) {
        if (sessionId == null) return;
        Consumer<ToolEvent> sink = sinks.get(sessionId);
        if (sink != null) {
            try {
                sink.accept(event);
            } catch (Exception e) {
                log.warn("[ToolEventBus] 推送事件失败 session={}: {}", sessionId, e.getMessage());
            }
        }
    }

    public void emit(ToolEvent event) {
        emit(SessionContext.get(), event);
    }
}
