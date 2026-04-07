package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.stream.Collectors;

/**
 * HTTP 抓取工具 —— 对应 OpenClaw 的 web_fetch 工具
 *
 * 功能：
 * - 直接 HTTP 请求抓取页面（静态 HTML）
 * - HTML → Markdown 转换（去掉脚本/样式，保留结构化内容）
 * - 防 SSRF：拒绝内网/本地地址
 */
@Slf4j
@Component
public class WebFetchTool {

    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_2) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";
    private static final int MAX_CHARS = 50_000;
    private static final int TIMEOUT_SECONDS = 15;

    // SSRF 防护：拒绝这些前缀
    private static final java.util.List<String> BLOCKED_HOSTS = java.util.List.of(
            "localhost", "127.", "10.", "192.168.", "172.16.", "169.254.",
            "::1", "0.0.0.0"
    );

    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS))
            .build();

    /**
     * 抓取网页并返回 Markdown 格式的内容
     */
    @Tool(description = """
            Fetch a web page and return its content as Markdown text.
            Use this for static pages, articles, documentation, and simple data pages.
            For JavaScript-heavy pages that need interaction, use the shell tool with playwright/puppeteer instead.
            Returns cleaned text content, removing scripts, styles, and navigation noise.
            Max 50,000 characters returned.
            """)
    public String fetchPage(
            @ToolParam(description = "Full URL to fetch (must be http:// or https://)") String url,
            @ToolParam(description = "CSS selector to extract specific element (optional, e.g. 'table', '.content', '#main')",
                    required = false) String selector
    ) {
        // 安全检查
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null) return "ERROR: Invalid URL: " + url;

            for (String blocked : BLOCKED_HOSTS) {
                if (host.startsWith(blocked) || host.equals("localhost")) {
                    return "ERROR: Blocked host for security reasons: " + host;
                }
            }

            if (!uri.getScheme().startsWith("http")) {
                return "ERROR: Only http/https URLs are supported";
            }
        } catch (Exception e) {
            return "ERROR: Invalid URL: " + url;
        }

        log.info("抓取页面: {}", url);

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 400) {
                return "ERROR: HTTP " + response.statusCode() + " for " + url;
            }

            String html = response.body();
            return htmlToMarkdown(html, url, selector);

        } catch (IOException e) {
            return "ERROR fetching " + url + ": " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: Request interrupted";
        }
    }

    /**
     * HTML 转 Markdown（核心内容提取）
     */
    private String htmlToMarkdown(String html, String baseUrl, String selector) {
        Document doc = Jsoup.parse(html, baseUrl);

        // 删除噪音元素
        doc.select("script, style, noscript, iframe, nav, footer, .ad, .advertisement, #cookie-banner").remove();

        // 如果指定了 selector，只取该元素
        Element root;
        if (selector != null && !selector.isBlank()) {
            Elements selected = doc.select(selector);
            if (selected.isEmpty()) {
                return "No elements found for selector: " + selector;
            }
            root = selected.first();
        } else {
            // 优先取 main/article/content 区域
            root = doc.selectFirst("main, article, [role=main], #content, .content, .main");
            if (root == null) root = doc.body();
        }

        StringBuilder md = new StringBuilder();
        String title = doc.title();
        if (!title.isBlank()) {
            md.append("# ").append(title).append("\n\n");
        }
        md.append("URL: ").append(baseUrl).append("\n\n");

        // 递归转换
        convertElement(root, md, 0);

        String result = md.toString().trim();

        // 截断
        if (result.length() > MAX_CHARS) {
            result = result.substring(0, MAX_CHARS) + "\n\n[... content truncated at 50,000 chars ...]";
        }

        return result;
    }

    private void convertElement(Element el, StringBuilder md, int depth) {
        String tag = el.tagName().toLowerCase();

        switch (tag) {
            case "h1" -> md.append("# ").append(el.text()).append("\n\n");
            case "h2" -> md.append("## ").append(el.text()).append("\n\n");
            case "h3" -> md.append("### ").append(el.text()).append("\n\n");
            case "h4", "h5", "h6" -> md.append("#### ").append(el.text()).append("\n\n");
            case "p" -> {
                String text = el.text().trim();
                if (!text.isEmpty()) md.append(text).append("\n\n");
            }
            case "a" -> {
                String href = el.attr("abs:href");
                String text = el.text().trim();
                if (!text.isEmpty() && !href.isEmpty()) {
                    md.append("[").append(text).append("](").append(href).append(")");
                } else if (!text.isEmpty()) {
                    md.append(text);
                }
            }
            case "ul", "ol" -> {
                for (Element li : el.select("> li")) {
                    md.append("- ").append(li.text().trim()).append("\n");
                }
                md.append("\n");
            }
            case "table" -> convertTable(el, md);
            case "pre", "code" -> {
                String code = el.text();
                if (code.contains("\n")) {
                    md.append("```\n").append(code).append("\n```\n\n");
                } else {
                    md.append("`").append(code).append("`");
                }
            }
            case "br" -> md.append("\n");
            case "hr" -> md.append("\n---\n\n");
            default -> {
                // 对其他容器元素，递归处理子元素
                if (depth < 10) {
                    for (Element child : el.children()) {
                        convertElement(child, md, depth + 1);
                    }
                }
            }
        }
    }

    private void convertTable(Element table, StringBuilder md) {
        Elements rows = table.select("tr");
        if (rows.isEmpty()) return;

        boolean isFirst = true;
        for (Element row : rows) {
            Elements cells = row.select("th, td");
            String rowText = cells.stream()
                    .map(c -> c.text().trim())
                    .collect(Collectors.joining(" | "));
            md.append("| ").append(rowText).append(" |\n");

            if (isFirst) {
                // Markdown 表格分隔行
                String separator = cells.stream()
                        .map(c -> "---")
                        .collect(Collectors.joining(" | "));
                md.append("| ").append(separator).append(" |\n");
                isFirst = false;
            }
        }
        md.append("\n");
    }
}
