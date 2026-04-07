package com.aiassistant.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 语音识别接口 —— DashScope qwen3-asr-flash-realtime（WebSocket 实时转写）
 * 使用 Java 11+ 内置 java.net.http.WebSocket，无需 DashScope SDK
 *
 * POST /api/asr  ← 前端发送 WAV 音频（16kHz, 单声道, 16-bit PCM）
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AsrController {

    private final SettingsManager settingsManager;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Value("${A.asr-model:qwen3-asr-flash-realtime}")
    private String asrModel;

    private static final String WS_URL    = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime";
    private static final int    CHUNK_SIZE  = 3200;  // 100ms @ 16kHz 16-bit mono
    private static final int    CHUNK_SLEEP = 80;
    private static final int    TIMEOUT_SEC = 30;

    @PostMapping("/asr")
    public ResponseEntity<Map<String, Object>> transcribe(
            @RequestParam("audio") MultipartFile audio) {

        String apiKey = settingsManager.getString("openai-api-key", "");
        if (apiKey.isBlank()) {
            return err("API Key 未配置，请在设置中填写");
        }

        try {
            byte[] wavBytes = audio.getBytes();
            // 跳过 WAV 头（44 字节），得到原始 PCM
            byte[] pcmBytes = wavBytes.length > 44
                    ? Arrays.copyOfRange(wavBytes, 44, wavBytes.length)
                    : wavBytes;

            log.info("[ASR] 收到音频: wav={} bytes  pcm={} bytes  model={}",
                    wavBytes.length, pcmBytes.length, asrModel);

            String text = runRealtime(apiKey, pcmBytes);
            log.info("[ASR] 识别结果: {}", text);
            return ResponseEntity.ok(Map.of("text", text));

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return err("请求被中断");
        } catch (Exception e) {
            log.error("[ASR] 识别失败", e);
            return err(e.getMessage());
        }
    }

    private String runRealtime(String apiKey, byte[] pcmBytes) throws Exception {
        CountDownLatch latch            = new CountDownLatch(1);
        AtomicReference<String>    result = new AtomicReference<>("");
        AtomicReference<Throwable> error  = new AtomicReference<>(null);
        StringBuilder              msgBuf  = new StringBuilder();

        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket ws) {
                log.debug("[ASR] WebSocket 已连接");
                ws.request(1);
            }

            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                msgBuf.append(data);
                ws.request(1);
                if (!last) return null;

                String raw = msgBuf.toString();
                msgBuf.setLength(0);
                try {
                    JsonNode msg  = MAPPER.readTree(raw);
                    String   type = msg.path("type").asText("");
                    log.debug("[ASR] event: {}", type);
                    switch (type) {
                        case "conversation.item.input_audio_transcription.completed" -> {
                            result.set(msg.path("transcript").asText(""));
                            latch.countDown();
                        }
                        case "conversation.item.input_audio_transcription.delta" ->
                            result.updateAndGet(s -> s + msg.path("delta").asText(""));
                        case "error" -> {
                            error.set(new RuntimeException(
                                    "ASR 错误: " + msg.path("error").path("message").asText(raw)));
                            latch.countDown();
                        }
                    }
                } catch (Exception e) {
                    log.warn("[ASR] 解析消息失败: {}", raw, e);
                }
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                log.debug("[ASR] WebSocket 关闭: {} {}", statusCode, reason);
                latch.countDown();
                return null;
            }

            @Override
            public void onError(WebSocket ws, Throwable t) {
                log.error("[ASR] WebSocket 错误", t);
                error.set(t);
                latch.countDown();
            }
        };

        // 建立连接
        WebSocket ws = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .header("Authorization", "Bearer " + apiKey)
                .buildAsync(URI.create(WS_URL + "?model=" + asrModel), listener)
                .get(10, TimeUnit.SECONDS);

        try {
            // 1. 配置 session：仅文字输出，PCM 16kHz，中文
            ObjectNode session = MAPPER.createObjectNode();
            session.put("type", "session.update");
            ObjectNode body = session.putObject("session");
            body.putArray("modalities").add("text");
            ObjectNode tx = body.putObject("input_audio_transcription");
            tx.put("model", asrModel);
            tx.put("language", "zh");
            tx.put("input_audio_format", "pcm");
            tx.put("input_sample_rate", 16000);
            send(ws, session);

            // 2. 分块发送 PCM
            for (int i = 0; i < pcmBytes.length; i += CHUNK_SIZE) {
                int end = Math.min(i + CHUNK_SIZE, pcmBytes.length);
                ObjectNode chunk = MAPPER.createObjectNode();
                chunk.put("type", "input_audio_buffer.append");
                chunk.put("audio", Base64.getEncoder().encodeToString(
                        Arrays.copyOfRange(pcmBytes, i, end)));
                send(ws, chunk);
                Thread.sleep(CHUNK_SLEEP);
            }

            // 3. 提交音频，触发识别（纯 ASR 模式不需要 response.create）
            send(ws, MAPPER.createObjectNode().put("type", "input_audio_buffer.commit"));

            // 4. 等待结果
            boolean ok = latch.await(TIMEOUT_SEC, TimeUnit.SECONDS);
            if (!ok)    throw new RuntimeException("ASR 超时（>" + TIMEOUT_SEC + "s）");
            if (error.get() != null) throw new RuntimeException(error.get().getMessage(), error.get());

            return result.get().trim();
        } finally {
            try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "done"); } catch (Exception ignored) {}
        }
    }

    private static void send(WebSocket ws, ObjectNode node) throws Exception {
        ws.sendText(MAPPER.writeValueAsString(node), true).get(5, TimeUnit.SECONDS);
    }

    private ResponseEntity<Map<String, Object>> err(String msg) {
        return ResponseEntity.ok(Map.of("error", msg));
    }
}