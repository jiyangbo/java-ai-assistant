package com.aiassistant.tool;

import com.aiassistant.agent.ToolEventBus;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 浏览器自动化工具 —— 封装 Python Playwright，让 AI 无需写 Python 脚本。
 *
 * 前提：宿主机已安装 Python + Playwright + Chromium。
 * 若未安装，调用 browserSetup() 可自动完成安装。
 */
@Slf4j
@Component
public class BrowserTool {

    private static final int TIMEOUT = 120;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private ShellTool shellTool;

    @Autowired
    private ToolEventBus toolEventBus;

    // ── 内部工具 ──────────────────────────────────────────────

    private String python() {
        return System.getProperty("os.name").toLowerCase().contains("windows") ? "python" : "python3";
    }

    /** 将字符串安全地嵌入 Python 单引号三连 (''') 字符串：把 ''' 替换为 """（在 '''...''' 内安全） */
    private static String tq(String s) {
        return s == null ? "" : s.replace("'''", "\"\"\"");
    }

    private String runScript(String filename, String pythonCode) {
        shellTool.writeFile(filename, pythonCode);
        String result = shellTool.exec(python() + " " + filename, null, TIMEOUT);
        shellTool.exec("del " + filename + " 2>nul || rm -f " + filename, null, 5);
        return result;
    }

    // ── 工具方法 ──────────────────────────────────────────────

    @Tool(description = """
            Open a URL in a real browser and return the full page text content.
            Handles JavaScript-rendered pages (React / Vue / Angular SPA).
            Returns: page title, final URL, and body text (up to 8000 chars).
            Use when fetch_page returns empty or incomplete content due to JS rendering.
            """)
    public String browserGetContent(
            @ToolParam(description = "URL to navigate to") String url,
            @ToolParam(description = "Optional CSS selector to wait for before extracting text (e.g. '.results', '#content'). If omitted, waits for networkidle.", required = false)
            String waitForSelector
    ) {
        String waitCmd = (waitForSelector != null && !waitForSelector.isBlank())
                ? "page.wait_for_selector('''" + tq(waitForSelector) + "''', timeout=30000)"
                : "page.wait_for_load_state('networkidle', timeout=30000)";

        String script = """
                import sys
                from playwright.sync_api import sync_playwright
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True)
                    try:
                        page = browser.new_page()
                        page.goto('''%s''', timeout=60000)
                        %s
                        title = page.title()
                        text  = page.inner_text('body')
                        if len(text) > 8000:
                            text = text[:8000] + '\\n[... content truncated at 8000 chars ...]'
                        print('Title:', title)
                        print('URL:  ', page.url)
                        print()
                        print(text)
                    except Exception as e:
                        print('ERROR:', e, file=sys.stderr)
                        sys.exit(1)
                    finally:
                        browser.close()
                """.formatted(tq(url), waitCmd);

        log.info("[BrowserTool] navigate: {}", url);
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser", "正在启动浏览器，访问 " + url + "..."));
        return runScript("_b_content.py", script);
    }

    @Tool(description = """
            Take a screenshot of a web page and save it to the workspace directory.
            Returns the saved file path. Useful for visual inspection.
            """)
    public String browserScreenshot(
            @ToolParam(description = "URL to screenshot") String url,
            @ToolParam(description = "Filename to save, e.g. 'result.png'. Saved to workspace directory.") String filename
    ) {
        String safeName = filename.replaceAll("[^a-zA-Z0-9._\\-]", "_");

        String script = """
                import sys
                from playwright.sync_api import sync_playwright
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True)
                    try:
                        page = browser.new_page(viewport={'width': 1280, 'height': 900})
                        page.goto('''%s''', timeout=60000)
                        page.wait_for_load_state('networkidle', timeout=30000)
                        page.screenshot(path='%s', full_page=True)
                        print('Screenshot saved:', '%s')
                    except Exception as e:
                        print('ERROR:', e, file=sys.stderr)
                        sys.exit(1)
                    finally:
                        browser.close()
                """.formatted(tq(url), safeName, safeName);

        log.info("[BrowserTool] screenshot: {} -> {}", url, safeName);
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser", "正在截图 " + url + "..."));
        return runScript("_b_screenshot.py", script);
    }

