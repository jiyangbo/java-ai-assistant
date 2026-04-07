package com.aiassistant.agent;

import com.aiassistant.session.SessionManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * REST API —— 暴露 Agent 能力给外部调用
 * <p>
 * 接口列表：
 * POST   /api/chat               同步对话
 * POST   /api/chat/stream        SSE 流式对话（支持多模态）
 * POST   /api/upload             文件上传（存到 workspace/uploads/）
 * POST   /api/session/{id}/confirm  人工确认响应
 * DELETE /api/session/{id}       清空会话
 * GET    /api/sessions           会话列表
 * GET    /api/session/{id}/history 会话历史
 * GET    /api/health             健康检查
 * <p>
 * SSE 事件类型：
 * session              —— 会话 ID（流开始时立即发送）
 * token                —— 逐字输出的文本 token（JSON 编码）
 * tool_start           —— 工具开始执行 {"tool":"exec","summary":"ls -la"}
 * tool_progress        —— 工具中间进度 {"tool":"html2pptx","summary":"幻灯片 2/5 写入完成"}
 * tool_done            —— 工具执行完成 {"tool":"exec","summary":"3 files..."}
 * confirmation_required—— 需要用户确认  {"tool":"exec","description":"rm -rf ..."}
 * done                 —— 流结束
 * error                —— 错误信息
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AgentController {

    private final AgentEngine agentEngine;
    private final SessionManager sessionManager;
    private final ToolEventBus toolEventBus;
    private final ConfirmationGate confirmationGate;
    private final FileRegistry fileRegistry;

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 解析消息中的 @mcp:名称 和 @skill:名称 注解（支持中文、字母数字、连字符、下划线、点） */
    private static final Pattern ANNOTATION_PATTERN =
            Pattern.compile("@(mcp|skill):([\\w\\-.\\u4e00-\\u9fff\\u3400-\\u4dbf]+)");

    // 活跃任务跟踪：支持取消正在运行的任务
    private final java.util.concurrent.ConcurrentHashMap<String, Disposable> activeSubs = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, SseEmitter> activeEmitters = new java.util.concurrent.ConcurrentHashMap<>();

    // ── 请求/响应结构 ─────────────────────────────────────────

    record ChatRequest(
            String message,
            String sessionId,     // 可选，不传则自动生成
            String imageBase64,   // 可选，Base64 编码的图片（多模态）
            String imageMimeType  // 可选，如 "image/jpeg"（多模态）
    ) {
    }

    record ChatResponse(String reply, String sessionId) {
    }

    // ── 同步接口 ──────────────────────────────────────────────

    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(@RequestBody ChatRequest req) {
        String sessionId = resolveSessionId(req.sessionId());
        String reply = agentEngine.chat(sessionId, req.message());
        return ResponseEntity.ok(new ChatResponse(reply, sessionId));
    }

    // ── SSE 流式接口 ──────────────────────────────────────────

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody ChatRequest req) {
        String sessionId = resolveSessionId(req.sessionId());

        // 解析 @mcp:xxx / @skill:xxx 注解，提取后从消息中移除
        String rawMessage = req.message() != null ? req.message() : "";
        String mcpServerId = null;
        String skillHint   = null;
        Matcher am = ANNOTATION_PATTERN.matcher(rawMessage);
        StringBuffer cleanBuf = new StringBuffer();
        while (am.find()) {
            String aType = am.group(1), aVal = am.group(2);
            if ("mcp".equals(aType)) {
                if (mcpServerId == null) mcpServerId = aVal;
                else log.warn("[{}] 忽略多余的 @mcp 注解: {}", sessionId, aVal);
            } else {
                if (skillHint == null) skillHint = aVal;
                else log.warn("[{}] 忽略多余的 @skill 注解: {}", sessionId, aVal);
            }
            am.appendReplacement(cleanBuf, "");
        }
        am.appendTail(cleanBuf);
        final String cleanMessage  = cleanBuf.toString().trim();
        final String finalMcpId    = mcpServerId;
        final String finalSkillHint = skillHint;
        if (mcpServerId != null)  log.info("[{}] @mcp限定: {}", sessionId, mcpServerId);
        if (skillHint   != null)  log.info("[{}] @skill注入: {}", sessionId, skillHint);
        // 0L = 无超时；配合 spring.mvc.async.request-timeout=-1，长任务（PPTX 等）不被强制断开
        SseEmitter emitter = new SseEmitter(0L);

        AtomicReference<Disposable> subRef = new AtomicReference<>();

        // 注册活跃 emitter，用于取消接口主动完成 SSE
        activeEmitters.put(sessionId, emitter);

        // 客户端断开 / 超时：注销事件总线 + 取消 Flux 订阅，停止后台 Agent 运行
        Runnable cleanup = () -> {
            toolEventBus.unregister(sessionId);
            activeSubs.remove(sessionId);
            activeEmitters.remove(sessionId);
            Disposable d = subRef.get();
            if (d != null && !d.isDisposed()) d.dispose();
        };
        emitter.onTimeout(() -> {
            log.warn("[SSE] 连接超时，取消任务 session={}", sessionId);
            cleanup.run();
        });
        emitter.onError(t -> cleanup.run());

        // 注册工具事件 sink：将 ToolEventBus 事件转为 SSE 推送
        toolEventBus.register(sessionId, event -> {
            try {
                String eventName = switch (event.phase()) {
                    case "start"   -> "tool_start";
                    case "done"    -> "tool_done";
                    case "think"   -> "tool_think";
                    case "confirm" -> "confirmation_required";
                    case "file_ready" -> "file_ready";
                    case "progress"   -> "tool_progress";
                    default -> "tool_event";
                };
                Object payload;
                if (event.isFileReady()) {
                    // file_ready 携带完整文件信息，前端直接渲染下载卡片
                    payload = Map.of(
                            "tool", event.tool(),
                            "token", event.fileToken(),
                            "fileName", event.fileName(),
                            "fileType", event.fileType(),
                            "previewUrl", "/api/file/" + event.fileToken(),
                            "downloadUrl", "/api/file/" + event.fileToken() + "?dl=1"
                    );
                } else if ("done".equals(event.phase())) {
                    // tool_done 携带耗时
                    payload = Map.of(
                            "tool", event.tool(),
                            "summary", event.summary(),
                            "durationMs", event.durationMs()
                    );
                } else {
                    payload = Map.of("tool", event.tool(), "summary", event.summary());
                }
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException e) {
                log.warn("[SSE] 工具事件推送失败 session={}: {}", sessionId, e.getMessage());
            }
        });

        executor.submit(() -> {
            try {
                emitter.send(SseEmitter.event()
                        .name("session")
                        .data(Map.of("sessionId", sessionId)));
            } catch (IOException e) {
                cleanup.run();
                emitter.completeWithError(e);
                return;
            }

            CountDownLatch latch = new CountDownLatch(1);

            // subscribe() 替代 blockLast()，使 dispose() 可以真正取消订阅
            Disposable sub = agentEngine.streamChat(sessionId, cleanMessage, req.imageBase64(), req.imageMimeType(), finalMcpId, finalSkillHint)
                    .doOnNext(token -> {
                        try {
                            emitter.send(SseEmitter.event().name("token").data(jsonEncode(token)));
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    })
                    .doOnComplete(() -> {
                        toolEventBus.unregister(sessionId);
                        activeSubs.remove(sessionId);
                        activeEmitters.remove(sessionId);
                        try {
                            emitter.send(SseEmitter.event().name("done").data(""));
                            emitter.complete();
                        } catch (IOException e) {
                            emitter.completeWithError(e);
                        }
                        latch.countDown();
                    })
                    .doOnError(error -> {
                        toolEventBus.unregister(sessionId);
                        activeSubs.remove(sessionId);
                        activeEmitters.remove(sessionId);
                        try {
                            emitter.send(SseEmitter.event().name("error").data(error.getMessage()));
                        } catch (IOException ignored) {
                        }
                        emitter.completeWithError(error);
                        latch.countDown();
                    })
                    .subscribe();

            subRef.set(sub);
            activeSubs.put(sessionId, sub);

            try {
                latch.await();
            } catch (InterruptedException e) {
                log.warn("[SSE] 任务被中断 session={}", sessionId);
                Thread.currentThread().interrupt();
                cleanup.run();
            }
        });

        return emitter;
    }

    // ── 取消正在运行的任务 ────────────────────────────────────

    /**
     * 中断当前 session 正在执行的流式任务。
     * 前端"停止生成"按钮调用此接口。
     */
    @DeleteMapping("/session/{sessionId}/task")
    public ResponseEntity<Map<String, Object>> cancelTask(@PathVariable("sessionId") String sessionId) {
        toolEventBus.unregister(sessionId);
        Disposable sub = activeSubs.remove(sessionId);
        SseEmitter emitter = activeEmitters.remove(sessionId);

        if (sub != null && !sub.isDisposed()) {
            sub.dispose();
            log.info("[Cancel] 任务已取消 session={}", sessionId);
        }
        if (emitter != null) {
            try {
                emitter.send(SseEmitter.event().name("cancelled").data("任务已被用户中断"));
                emitter.complete();
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(Map.of("sessionId", sessionId, "cancelled", true));
    }

    // ── 会话导出 ──────────────────────────────────────────────

    /**
     * 将会话历史导出为 Markdown 文件并下载。
     */
    @GetMapping("/session/{sessionId}/export")
    public ResponseEntity<byte[]> exportSession(@PathVariable("sessionId") String sessionId) {
        String markdown = sessionManager.exportMarkdown(sessionId);
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);

        String title = sessionManager.listSessionMetas().stream()
                .filter(m -> m.sessionId.equals(sessionId))
                .findFirst()
                .map(m -> m.title)
                .orElse(sessionId);
        String filename = title.replaceAll("[^\\w\\u4e00-\\u9fa5._-]", "_") + ".md";

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/markdown; charset=utf-8")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(filename, StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(bytes);
    }

    // ── 人工确认接口 ──────────────────────────────────────────

    /**
     * 用户通过前端"允许/拒绝"按钮后，前端调用此接口提交确认结果。
     * 这会唤醒 ConfirmationGate 中阻塞的工具调用线程。
     */
    @PostMapping("/session/{sessionId}/confirm")
    public ResponseEntity<Map<String, Object>> confirmTool(
            @PathVariable("sessionId") String sessionId,
            @RequestBody Map<String, Boolean> body) {
        boolean confirmed = Boolean.TRUE.equals(body.get("confirmed"));
        boolean ok = confirmationGate.respond(sessionId, confirmed);
        return ResponseEntity.ok(Map.of(
                "sessionId", sessionId,
                "confirmed", confirmed,
                "ok", ok));
    }

    // ── 文件上传接口 ──────────────────────────────────────────

    /**
     * 上传文件到 workspace/uploads/{sessionId}/ 目录。
     * AI 可通过 readFile(path) 工具读取上传的文件。
     * 返回文件的绝对路径，前端将其注入到消息中。
     */
    @PostMapping("/upload")
    public ResponseEntity<Map<String, Object>> uploadFile(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sessionId", required = false) String sessionId) {
        String sid = resolveSessionId(sessionId);
        try {
            String originalName = file.getOriginalFilename();
            if (originalName == null || originalName.isBlank()) {
                originalName = "upload_" + System.currentTimeMillis();
            }
            // 安全化文件名，防止路径穿越
            String safeName = Paths.get(originalName).getFileName().toString()
                    .replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]", "_");

            Path uploadDir = Paths.get(workspaceDir, "uploads", sid);
            Files.createDirectories(uploadDir);
            Path filePath = uploadDir.resolve(safeName);
            file.transferTo(filePath.toFile());

            log.info("[Upload] session={} file={} size={}", sid, filePath, file.getSize());
            return ResponseEntity.ok(Map.of(
                    "path", filePath.toAbsolutePath().toString(),
                    "name", safeName,
                    "size", file.getSize(),
                    "sessionId", sid));
        } catch (IOException e) {
            log.error("[Upload] 上传失败 session={}: {}", sid, e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Upload failed: " + e.getMessage()));
        }
    }

    // ── 会话管理接口 ──────────────────────────────────────────

    @PutMapping("/session/{sessionId}/title")
    public ResponseEntity<Map<String, Object>> renameSession(
            @PathVariable("sessionId") String sessionId,
            @RequestBody Map<String, String> body) {
        String title = body.get("title");
        if (title == null || title.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "title is required"));
        }
        boolean ok = sessionManager.renameSession(sessionId, title.trim());
        if (!ok) return ResponseEntity.notFound().<Map<String, Object>>build();
        return ResponseEntity.ok(Map.of("sessionId", sessionId, "title", title.trim()));
    }

    @DeleteMapping("/session/{sessionId}")
    public ResponseEntity<Map<String, String>> clearSession(@PathVariable("sessionId") String sessionId) {
        agentEngine.clearSession(sessionId);
        return ResponseEntity.ok(Map.of("status", "cleared", "sessionId", sessionId));
    }

    @GetMapping("/sessions")
    public ResponseEntity<List<SessionManager.SessionMeta>> listSessions() {
        return ResponseEntity.ok(sessionManager.listSessionMetas());
    }

    @GetMapping("/session/{sessionId}/history")
    public ResponseEntity<List<Map<String, String>>> getSessionHistory(
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(sessionManager.getHistorySummary(sessionId));
    }

    // ── 文件预览 / 下载 ───────────────────────────────────────

    private static final Map<String, String> MIME_MAP = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("md", "text/plain; charset=utf-8"),
            Map.entry("csv", "text/csv; charset=utf-8"),
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("xml", "text/xml; charset=utf-8"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("doc", "application/msword"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("zip", "application/zip")
    );

    private static final java.util.Set<String> INLINE_TYPES = java.util.Set.of(
            "pdf", "png", "jpg", "jpeg", "gif", "webp", "svg", "txt", "md", "csv", "html", "xml", "json", "log"
    );

    /**
     * 通过 token 预览或下载文件。
     * ?dl=1  强制下载（attachment）；否则可预览的格式使用 inline。
     */
    @GetMapping("/file/{token}")
    public ResponseEntity<Resource> serveFile(
            @PathVariable("token") String token,
            @RequestParam(value = "dl", defaultValue = "0") String forceDownload) {
        Path path = fileRegistry.resolve(token).orElse(null);
        if (path == null || !Files.exists(path)) {
            return ResponseEntity.notFound().build();
        }
        String fileName = path.getFileName().toString();
        String ext = extension(fileName).toLowerCase();
        String mime = MIME_MAP.getOrDefault(ext, "application/octet-stream");

        boolean inline = INLINE_TYPES.contains(ext) && !"1".equals(forceDownload);
        ContentDisposition cd = inline
                ? ContentDisposition.inline().filename(fileName, StandardCharsets.UTF_8).build()
                : ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(mime));
        headers.setContentDisposition(cd);

        log.info("[File] token={} file={} inline={}", token, path, inline);
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(path));
    }

    private static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1);
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    // ── 工具方法 ─────────────────────────────────────────────

    private String resolveSessionId(String sessionId) {
        return (sessionId != null && !sessionId.isBlank()) ? sessionId : UUID.randomUUID().toString();
    }

    /**
     * 将 token 编码为 JSON 字符串，确保换行等特殊字符单行传输
     */
    private static String jsonEncode(String s) {
        return "\"" + s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                + "\"";
    }
}
