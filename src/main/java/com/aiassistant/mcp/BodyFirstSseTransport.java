package com.aiassistant.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * 兼容 DashScope 等 "endpoint-only SSE" 服务端的自定义 MCP Transport。
 *
 * <p>标准 MCP SSE 协议期望：
 *   SSE 连接保持全程 → POST 请求 → 响应通过 SSE 通道回来
 *
 * <p>DashScope 实际行为：
 *   SSE 连接只发一次 endpoint 事件就关闭 → POST 请求 → 响应在 HTTP Response Body 里
 *
 * <p>本 Transport 在 sendMessage 中同时处理两种响应来源：
 *   1. 读取 POST 的 HTTP Response Body（主路径，针对 DashScope）
 *   2. 如果 Body 为空，等待 SSE 通道（标准路径，向下兼容）
 */
@Slf4j
public class BodyFirstSseTransport implements McpClientTransport {


    private final String sseUrl;
    private final Map<String, String> requestHeaders;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 从 SSE endpoint 事件解析到的消息端点 URL（可能是相对路径） */
    private final AtomicReference<String> messageEndpointRef = new AtomicReference<>();
    /** 等待 endpoint 事件 */
    private final CountDownLatch endpointLatch = new CountDownLatch(1);
    /** SSE 连接是否已出错（关闭前是否收到 endpoint） */
    private final AtomicBoolean endpointReceived = new AtomicBoolean(false);

    /** session handler（McpClientSession 通过 connect() 注入，用于投递收到的消息） */
    private volatile Function<Mono<McpSchema.JSONRPCMessage>,
            Mono<McpSchema.JSONRPCMessage>> sessionHandler;

    /** transport 是否已关闭，关闭后不再投递消息（防止旧 transport 向新 session 投递过期响应） */
    private volatile boolean closed = false;

    public BodyFirstSseTransport(String sseUrl, Map<String, String> requestHeaders) {
        this.sseUrl  = sseUrl;
        this.requestHeaders = requestHeaders;
    }

    // ── McpClientTransport ────────────────────────────────────────────────────

    /**
     * 连接 SSE 端点，读取 endpoint 事件后即可进入就绪状态。
     * SSE 连接关闭（正常或异常）均不影响后续 sendMessage。
     */
    @Override
    public Mono<Void> connect(
            Function<Mono<McpSchema.JSONRPCMessage>,
                     Mono<McpSchema.JSONRPCMessage>> handler) {
        this.sessionHandler = handler;

        CompletableFuture<Void> future = new CompletableFuture<>();

        Thread.ofVirtual().start(() -> {
            try {
                readSseEndpoint();
                // endpoint 事件收到了（或连接已关闭），都算 connect 完成
                future.complete(null);
            } catch (Exception e) {
                if (endpointReceived.get()) {
                    // 已收到 endpoint，连接关闭是正常行为
                    log.debug("[BodyFirstTransport] SSE 已关闭（endpoint 已接收）: {}", e.getMessage());
                    future.complete(null);
                } else {
                    log.error("[BodyFirstTransport] SSE 连接失败（未收到 endpoint）: {}", e.getMessage());
                    future.completeExceptionally(e);
                }
            }
        });

        return Mono.fromFuture(future);
    }