    @Tool(description = """
            Fill and submit a web form in the browser.
            Navigates to the page, fills each field by CSS selector, clicks the submit button,
            waits for navigation, then returns the result page text.

            Example fieldsJson: {"#username": "alice", "input[name=password]": "secret"}
            Example submitSelector: "button[type=submit]"
            """)
    public String browserFillForm(
            @ToolParam(description = "URL of the page containing the form") String url,
            @ToolParam(description = "JSON object mapping CSS selector -> text value to fill. E.g. {\"#email\": \"a@b.com\"}") String fieldsJson,
            @ToolParam(description = "CSS selector of the submit button") String submitSelector
    ) {
        Map<String, String> fields;
        try {
            fields = MAPPER.readValue(fieldsJson, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception e) {
            return "ERROR: Invalid fieldsJson — " + e.getMessage() + ". Must be a JSON object, e.g. {\"#q\": \"hello\"}";
        }

        StringBuilder fills = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            fills.append("        page.fill('''").append(tq(e.getKey()))
                 .append("''', '''").append(tq(e.getValue())).append("''')\n");
        }

        // fills 是动态多行，拆成 header + fills + footer 三段拼接
        String scriptHeader = """
                import sys
                from playwright.sync_api import sync_playwright
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True)
                    try:
                        page = browser.new_page()
                        page.goto('''%s''', timeout=60000)
                        page.wait_for_load_state('domcontentloaded')
                """.formatted(tq(url));

        String scriptFooter = """
                        page.click('''%s''')
                        page.wait_for_load_state('networkidle', timeout=30000)
                        title = page.title()
                        text  = page.inner_text('body')
                        if len(text) > 8000:
                            text = text[:8000] + '\\n[... truncated ...]'
                        print('Title:', title)
                        print('URL:  ', page.url)
                        print()
                        print(text)
                    except Exception as e:
                        print('ERROR:', e, file=sys.stderr)
                        sys.exit(1)
                    finally:
                        browser.close()
                """.formatted(tq(submitSelector));

        String script = scriptHeader + fills + scriptFooter;

        log.info("[BrowserTool] fillForm: {} fields={}", url, fields.keySet());
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser",
                "正在填写表单，共 " + fields.size() + " 个字段，页面：" + url + "..."));
        return runScript("_b_form.py", script);
    }

    @Tool(description = """
            Click a button or link on a web page and return the resulting page content.
            Navigates to the URL, waits for the element, clicks it, then returns the new page text.
            """)
    public String browserClickElement(
            @ToolParam(description = "URL of the page") String url,
            @ToolParam(description = "CSS selector of the element to click (e.g. 'button.submit', 'a[href*=next]', 'text=Login')") String selector
    ) {
        String script = """
                import sys
                from playwright.sync_api import sync_playwright
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True)
                    try:
                        page = browser.new_page()
                        page.goto('''%s''', timeout=60000)
                        page.wait_for_selector('''%s''', timeout=15000)
                        page.click('''%s''')
                        page.wait_for_load_state('networkidle', timeout=30000)
                        title = page.title()
                        text  = page.inner_text('body')
                        if len(text) > 8000:
                            text = text[:8000] + '\\n[... truncated ...]'
                        print('Title:', title)
                        print('URL:  ', page.url)
                        print()
                        print(text)
                    except Exception as e:
                        print('ERROR:', e, file=sys.stderr)
                        sys.exit(1)
                    finally:
                        browser.close()
                """.formatted(tq(url), tq(selector), tq(selector));

        log.info("[BrowserTool] click: {} -> {}", url, selector);
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser",
                "正在点击 \"" + selector + "\"，页面：" + url + "..."));
        return runScript("_b_click.py", script);
    }

    @Tool(description = """
            Extract structured data (table rows, list items) from a web page.
            Returns a JSON array of text arrays. Each row is an array of cell values.

            Example rowSelector: "table tbody tr"
            Example cellSelector: "td"   (within each row)
            """)
    public String browserExtractTable(
            @ToolParam(description = "URL of the page") String url,
            @ToolParam(description = "CSS selector for rows (e.g. 'table tbody tr', 'ul.items li')") String rowSelector,
            @ToolParam(description = "CSS selector for cells within each row (e.g. 'td', 'span.col')") String cellSelector,
            @ToolParam(description = "Maximum number of rows to return (default 50)", required = false) Integer maxRows
    ) {
        int limit = (maxRows != null && maxRows > 0) ? maxRows : 50;

        String script = """
                import sys, json
                from playwright.sync_api import sync_playwright
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True)
                    try:
                        page = browser.new_page()
                        page.goto('''%s''', timeout=60000)
                        page.wait_for_load_state('networkidle', timeout=30000)
                        rows = page.query_selector_all('''%s''')
                        data = []
                        for row in rows[:%d]:
                            cells = [c.inner_text().strip() for c in row.query_selector_all('''%s''')]
                            if cells:
                                data.append(cells)
                        print(json.dumps(data, ensure_ascii=False, indent=2))
                        print(f'\\n(total {len(data)} rows)')
                    except Exception as e:
                        print('ERROR:', e, file=sys.stderr)
                        sys.exit(1)
                    finally:
                        browser.close()
                """.formatted(tq(url), tq(rowSelector), limit, tq(cellSelector));

        log.info("[BrowserTool] extractTable: {} rows={}", url, rowSelector);
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser",
                "正在提取表格数据（最多 " + limit + " 行），页面：" + url + "..."));
        return runScript("_b_table.py", script);
    }

    @Tool(description = """
            Check if Playwright and Chromium are installed, and install them if not.
            Call this first if other browser tools fail with import errors.
            Installation may take 2-3 minutes (downloads Chromium ~150MB).
            """)
    public String browserSetup() {
        String check = shellTool.exec(
                python() + " -c \"from playwright.sync_api import sync_playwright; print('playwright ok')\"",
                null, 15);

        if (check.contains("playwright ok")) {
            return "Playwright is already installed and ready to use.";
        }

        log.info("[BrowserTool] Installing Playwright...");
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("browser",
                "正在安装 Playwright + Chromium，预计需要 2-3 分钟..."));
        String result = shellTool.exec(
                "pip install playwright -q && " + python() + " -m playwright install chromium",
                null, 300);
        log.info("[BrowserTool] Install result: {}", result);

        String recheck = shellTool.exec(
                python() + " -c \"from playwright.sync_api import sync_playwright; print('playwright ok')\"",
                null, 10);
        if (recheck.contains("playwright ok")) {
            return "Playwright installed successfully!\n" + result;
        }
        return "Setup may have partially failed. Output:\n" + result + "\n\nRecheck:\n" + recheck;
    }
}