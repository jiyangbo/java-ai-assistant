package com.aiassistant.tool;

import com.aiassistant.agent.FileRegistry;
import com.aiassistant.agent.ToolEventBus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * ECharts 可视化图表工具
 *
 * AI 调用此工具时，传入完整的 ECharts option JSON 字符串。
 * 工具生成独立 HTML 文件（ECharts 内嵌），注册到 FileRegistry，
 * 返回可点击的访问链接，用户直接在浏览器中打开查看图表。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChartTool {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FileRegistry fileRegistry;
    private final ToolEventBus toolEventBus;

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Tool(description = """
            生成 ECharts 可视化图表，返回可直接在浏览器中打开的链接。

            使用场景：对文档、数据库、CSV 等数据完成分析后，将结果以图表形式直观呈现。

            支持的图表类型（通过 series[].type 指定）：
              bar（柱状图）、line（折线图）、pie（饼图）、scatter（散点图）、
              radar（雷达图）、heatmap（热力图）、funnel（漏斗图）、gauge（仪表盘）、
              candlestick（K线）、tree（树图）、treemap（矩形树图）、
              sunburst（旭日图）、sankey（桑基图）等。

            参数 option 为完整 ECharts option 对象的 JSON 字符串，示例：
            {"title":{"text":"月度销售额"},"tooltip":{},"xAxis":{"data":["1月","2月","3月"]},"yAxis":{},"series":[{"type":"bar","data":[320,440,280]}]}

            注意事项：
            - option 必须是合法 JSON，不要有尾随逗号
            - 推荐加入 tooltip、legend、toolbox 提升交互体验
            - 数据量大时（>1000 点）建议用 line 代替 scatter
            """)
    public String renderChart(
            @ToolParam(description = "完整的 ECharts option JSON 字符串") String option,
            @ToolParam(description = "图表标题，用于文件命名（可选）", required = false) String title) {

        // 1. 校验并规范化 JSON
        String compactOption;
        try {
            JsonNode node = MAPPER.readTree(option);
            if (!node.isObject()) {
                return "ERROR: option 必须是 JSON 对象（{...}），当前类型: " + node.getNodeType();
            }
            compactOption = MAPPER.writeValueAsString(node);
        } catch (Exception e) {
            return "ERROR: option 不是合法 JSON —— " + e.getMessage()
                    + "\n请检查引号、括号、尾随逗号等语法问题。";
        }

        // 2. 生成 HTML 文件
        String safeTitle = (title != null && !title.isBlank())
                ? title.replaceAll("[^\\w\\u4e00-\\u9fa5\\-]", "_")
                : "chart";
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        String fileName = safeTitle + "_" + timestamp + ".html";

        Path chartsDir = Paths.get(workspaceDir, "charts");
        try {
            Files.createDirectories(chartsDir);
        } catch (IOException e) {
            return "ERROR: 无法创建 charts 目录: " + e.getMessage();
        }

        Path htmlFile = chartsDir.resolve(fileName);
        String displayTitle = (title != null && !title.isBlank()) ? title : "ECharts 图表";
        String html = buildHtml(displayTitle, compactOption);

        try {
            Files.writeString(htmlFile, html, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "ERROR: 写入 HTML 文件失败: " + e.getMessage();
        }

        // 3. 注册到 FileRegistry，获取 token，直接 emit file_ready 事件
        String token = fileRegistry.register(htmlFile);

        // 直接 emit，前端收到后立即渲染卡片，不依赖 AI 复述任何链接
        toolEventBus.emit(ToolEventBus.ToolEvent.fileReady("renderChart", token, displayTitle + ".html", "preview"));

        log.info("[ChartTool] file_ready emitted: title={} file={} token={}", displayTitle, htmlFile, token);

        // 返回纯文字给 AI，不含 Markdown 链接
        return "图表已生成，交互式卡片已在对话中显示：" + displayTitle;
    }

    private static String buildHtml(String title, String optionJson) {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>%s</title>
                  <script src="/lib/echarts/echarts.min.js"></script>
                  <style>
                    * { margin: 0; padding: 0; box-sizing: border-box; }
                    body { background: #1a1a2e; display: flex; flex-direction: column; align-items: center; min-height: 100vh; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; }
                    h1 { color: #e0e0e0; font-size: 1.2rem; font-weight: 500; padding: 16px 0 8px; text-align: center; }
                    #chart { width: 96vw; height: calc(100vh - 80px); max-width: 1400px; }
                  </style>
                </head>
                <body>
                  <h1>%s</h1>
                  <div id="chart"></div>
                  <script>
                    var chart = echarts.init(document.getElementById('chart'), 'dark');
                    var option = %s;
                    chart.setOption(option);
                    window.addEventListener('resize', function() { chart.resize(); });
                  </script>
                </body>
                </html>
                """.formatted(title, title, optionJson);
    }
}