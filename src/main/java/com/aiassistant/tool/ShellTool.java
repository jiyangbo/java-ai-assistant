package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/**
 * Shell 执行工具 —— 对应 OpenClaw 的 exec 工具
 *
 * 支持两种运行模式（A.sandbox-mode）：
 *   none   — 直接在宿主机执行（默认，适合受信任环境）
 *   docker — 每次命令包裹进 Docker 容器执行，workspace 通过 volume 共享
 *            需要本机安装 Docker Desktop（个人电脑/云端均可）
 */
@Slf4j
@Component
public class ShellTool {

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Value("${A.tool-timeout-seconds:30}")
    private int timeoutSeconds;

    @Value("${A.allow-shell-exec:true}")
    private boolean allowShellExec;

    /** none | docker */
    @Value("${A.sandbox-mode:none}")
    private String sandboxMode;

    /** Docker 容器镜像，覆盖默认值可换成含 Playwright 的镜像 */
    @Value("${A.sandbox-docker-image:python:3.11-slim}")
    private String dockerImage;

    /** 容器内存上限 */
    @Value("${A.sandbox-docker-memory:1g}")
    private String dockerMemory;

    /**
     * 执行 shell 命令，返回 stdout + stderr
     */
    @Tool(description = """
            Execute a shell command and return the output (stdout + stderr).
            Use this tool to: run scripts, query databases (psql/mysql/sqlite3),
            install packages (pip/npm), perform file operations, or run any CLI tool.
            Returns combined stdout and stderr. Exit code is included in the result.
            """)
    public String exec(
            @ToolParam(description = "Shell command to execute") String command,
            @ToolParam(description = "Working directory (optional, defaults to workspace)", required = false)
            String workdir,
            @ToolParam(description = "Timeout in seconds (optional, default 30)", required = false)
            Integer timeoutSec
    ) {
        if (!allowShellExec) {
            return "ERROR: Shell execution is disabled. Set A.allow-shell-exec=true to enable.";
        }

        String resolvedWorkdir = (workdir != null && !workdir.isBlank()) ? workdir : workspaceDir;
        int timeout = (timeoutSec != null && timeoutSec > 0) ? timeoutSec : timeoutSeconds;

        // 确保工作目录存在
        try {
            Files.createDirectories(Paths.get(resolvedWorkdir));
        } catch (IOException e) {
            log.warn("无法创建工作目录: {}", resolvedWorkdir);
        }

        log.info("[{}] 执行命令: {} (workdir={})", sandboxMode, command, resolvedWorkdir);

        if ("docker".equalsIgnoreCase(sandboxMode)) {
            return execInDocker(command, timeout);
        }
        return execDirect(command, resolvedWorkdir, timeout);
    }

    // ── Docker 沙箱执行 ────────────────────────────────────────

    /**
     * 将命令包裹进 Docker 容器执行：
     *   docker run --rm -v {workspace}:/workspace -w /workspace
     *              --memory={limit} --network=host {image} sh -c "{command}"
     *
     * workspace 目录 mount 到容器的 /workspace，文件读写对 AI 透明。
     */
    private String execInDocker(String command, int timeout) {
        // 将宿主机 workspaceDir 转成 Docker volume 路径
        String hostPath = toDockerPath(workspaceDir);

        // 转义命令中的单引号，避免 shell 注入
        String safeCmd = command.replace("'", "'\"'\"'");

        String dockerCmd = "docker run --rm"
                + " -v \"" + hostPath + "\":/workspace"
                + " -w /workspace"
                + " --memory=" + dockerMemory
                + " --network=host"
                + " " + dockerImage
                + " sh -c '" + safeCmd + "'";

        log.info("[docker] 容器命令: {}", dockerCmd);
        return execDirect(dockerCmd, workspaceDir, timeout);
    }

    /**
     * Windows 路径转 Docker 可识别路径：
     *   C:\Users\foo\workspace  →  /c/Users/foo/workspace
     * Linux/Mac 路径不变。
     */
    private String toDockerPath(String path) {
        String p = path.replace("\\", "/");
        if (p.length() >= 2 && Character.isLetter(p.charAt(0)) && p.charAt(1) == ':') {
            p = "/" + Character.toLowerCase(p.charAt(0)) + p.substring(2);
        }
        return p;
    }

    // ── 直接执行（宿主机）─────────────────────────────────────

    private String execDirect(String command, String workdir, int timeout) {
        try {
            ProcessBuilder pb = new ProcessBuilder();
            boolean isWindows = System.getProperty("os.name").toLowerCase().contains("windows");
            if (isWindows) {
                // chcp 65001：切换 CMD 代码页为 UTF-8，确保中文路径/文件名正常显示
                pb.command("cmd", "/c", "chcp 65001 >nul 2>&1 & " + command);
            } else {
                pb.command("/bin/sh", "-c", command);
            }
            pb.directory(new File(workdir));
            pb.redirectErrorStream(true);

            Process process = pb.start();

            // Windows 用 chcp 65001 切成 UTF-8，其他平台同样用 UTF-8
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int lineCount = 0;
                while ((line = reader.readLine()) != null && lineCount < 500) {
                    output.append(line).append("\n");
                    lineCount++;
                }
                if (lineCount >= 500) {
                    output.append("\n[... output truncated at 500 lines ...]");
                }
            }

            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "ERROR: Command timed out after " + timeout + " seconds.\nPartial output:\n" + output;
            }

            int exitCode = process.exitValue();
            String result = output.toString().trim();
            if (result.isEmpty()) {
                return exitCode == 0 ? "(no output, exit code 0)" : "ERROR: exit code " + exitCode;
            }
            return exitCode == 0 ? result : "exit code " + exitCode + "\n" + result;

        } catch (Exception e) {
            log.error("执行命令失败: {}", command, e);
            return "ERROR: " + e.getMessage();
        }
    }

    /**
     * 写入文件（常用于保存爬取结果、脚本等）
     */
    @Tool(description = """
            Write content to a file. Creates parent directories if needed.
            Use this to save data, scripts, or any content to disk.
            """)
    public String writeFile(
            @ToolParam(description = "File path (relative to workspace or absolute)") String path,
            @ToolParam(description = "File content to write") String content
    ) {
        try {
            Path filePath = Paths.get(path).isAbsolute()
                    ? Paths.get(path)
                    : Paths.get(workspaceDir, path);

            Files.createDirectories(filePath.getParent());
            Files.writeString(filePath, content);
            log.info("文件写入成功: {}", filePath);
            return "File written: " + filePath + " (" + content.length() + " chars)";
        } catch (IOException e) {
            return "ERROR writing file: " + e.getMessage();
        }
    }

    /**
     * 读取文件内容
     */
    @Tool(description = """
            Read file contents. Returns the text content of the file.
            Use for reading data files, configs, or previously saved results.
            """)
    public String readFile(
            @ToolParam(description = "File path (relative to workspace or absolute)") String path
    ) {
        try {
            Path filePath = Paths.get(path).isAbsolute()
                    ? Paths.get(path)
                    : Paths.get(workspaceDir, path);

            if (!Files.exists(filePath)) {
                return "ERROR: File not found: " + filePath;
            }

            String content = Files.readString(filePath);
            // 截断过长内容
            if (content.length() > 50000) {
                return content.substring(0, 50000) + "\n\n[... file truncated at 50000 chars ...]";
            }
            return content;
        } catch (IOException e) {
            return "ERROR reading file: " + e.getMessage();
        }
    }
}
