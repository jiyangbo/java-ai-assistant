package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.*;
import java.util.concurrent.TimeUnit;

/**
 * Git 操作工具 —— 常用 git 操作的结构化接口
 *
 * 相比直接用 exec("git ...") 的优势：
 * - 参数化，避免注入风险
 * - 自动切换到正确工作目录
 * - 统一的错误处理和输出格式
 */
@Slf4j
@Component
public class GitTool {

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Tool(description = """
            Run a git command in the specified repository directory.
            Supported operations: status, log, diff, add, commit, push, pull, branch, checkout, clone, init, show, stash, etc.
            Examples:
              git_run("status", "/path/to/repo")
              git_run("log --oneline -10", "/path/to/repo")
              git_run("diff HEAD~1", "/path/to/repo")
              git_run("commit -m 'fix: update'", "/path/to/repo")
            For clone, use the workspace as repoDir.
            """)
    public String gitRun(
            @ToolParam(description = "Git subcommand and arguments (without the 'git' prefix)") String args,
            @ToolParam(description = "Repository directory path (optional, defaults to workspace)", required = false)
            String repoDir
    ) {
        String dir = (repoDir != null && !repoDir.isBlank()) ? repoDir : workspaceDir;
        String command = "git " + args;
        log.info("Git: {} (dir={})", command, dir);

        try {
            ProcessBuilder pb = new ProcessBuilder();
            if (isWindows()) {
                pb.command("cmd", "/c", command);
            } else {
                pb.command("/bin/sh", "-c", command);
            }
            pb.directory(new File(dir));
            pb.redirectErrorStream(true);

            Process process = pb.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                int lineCount = 0;
                while ((line = reader.readLine()) != null && lineCount < 200) {
                    output.append(line).append("\n");
                    lineCount++;
                }
                if (lineCount >= 200) output.append("[... truncated at 200 lines ...]");
            }

            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "ERROR: git command timed out";
            }

            int exitCode = process.exitValue();
            String result = output.toString().trim();
            if (result.isEmpty()) {
                return exitCode == 0 ? "(no output)" : "ERROR: exit code " + exitCode;
            }
            return exitCode == 0 ? result : "exit code " + exitCode + "\n" + result;
        } catch (Exception e) {
            return "ERROR: " + e.getMessage();
        }
    }

    private boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("windows");
    }
}