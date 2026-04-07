package com.aiassistant.tool;

import com.aiassistant.agent.FileRegistry;
import com.aiassistant.agent.ToolEventBus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 文件分享工具 —— AI 生成文件后调用此工具，触发前端渲染下载卡片
 *
 * 直接 emit file_ready 事件，前端收到后立即渲染卡片。
 * 返回纯文字给 AI，避免 AI 误解析 Markdown 链接。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileShareTool {

    private final FileRegistry fileRegistry;
    private final ToolEventBus toolEventBus;

    @Tool(description = """
            Generate a shareable download link for a file.
            Call this AFTER creating or saving any file that the user might want to open.
            The system will automatically render a download button in the chat UI.
            Always call this when you finish writing a file (PPT, PDF, Word, Excel, image, etc.).
            """)
    public String shareFile(
            @ToolParam(description = "Absolute path of the file to share") String path
    ) {
        Path filePath = Paths.get(path);
        if (!Files.exists(filePath)) {
            return "ERROR: File not found: " + path;
        }
        if (!Files.isReadable(filePath)) {
            return "ERROR: File is not readable: " + path;
        }

        String token    = fileRegistry.register(filePath);
        String fileName = filePath.getFileName().toString();
        long   sizeKb   = fileSize(filePath);
        String label    = sizeKb > 0 ? fileName + " (" + sizeKb + " KB)" : fileName;

        // 直接 emit file_ready，前端渲染卡片，不依赖 AI 复述任何链接
        toolEventBus.emit(ToolEventBus.ToolEvent.fileReady("shareFile", token, label, "download"));

        log.info("[FileShareTool] file_ready emitted: {} -> token={}", path, token);

        // 返回纯文字给 AI，不含 Markdown 链接（避免 AI 误渲染）
        return "文件已生成，下载卡片已在对话中显示：" + fileName;
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path) / 1024;
        } catch (Exception e) {
            return 0;
        }
    }
}
