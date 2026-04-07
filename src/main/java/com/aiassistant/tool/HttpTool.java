package com.aiassistant.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * 高级 HTTP 客户端工具 —— 支持任意方法、自定义 headers、JSON/文本 body、Basic Auth。
 *
 * 使用场景（vs WebFetchTool）：
 *   - WebFetchTool：GET 静态网页，自动转 Markdown，适合信息抓取
 *   - HttpTool：REST API 调用、POST/PUT/DELETE、携带 Token、Webhook 推送
 */
@Slf4j
@Component
public class HttpTool {

    private static final int MAX_BODY_CHARS = 50_000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Tool(description = """
            Send an HTTP request and return the response (status + body).
            Supports any method: GET, POST, PUT, DELETE, PATCH.
            Use for REST APIs, webhooks, form-urlencoded submissions.

            Tips:
            - For JSON APIs: set headersJson={"Content-Type":"application/json"}, body=<json string>
            - For Bearer token: set headersJson={"Authorization":"Bearer <token>"}
            - For Basic Auth: use basicAuth="user:password" (auto-encodes to Base64)
            """)
    public String httpRequest(
            @ToolParam(description = "HTTP method: GET, POST, PUT, DELETE, PATCH, HEAD") String method,
            @ToolParam(description = "Full URL, including query string if needed") String url,
            @ToolParam(description = "Request body: JSON string or plain text. Omit for GET/DELETE.", required = false) String body,
            @ToolParam(description = "Request headers as JSON object. E.g. {\"Content-Type\":\"application/json\",\"Authorization\":\"Bearer tok\"}", required = false) String headersJson,
            @ToolParam(description = "Basic auth credentials as 'username:password'. Automatically Base64-encodes.", required = false) String basicAuth,
            @ToolParam(description = "Request timeout in seconds (default 30)", required = false) Integer timeoutSec
    ) {
        int timeout = (timeoutSec != null && timeoutSec > 0) ? timeoutSec : 30;
        log.info("[HttpTool] {} {}", method.toUpperCase(), url);

        try {
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeout));

            // ── headers ───────────────────────────────────────────
            if (headersJson != null && !headersJson.isBlank()) {
                Map<String, String> headers = MAPPER.readValue(headersJson, new TypeReference<>() {});
                headers.forEach(rb::header);
            }

            // ── basic auth ────────────────────────────────────────
            if (basicAuth != null && !basicAuth.isBlank()) {
                String encoded = Base64.getEncoder()
                        .encodeToString(basicAuth.getBytes(StandardCharsets.UTF_8));
                rb.header("Authorization", "Basic " + encoded);
            }

            // ── body + method ─────────────────────────────────────
            HttpRequest.BodyPublisher publisher = (body != null && !body.isBlank())
                    ? HttpRequest.BodyPublishers.ofString(body)
                    : HttpRequest.BodyPublishers.noBody();
            rb.method(method.toUpperCase(), publisher);

            HttpResponse<String> resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofString());

            // ── format response ───────────────────────────────────
            String responseBody = resp.body();
            boolean truncated = false;
            if (responseBody != null && responseBody.length() > MAX_BODY_CHARS) {
                responseBody = responseBody.substring(0, MAX_BODY_CHARS);
                truncated = true;
            }

            StringBuilder result = new StringBuilder();
            result.append("HTTP ").append(resp.statusCode()).append("\n");
            result.append("URL: ").append(resp.uri()).append("\n");
            resp.headers().firstValue("content-type").ifPresent(ct ->
                    result.append("Content-Type: ").append(ct).append("\n"));
            result.append("\n");
            result.append(responseBody != null ? responseBody : "(empty body)");
            if (truncated) result.append("\n\n[... response truncated at 50000 chars ...]");

            return result.toString();

        } catch (Exception e) {
            log.error("[HttpTool] {} {} failed", method, url, e);
            return "ERROR: " + e.getMessage();
        }
    }
}