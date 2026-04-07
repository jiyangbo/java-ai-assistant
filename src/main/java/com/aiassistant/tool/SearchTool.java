package com.aiassistant.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aiassistant.agent.SettingsManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 网页搜索工具 —— 多引擎策略，按优先级自动降级
 *
 * 优先级：博查AI → 秘塔搜索 → DuckDuckGo（HTML 抓取，无需 Key）
 *
 * 配置项（application.yml）：
 *   A.search.bocha-api-key   — 博查 API Key（open.bochaai.com 注册）
 *   A.search.metaso-api-key  — 秘塔 API Key（metaso.cn 注册，¥0.03/次）
 * 任一 Key 为空则跳过该引擎，自动降级到下一个。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchTool {

    private final SettingsManager settingsManager;

    @Value("${A.search.bocha-api-key:}")
    private String bochaApiKey;

    @Value("${A.search.metaso-api-key:}")
    private String metasoApiKey;

    private static final String BOCHA_URL  = "https://api.bochaai.com/v1/web-search";
    private static final String METASO_URL = "https://metaso.cn/api/open/search/v2";
    private static final String DDG_URL    = "https://html.duckduckgo.com/html/?q=";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Tool(description = """
            Search the web and return a list of results (title, URL, snippet).
            Use this to find information, news, documentation, or any recent events.
            Supports Chinese content well. Returns up to maxResults entries.
            Tip: be specific in your query for better results.
            """)
    public String webSearch(
            @ToolParam(description = "Search query") String query,
            @ToolParam(description = "Maximum number of results (default 8, max 20)", required = false) Integer maxResults
    ) {
        int limit = (maxResults != null && maxResults > 0) ? Math.min(maxResults, 20) : 8;
        log.info("[SearchTool] query={} limit={}", query, limit);

        String bochaKey = settingsManager.getString("bocha-api-key", bochaApiKey);
        String metasoKey = settingsManager.getString("metaso-api-key", metasoApiKey);

        // 按优先级尝试各引擎
        if (!bochaKey.isBlank()) {
            try {
                return searchBocha(query, limit, bochaKey);
            } catch (Exception e) {
                log.warn("[SearchTool] 博查搜索失败，降级: {}", e.getMessage());
            }
        }
        if (!metasoKey.isBlank()) {
            try {
                return searchMetaso(query, limit, metasoKey);
            } catch (Exception e) {
                log.warn("[SearchTool] 秘塔搜索失败，降级: {}", e.getMessage());
            }
        }
        return searchDuckDuckGo(query, limit);
    }

    // ── 博查AI ────────────────────────────────────────────────────────

    private String searchBocha(String query, int limit, String bochaKey) throws Exception {
        String body = MAPPER.writeValueAsString(java.util.Map.of(
                "query",    query,
                "count",    limit,
                "raw_json", true
        ));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(BOCHA_URL))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bochaKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(20))
                .build();

        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new RuntimeException("HTTP " + res.statusCode() + ": " + res.body());
        }

        JsonNode root = MAPPER.readTree(res.body());
        JsonNode webPages = root.path("data").path("webPages").path("value");
        if (!webPages.isArray() || webPages.isEmpty()) {
            return "No results found for: \"" + query + "\"";
        }

        List<String> results = new ArrayList<>();
        for (JsonNode item : webPages) {
            if (results.size() >= limit) break;
            String title   = item.path("name").asText("").trim();
            String url     = item.path("url").asText("").trim();
            String snippet = item.path("snippet").asText("").trim();
            if (title.isEmpty()) continue;
            results.add(String.format("[%d] %s\n    %s\n    %s", results.size() + 1, title, url, snippet));
        }

        log.info("[SearchTool] 博查搜索返回 {} 条", results.size());
        return "搜索结果（博查AI）：\"" + query + "\"\n\n" + String.join("\n\n", results);
    }

    // ── 秘塔搜索 ──────────────────────────────────────────────────────

    private String searchMetaso(String query, int limit, String metasoKey) throws Exception {
        String body = MAPPER.writeValueAsString(java.util.Map.of(
                "q",    query,
                "size", limit,
                "mode", "simple"
        ));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(METASO_URL))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + metasoKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(20))
                .build();

        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new RuntimeException("HTTP " + res.statusCode() + ": " + res.body());
        }

        JsonNode root = MAPPER.readTree(res.body());
        JsonNode items = root.path("data").path("items");
        if (!items.isArray() || items.isEmpty()) {
            return "No results found for: \"" + query + "\"";
        }

        List<String> results = new ArrayList<>();
        for (JsonNode item : items) {
            if (results.size() >= limit) break;
            String title   = item.path("title").asText("").trim();
            String url     = item.path("url").asText("").trim();
            String snippet = item.path("summary").asText(item.path("content").asText("")).trim();
            if (snippet.length() > 200) snippet = snippet.substring(0, 200) + "…";
            if (title.isEmpty()) continue;
            results.add(String.format("[%d] %s\n    %s\n    %s", results.size() + 1, title, url, snippet));
        }

        log.info("[SearchTool] 秘塔搜索返回 {} 条", results.size());
        return "搜索结果（秘塔）：\"" + query + "\"\n\n" + String.join("\n\n", results);
    }

    // ── DuckDuckGo HTML 抓取（兜底）────────────────────────────────────

    private String searchDuckDuckGo(String query, int limit) {
        try {
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            Document doc = Jsoup.connect(DDG_URL + encoded)
                    .userAgent(UA)
                    .timeout(15_000)
                    .get();

            List<String> results = new ArrayList<>();
            Elements items = doc.select(".result");
            for (Element item : items) {
                if (results.size() >= limit) break;
                Element titleEl   = item.selectFirst(".result__a");
                Element snippetEl = item.selectFirst(".result__snippet");
                Element urlEl     = item.selectFirst(".result__url");
                if (titleEl == null) continue;
                String title   = titleEl.text().trim();
                String snippet = snippetEl != null ? snippetEl.text().trim() : "";
                String link    = urlEl     != null ? urlEl.text().trim()     : titleEl.absUrl("href");
                if (title.isEmpty()) continue;
                results.add(String.format("[%d] %s\n    %s\n    %s", results.size() + 1, title, link, snippet));
            }

            if (results.isEmpty()) {
                return "No results found for: \"" + query + "\". Try rephrasing the query.";
            }
            log.info("[SearchTool] DuckDuckGo 返回 {} 条", results.size());
            return "搜索结果（DuckDuckGo）：\"" + query + "\"\n\n" + String.join("\n\n", results);

        } catch (Exception e) {
            log.error("[SearchTool] DuckDuckGo 失败: {}", e.getMessage());
            return "ERROR: All search engines failed. Last error: " + e.getMessage();
        }
    }
}