    /**
     * 发送 MCP 消息。
     * <p>
     * 1. 等待 endpoint URL（最多 15 秒）
     * 2. POST JSON-RPC 请求到 endpoint
     * 3. 优先从 HTTP Response Body 读取响应（DashScope 模式）
     * 4. 若 Body 为空/非 JSON-RPC，忽略（等 SSE 通道响应，标准模式兜底）
     */
    @Override
    public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
        return Mono.fromCallable(() -> {
            // 1. 等待 endpoint URL
            if (!endpointLatch.await(15, TimeUnit.SECONDS)) {
                throw new RuntimeException("Timed out waiting for MCP message endpoint");
            }
            String endpointData = messageEndpointRef.get();
            if (endpointData == null) {
                throw new RuntimeException("No MCP message endpoint available");
            }

            // 2. 解析 endpoint 为完整 URL
            String resolvedUrl = resolveEndpoint(endpointData);
            // log.debug("[BodyFirstTransport] POST -> {}", resolvedUrl);

            // 3. 序列化请求体
            String requestBody = objectMapper.writeValueAsString(message);

            // 4. HTTP POST
            URL postUrl = new URL(resolvedUrl);
            HttpURLConnection conn = (HttpURLConnection) postUrl.openConnection();
            try {
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Accept", "application/json, text/event-stream");
                requestHeaders.forEach(conn::setRequestProperty);
                conn.setDoOutput(true);
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(30_000);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(requestBody.getBytes(StandardCharsets.UTF_8));
                }

                int status = conn.getResponseCode();
                // log.debug("[BodyFirstTransport] POST status={}", status);

                // 5. 读取响应体
                InputStream responseStream = status < 400
                        ? conn.getInputStream() : conn.getErrorStream();
                String responseBody = "";
                if (responseStream != null) {
                    responseBody = new String(responseStream.readAllBytes(), StandardCharsets.UTF_8);
                }

                if (status >= 400) {
                    log.error("[BodyFirstTransport] POST 失败 status={}, body={}", status, responseBody);
                    throw new RuntimeException("MCP POST failed: HTTP " + status + " - " + responseBody);
                }

                // 6. 尝试将响应体解析为 JSON-RPC 并投递给 session
                if (!responseBody.isBlank()) {
                    log.debug("[BodyFirstTransport] POST response body: {}",
                            responseBody.length() > 200
                                    ? responseBody.substring(0, 200) + "..." : responseBody);
                    tryDeliverResponse(responseBody);
                }
            } finally {
                conn.disconnect();
            }
            return (Void) null;
        }).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()).then();
    }

    @Override
    public Mono<Void> closeGracefully() {
        closed = true;
        return Mono.empty();
    }

    @Override
    public void close() {
        closed = true;
    }

    @Override
    public <T> T unmarshalFrom(Object data, TypeReference<T> typeRef) {
        return objectMapper.convertValue(data, typeRef);
    }

    // ── 内部方法 ──────────────────────────────────────────────────────────────

    /**
     * 用 URLConnection 读取 SSE 流，找到 endpoint 事件即停（容忍连接提前关闭）。
     */
    private void readSseEndpoint() throws Exception {
        log.debug("[BodyFirstTransport] 连接 SSE: {}", sseUrl);
        URL url = new URL(sseUrl);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Cache-Control", "no-cache");
            requestHeaders.forEach(conn::setRequestProperty);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.connect();

            int statusCode = conn.getResponseCode();
            log.debug("[BodyFirstTransport] SSE HTTP status={}, content-type={}",
                    statusCode, conn.getContentType());

            if (statusCode < 200 || statusCode >= 300) {
                InputStream err = conn.getErrorStream();
                String body = err != null
                        ? new String(err.readAllBytes(), StandardCharsets.UTF_8) : "";
                throw new RuntimeException("SSE 连接失败: HTTP " + statusCode + " - " + body);
            }

            // 逐行读取 SSE 事件
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {

                String currentEventType = "message";
                String line;

                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        currentEventType = line.substring(6).trim();

                    } else if (line.startsWith("data:")) {
                        String data = line.substring(5).trim();

                        if ("endpoint".equals(currentEventType)) {
                            log.info("[BodyFirstTransport] endpoint 事件: {}", data);
                            messageEndpointRef.set(data);
                            endpointReceived.set(true);
                            endpointLatch.countDown();
                        } else if ("message".equals(currentEventType)) {
                            // SSE 通道上收到了 JSON-RPC 响应（标准模式）
                            tryDeliverResponse(data);
                        }

                    } else if (line.isEmpty() && endpointReceived.get()) {
                        // 空行 = 事件结束，endpoint 已收，后续关闭可以接受
                    }
                }
            }
        } catch (java.io.IOException e) {
            // 连接关闭导致的 IOException 在 endpoint 已收到时是正常行为
            if (endpointReceived.get()) {
                log.debug("[BodyFirstTransport] SSE 连接关闭 (endpoint 已接收): {}", e.getMessage());
            } else {
                throw e;
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * 将 JSON-RPC 响应文本投递给 McpClientSession 的 handler，
     * 使 sendRequest 的 pending future 得以完成。
     */
    private void tryDeliverResponse(String json) {
        if (closed || sessionHandler == null || json == null || json.isBlank()) return;
        try {
            McpSchema.JSONRPCMessage msg = McpSchema.deserializeJsonRpcMessage(objectMapper, json);
            // log.debug("[BodyFirstTransport] 投递响应消息: {}", msg);
            sessionHandler.apply(Mono.just(msg)).subscribe(
                    null,
                    err -> log.error("[BodyFirstTransport] 投递响应时出错", err)
            );
        } catch (Exception e) {
            log.debug("[BodyFirstTransport] 响应体不是 JSON-RPC，忽略: {}", e.getMessage());
        }
    }

    /**
     * 将 endpoint 数据（可能是相对路径）解析为完整 URL。
     */
    private String resolveEndpoint(String endpointData) throws Exception {
        if (endpointData.startsWith("http://") || endpointData.startsWith("https://")) {
            return endpointData;
        }
        // 相对路径 → 基于 SSE URL 所在目录拼接
        URL base = new URL(sseUrl);
        String basePath = base.getPath();
        int lastSlash = basePath.lastIndexOf('/');
        String dir = lastSlash >= 0 ? basePath.substring(0, lastSlash + 1) : "/";
        String filePart = endpointData.startsWith("/") ? endpointData : dir + endpointData;
        int port = base.getPort();
        URL resolved = new URL(base.getProtocol(), base.getHost(), port, filePart);
        return resolved.toString();
    }
}
