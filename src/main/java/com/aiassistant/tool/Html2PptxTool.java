package com.aiassistant.tool;

import com.aiassistant.agent.FileRegistry;
import com.aiassistant.agent.ToolEventBus;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * HTML → PPTX 转换工具
 *
 * AI 传入每张幻灯片的 HTML 字符串列表，工具调用 html2pptx.js 将其渲染为
 * PowerPoint 文件，注册到 FileRegistry，触发前端下载卡片。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Html2PptxTool {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FileRegistry fileRegistry;
    private final ToolEventBus toolEventBus;

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Value("${A.skills-dir:${user.home}/.ai-assistant/skills}")
    private String skillsDir;

    @Tool(description = """
            将 HTML 幻灯片列表转换为 PowerPoint (.pptx) 文件并返回下载链接。

            使用场景：需要创建演示文稿时，先为每张幻灯片设计 HTML，再调用此工具一次性生成 PPTX。

            参数说明：
            - slides: HTML 字符串的 JSON 数组，每个元素是一张幻灯片的完整 HTML（含 <html>、<head>、<body>）
            - outputName: 输出文件名（不含扩展名），可选，默认 "presentation"
            - layout: 幻灯片比例，可选值 "16x9"（默认）、"4x3"、"16x10"

            HTML 编写要点：
            - body 尺寸与 layout 对应：16x9 → width:720pt; height:405pt；4x3 → 720×540pt；16x10 → 720×450pt
            - body 建议加 display:flex 防止 margin collapse
            - 只用 web 安全字体：Arial、Helvetica、Times New Roman、Georgia、Courier New、Verdana 等
            - 图片路径用绝对路径（避免相对路径歧义）
            - 背景色、边框、圆角、阴影写在 <div> 上效果最好；文字标签（p/h1-h6）上的这些属性会被忽略
            - CSS 渐变背景会被跳过，如需渐变效果请用纯色替代

            示例最简幻灯片 HTML：
            <!DOCTYPE html><html><head><style>
            body{width:720pt;height:405pt;margin:0;display:flex;align-items:center;justify-content:center;background:#1C2833;font-family:Arial,sans-serif;}
            h1{color:#F4F6F6;font-size:48pt;}
            </style></head><body><h1>Hello World</h1></body></html>
            """)
    public String convertHtmlToPptx(
            @ToolParam(description = "JSON 数组，每个元素是一张幻灯片的完整 HTML 字符串") String slides,
            @ToolParam(description = "输出文件名（不含扩展名），可选", required = false) String outputName,
            @ToolParam(description = "幻灯片比例：16x9（默认）、4x3、16x10", required = false) String layout
    ) {
        // 1. 解析 slides 数组
        List<String> htmlSlides;
        try {
            htmlSlides = MAPPER.readerForListOf(String.class).readValue(slides);
        } catch (Exception e) {
            return "ERROR: slides 参数必须是 JSON 字符串数组，解析失败：" + e.getMessage();
        }
        if (htmlSlides == null || htmlSlides.isEmpty()) {
            return "ERROR: slides 数组不能为空";
        }

        // 2. 确定 layout 常量
        String pptxLayout = switch (layout != null ? layout.trim() : "16x9") {
            case "4x3"   -> "LAYOUT_4x3";
            case "16x10" -> "LAYOUT_16x10";
            default      -> "LAYOUT_16x9";
        };

        // 3. 准备工作目录
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        Path workDir = Paths.get(workspaceDir, "pptx", timestamp);
        try {
            Files.createDirectories(workDir);
        } catch (IOException e) {
            return "ERROR: 无法创建工作目录：" + e.getMessage();
        }

        // 4. 写入 HTML 文件
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("html2pptx",
                "正在写入 " + htmlSlides.size() + " 张幻灯片 HTML..."));
        for (int i = 0; i < htmlSlides.size(); i++) {
            Path htmlFile = workDir.resolve("slide" + (i + 1) + ".html");
            try {
                Files.writeString(htmlFile, htmlSlides.get(i), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "ERROR: 写入 slide" + (i + 1) + ".html 失败：" + e.getMessage();
            }
            toolEventBus.emit(ToolEventBus.ToolEvent.progress("html2pptx",
                    "幻灯片 " + (i + 1) + "/" + htmlSlides.size() + " 写入完成"));
        }

        // 5. 确定输出路径
        String safeName = (outputName != null && !outputName.isBlank())
                ? outputName.replaceAll("[^\\w\\u4e00-\\u9fa5\\-]", "_")
                : "presentation";
        Path outputPptx = workDir.resolve(safeName + ".pptx");

        // 6. 生成 runner.js
        String html2pptxPath = Paths.get(skillsDir, "pptx", "scripts", "html2pptx.js")
                .toString().replace("\\", "/");
        String runnerJs = buildRunnerJs(html2pptxPath, workDir, htmlSlides.size(), pptxLayout, outputPptx);
        Path runnerFile = workDir.resolve("runner.js");
        try {
            Files.writeString(runnerFile, runnerJs, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "ERROR: 写入 runner.js 失败：" + e.getMessage();
        }

        // 7. 执行 node runner.js
        log.info("[Html2PptxTool] Running: node {} (slides={}, layout={})", runnerFile, htmlSlides.size(), pptxLayout);
        toolEventBus.emit(ToolEventBus.ToolEvent.progress("html2pptx",
                "正在启动 Node.js 渲染引擎，共 " + htmlSlides.size() + " 张幻灯片，请稍候..."));
        String nodeOutput;
        try {
            ProcessBuilder pb = new ProcessBuilder("node", runnerFile.toString());
            pb.directory(workDir.toFile());
            pb.redirectErrorStream(true);
            // 将 workspace/node_modules 加入 NODE_PATH，使 require('pptxgenjs') 等能找到
            // 在 workspace 目录下 npm install 安装的包，无论 runner.js 在哪个子目录都能找到
            String workspaceNodeModules = Paths.get(workspaceDir, "node_modules").toString();
            pb.environment().merge("NODE_PATH", workspaceNodeModules,
                    (existing, added) -> added + java.io.File.pathSeparator + existing);
            Process process = pb.start();

            // 先读完输出流，再等待进程，避免缓冲区满导致死锁
            nodeOutput = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(5, TimeUnit.MINUTES);

            if (!finished) {
                process.destroyForcibly();
                return "ERROR: node 进程超时（5分钟），已终止\n输出：" + nodeOutput;
            }
            if (process.exitValue() != 0) {
                return "ERROR: node 执行失败（exit=" + process.exitValue() + "）\n" + nodeOutput;
            }
        } catch (Exception e) {
            return "ERROR: 执行 node 失败：" + e.getMessage();
        }

        // 8. 验证输出文件
        if (!Files.exists(outputPptx)) {
            return "ERROR: PPTX 文件未生成，node 输出：\n" + nodeOutput;
        }

        // 9. 注册并触发前端下载卡片
        String token    = fileRegistry.register(outputPptx);
        String fileName = outputPptx.getFileName().toString();
        long   sizeKb   = fileSize(outputPptx);
        String label    = fileName + " (" + sizeKb + " KB, " + htmlSlides.size() + " slides)";

        toolEventBus.emit(ToolEventBus.ToolEvent.fileReady("html2pptx", token, label, "download"));
        log.info("[Html2PptxTool] file_ready emitted: {} token={}", outputPptx, token);

        return "PPTX 已生成，下载卡片已在对话中显示：" + fileName
                + "\n共 " + htmlSlides.size() + " 张幻灯片，" + sizeKb + " KB";
    }

    private String buildRunnerJs(String html2pptxPath, Path workDir, int slideCount,
                                  String layout, Path outputPptx) {
        String workDirStr  = workDir.toString().replace("\\", "/");
        String outputStr   = outputPptx.toString().replace("\\", "/");

        StringBuilder sb = new StringBuilder();
        sb.append("const pptxgen = require('pptxgenjs');\n");
        sb.append("const html2pptx = require('").append(html2pptxPath).append("');\n\n");
        sb.append("async function run() {\n");
        sb.append("  const pptx = new pptxgen();\n");
        sb.append("  pptx.layout = '").append(layout).append("';\n\n");

        for (int i = 1; i <= slideCount; i++) {
            sb.append("  await html2pptx('")
              .append(workDirStr).append("/slide").append(i).append(".html', pptx);\n");
        }

        sb.append("\n  await pptx.writeFile({ fileName: '").append(outputStr).append("' });\n");
        sb.append("  console.log('OK: ").append(outputStr).append("');\n");
        sb.append("}\n\n");
        sb.append("run().catch(e => { console.error(e.message || e); process.exit(1); });\n");
        return sb.toString();
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path) / 1024;
        } catch (Exception e) {
            return 0;
        }
    }
}
