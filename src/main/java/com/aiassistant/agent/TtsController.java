package com.aiassistant.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 语音合成接口 —— DashScope CosyVoice WebSocket TTS
 *
 * POST /api/tts  { "text": "..." }  → 返回 audio/mpeg
 *
 * 配置项（application.yml）：
 *   A.tts-model: cosyvoice-v3-flash
 *   A.tts-voice: longanyang
 */
@Slf4j
@RestController
@RequestMapping("/api")
public class TtsController {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String WS_URL   = "wss://dashscope.aliyuncs.com/api-ws/v1/inference";
    private static final int TIMEOUT_SEC = 60;
    private static final int MAX_CHARS   = 2000; // 单次最多合成字符数

    @Value("${spring.ai.openai.api-key:}")
    private String apiKey;

    @Value("${A.tts-model:cosyvoice-v3-flash}")
    private String ttsModel;

    @Value("${A.tts-voice:longanyang}")
    private String ttsVoice;

    @PostMapping("/tts")
    public ResponseEntity<byte[]> synthesize(@RequestBody Map<String, String> body) {
        String text = body.getOrDefault("text", "").trim();
        if (text.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        if (apiKey.isBlank()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        // 截断过长文本
        if (text.length() > MAX_CHARS) {
            text = text.substring(0, MAX_CHARS);
        }

        try {
            log.info("[TTS] 合成: {} chars  model={}  voice={}", text.length(), ttsModel, ttsVoice);
            byte[] audio = runTts(text);
            log.info("[TTS] 完成: {} bytes", audio.length);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("audio/mpeg"))
                    .body(audio);
        } catch (Exception e) {
            log.error("[TTS] 失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    private byte[] runTts(String text) throws Exception {
        CountDownLatch              latch    = new CountDownLatch(1);
        List<byte[]>                chunks   = new ArrayList<>();
        AtomicReference<Throwable>  error    = new AtomicReference<>();
        StringBuilder               msgBuf   = new StringBuilder();
        String                      taskId   = UUID.randomUUID().toString();
        AtomicReference<Boolean>    started  = new AtomicReference<>(false);

        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket ws) {
                log.debug("[TTS] WebSocket 已连接");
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
                    JsonNode msg    = MAPPER.readTree(raw);
                    String   action = msg.path("header").path("event").asText("");
                    log.debug("[TTS] event: {}", action);
                    switch (action) {
                        case "task-started" -> started.set(true);
                        case "task-finished" -> latch.countDown();
                        case "task-failed" -> {
                            error.set(new RuntimeException("TTS 失败: " + raw));
                            latch.countDown();
                        }
                    }
                } catch (Exception e) {
                    log.warn("[TTS] 解析消息失败: {}", raw, e);
                }
                return null;
            }

            @Override
            public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
                // 音频二进制帧，累积
                byte[] bytes = new byte[data.remaining()];
                data.get(bytes);
                synchronized (chunks) { chunks.add(bytes); }
                ws.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                log.debug("[TTS] WebSocket 关闭: {} {}", statusCode, reason);
                latch.countDown();
                return null;
            }

            @Override
            public void onError(WebSocket ws, Throwable t) {
                log.error("[TTS] WebSocket 错误", t);
                error.set(t);
                latch.countDown();
            }
        };

        // 建立连接
        WebSocket ws = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .header("Authorization", "Bearer " + apiKey)
                .buildAsync(URI.create(WS_URL), listener)
                .get(10, TimeUnit.SECONDS);

        try {
            // 1. run-task
            ObjectNode runTask = MAPPER.createObjectNode();
            ObjectNode header  = runTask.putObject("header");
            header.put("action", "run-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");
            ObjectNode payload = runTask.putObject("payload");
            payload.put("task_group", "audio");
            payload.put("task", "tts");
            payload.put("function", "SpeechSynthesizer");
            payload.put("model", ttsModel);
            ObjectNode params = payload.putObject("parameters");
            params.put("text_type", "PlainText");
            params.put("voice", ttsVoice);
            params.put("format", "mp3");
            params.put("sample_rate", 22050);
            payload.putObject("input");
            send(ws, runTask);

            // 等待 task-started
            long deadline = System.currentTimeMillis() + 5000;
            while (!started.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }

            // 2. continue-task（发送文本）
            ObjectNode continueTask = MAPPER.createObjectNode();
            ObjectNode ch = continueTask.putObject("header");
            ch.put("action", "continue-task");
            ch.put("task_id", taskId);
            ch.put("streaming", "duplex");
            continueTask.putObject("payload").putObject("input").put("text", text);
            send(ws, continueTask);

            // 3. finish-task
            ObjectNode finishTask = MAPPER.createObjectNode();
            ObjectNode fh = finishTask.putObject("header");
            fh.put("action", "finish-task");
            fh.put("task_id", taskId);
            fh.put("streaming", "duplex");
            finishTask.putObject("payload").putObject("input");
            send(ws, finishTask);

            // 4. 等待所有音频
            boolean ok = latch.await(TIMEOUT_SEC, TimeUnit.SECONDS);
            if (!ok)             throw new RuntimeException("TTS 超时（>" + TIMEOUT_SEC + "s）");
            if (error.get() != null) throw new RuntimeException(error.get().getMessage(), error.get());

            // 合并所有音频块
            int total = chunks.stream().mapToInt(b -> b.length).sum();
            byte[] result = new byte[total];
            int pos = 0;
            for (byte[] chunk : chunks) {
                System.arraycopy(chunk, 0, result, pos, chunk.length);
                pos += chunk.length;
            }
            return result;

        } finally {
            try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "done"); } catch (Exception ignored) {}
        }
    }

    private static void send(WebSocket ws, ObjectNode node) throws Exception {
        ws.sendText(MAPPER.writeValueAsString(node), true).get(5, TimeUnit.SECONDS);
    }
}