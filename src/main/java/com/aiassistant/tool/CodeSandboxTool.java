package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 代码执行沙箱 —— 运行临时代码片段，无需用户手动保存文件
 * <p>
 * 支持：Python、Node.js、Java（片段）、Bash
 * 每次执行写临时文件 → 运行 → 返回结果 → 清理
 */
@Slf4j
@Component
public class CodeSandboxTool {

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Value("${A.sandbox-timeout-seconds:30}")
    private int timeoutSeconds;

    @Tool(description = """
            Execute a code snippet and return the output.
            Supported languages: python, node (JavaScript), bash, java.
            For Java, provide a complete class with a main method.
            The code runs in a temporary file and is cleaned up after execution.
            Use this to test algorithms, process data, run calculations, etc.
            Examples:
              runCode("python", "import math\\nprint(math.sqrt(2))")
              runCode("node", "console.log([1,2,3].reduce((a,b)=>a+b,0))")
              runCode("bash", "echo Hello && date")
            """)
    public String runCode(
            @ToolParam(description = "Language: python | node | bash | java") String language,
            @ToolParam(description = "Source code to execute") String code,
            @ToolParam(description = "Timeout in seconds (optional, default 30)", required = false)
            Integer timeoutSec) {
        int timeout = (timeoutSec != null && timeoutSec > 0) ? timeoutSec : timeoutSeconds;
        String lang = language.toLowerCase().trim();
        try {
            Path tmpDir = Files.createDirectories(Paths.get(workspaceDir, ".sandbox"));
            String id = UUID.randomUUID().toString().substring(0, 8);
            return switch (lang) {
                case "python", "py" -> runWithFile(tmpDir, id + ".py", code, "python", timeout);
                case "node", "js" -> runWithFile(tmpDir, id + ".js", code, "node", timeout);
                case "bash", "sh" -> runWithFile(tmpDir, id + ".sh", code, "bash", timeout);
                case "java" -> runJava(tmpDir, id, code, timeout);
                default -> "ERROR: Unsupported language '" + language + "'. Use: python, node, bash, java";
            };
        } catch (IOException e) {
            return "ERROR: " + e.getMessage();
        }
    }

    private String runWithFile(Path dir, String filename, String code, String interpreter, int timeout) throws IOException {
        Path file = dir.resolve(filename);
        Files.writeString(file, code);
        try {
            return exec(interpreter + " " + file.toAbsolutePath(), dir, timeout);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private String runJava(Path dir, String id, String code, int timeout) throws IOException {
        // 尝试从代码提取类名，找不到则用临时类名
        String className = extractClassName(code);
        if (className == null) {
            className = "Tmp" + id;
            code = code.replace("public class ", "public class " + className + " // original: ").replaceFirst("class \\w+", "class " + className);
        }
        Path javaFile = dir.resolve(className + ".java");
        Files.writeString(javaFile, code);
        try {
            String compileResult = exec("javac " + javaFile.toAbsolutePath(), dir, 30);
            if (compileResult.startsWith("ERROR") || compileResult.contains("error:")) {
                return "Compile error:\n" + compileResult;
            }
            String runResult = exec("java -cp " + dir.toAbsolutePath() + " " + className, dir, timeout);
            return runResult;
        } finally {
            Files.deleteIfExists(javaFile);
            Files.deleteIfExists(dir.resolve(className + ".class"));
        }
    }

    private String extractClassName(String code) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("public\\s+class\\s+(\\w+)").matcher(code);
        return m.find() ? m.group(1) : null;
    }

    private String exec(String command, Path workDir, int timeout) {
        try {
            ProcessBuilder pb = new ProcessBuilder();
            if (isWindows()) {
                pb.command("cmd", "/c", "chcp 65001 >nul 2>&1 && " + command);
            } else {
                pb.command("/bin/sh", "-c", command);
            }
            pb.directory(workDir.toFile());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int lines = 0;
                while ((line = reader.readLine()) != null && lines < 300) {
                    output.append(line).append("\n");
                    lines++;
                }
                if (lines >= 300) output.append("[... truncated ...]");
            }
            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "ERROR: Execution timed out after " + timeout + "s";
            }
            int code = process.exitValue();
            String result = output.toString().trim();
            if (result.isEmpty()) return code == 0 ? "(no output)" : "ERROR: exit code " + code;
            return code == 0 ? result : "exit code " + code + "\n" + result;
        } catch (Exception e) {
            return "ERROR: " + e.getMessage();
        }
    }

    private boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("windows");
    }
}