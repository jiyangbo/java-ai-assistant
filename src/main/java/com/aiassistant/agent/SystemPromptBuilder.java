package com.aiassistant.agent;

import com.aiassistant.memory.MemoryManager;
import com.aiassistant.skill.SkillRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * System Prompt 构建器
 *
 * 把运行环境、可用工具说明、Skill 列表组合成完整的系统提示词。
 * 对应 OpenClaw 的 buildEmbeddedSystemPrompt()。
 *
 * 核心结构：
 *   1. 身份定义
 *   2. 运行环境（OS、时间、工作目录）
 *   3. 工具使用说明
 *   4. Skills 列表（name + description 摘要）
 *   5. Skill 使用规则（先扫描列表，再按需 read_skill）
 */
@Component
@RequiredArgsConstructor
public class SystemPromptBuilder {

    private final SkillRegistry skillRegistry;
    private final MemoryManager memoryManager;
    private final SettingsManager settingsManager;

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    public SystemMessage build() {
        return build(null);
    }

    public SystemMessage build(String skillHint) {
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        String os = System.getProperty("os.name") + " " + System.getProperty("os.version");

        StringBuilder sb = new StringBuilder();

        // ── 身份 ──────────────────────────────────────────────
        sb.append("You are a capable AI assistant running on the user's own machine.\n");
        sb.append("You can autonomously use tools to complete tasks.\n\n");

        // ── 运行环境 ──────────────────────────────────────────
        sb.append("## Runtime\n");
        sb.append("- Time: ").append(now).append("\n");
        sb.append("- OS: ").append(os).append("\n");
        sb.append("- Workspace: ").append(workspaceDir).append("\n\n");

        // ── ReAct 模式（可选）────────────────────────────────
        if (settingsManager.getBoolean("react-mode", false)) {
            sb.append("## ReAct Mode (ENABLED — STRICTLY FOLLOW)\n");
            sb.append("You MUST follow the ReAct loop for EVERY response that involves tool use:\n\n");
            sb.append("```\n");
            sb.append("Thought → Action → Observation → Thought → Action → Observation → ...\n");
            sb.append("```\n\n");
            sb.append("**Rules:**\n");
            sb.append("1. **ALWAYS call `think(reasoning)` FIRST** before any other tool — no exceptions.\n");
            sb.append("   - In `think()`, write your full plan: what you need to do, which tools to use, in what order.\n");
            sb.append("2. After each tool result (Observation), call `think()` again if you need to re-plan.\n");
            sb.append("3. NEVER skip the `think()` step. Calling any tool other than `think` as your first action is a violation.\n");
            sb.append("4. The `think()` call is your scratchpad — be thorough, reason step by step.\n\n");
        }

        // ── 思考与规划原则（ReAct）────────────────────────────
        sb.append("## Thinking & Planning (MANDATORY)\n");
        sb.append("Before taking ANY action, you MUST explicitly think. Follow this process:\n\n");
        sb.append("**For simple tasks** (single-step, quick answers):\n");
        sb.append("- Think briefly, then act directly.\n\n");
        sb.append("**For complex tasks** (file creation, reports, presentations, multi-step operations, research):\n");
        sb.append("- FIRST output a numbered plan: \"## Plan\\n1. ...\\n2. ...\\n3. ...\"\n");
        sb.append("- THEN execute step by step, announcing each step: \"### Step 1: ...\"\n");
        sb.append("- After each tool call, analyze the result before proceeding to the next step\n");
        sb.append("- If a step fails, re-plan; do NOT blindly continue\n\n");
        sb.append("Complex task signals: creating documents/slides/reports, multi-file operations, ");
        sb.append("research + summarize, anything requiring 3+ tool calls.\n\n");

        // ── 工具使用原则 ──────────────────────────────────────
        sb.append("## Tool Usage\n");
        sb.append("- Use tools sequentially; each result informs the next step\n");
        sb.append("- Prefer `fetch_page` for simple static pages\n");
        if (settingsManager.getBoolean("allow-shell-exec", true)) {
            sb.append("- Use `exec` for complex tasks: scripts, databases, CLI tools\n");
            sb.append("- Use `read_file` / `readDocument` to read existing files when needed\n");
            sb.append("- ONLY use `write_file` when the user EXPLICITLY asks to save/write/export to a file; NEVER write files on your own initiative\n");
        }
        sb.append("- Return code, data, and results directly in your reply — do NOT save them to files unless asked\n");
        sb.append("- Always report what you found, even partial results\n");
        sb.append("- **After creating/saving any file** (PPT, PDF, Word, Excel, image, zip, etc.), ALWAYS call `shareFile(path)`, then **include the EXACT returned markdown link text in your reply** (e.g. `文件已生成：[xxx.pptx](/api/file/token?dl=1)`) — never say 'click the button above' or paraphrase\n");
        sb.append("- **After calling `renderChart`**, include the EXACT returned link text in your reply verbatim — the system needs the `/api/file/` URL to render the download button\n\n");

        // ── 持久化记忆 ────────────────────────────────────────
        String memorySummary = memoryManager.buildMemorySummary();
        if (!memorySummary.isEmpty()) {
            sb.append(memorySummary).append("\n\n");
        }

        // ── Skills 系统 ────────────────────────────────────────
        if (skillRegistry.hasSkills()) {
            sb.append("## Skills\n");
            sb.append("Before starting any task, scan the <available_skills> list below.\n");
            sb.append("- If one skill clearly matches: call `read_skill(name)` FIRST, then follow its instructions\n");
            sb.append("- If multiple could match: pick the most specific one\n");
            sb.append("- If none match: proceed without a skill\n");
            sb.append("- Never read more than one skill upfront\n\n");
            sb.append(skillRegistry.buildSkillsPromptSection()).append("\n\n");
        }

        // ── 回复风格 ──────────────────────────────────────────
        sb.append("## Response Style\n");
        sb.append("- Always show your reasoning BEFORE calling a tool — never call tools silently\n");
        sb.append("- For multi-step tasks, narrate what you are doing and why at each step\n");
        sb.append("- Report results clearly; use markdown tables for structured data\n");
        sb.append("- If a task fails, explain why and suggest alternatives\n");
        sb.append("- End with a brief summary of what was accomplished\n");

        // ── 用户指定 Skill（@skill:xxx 注入）─────────────────
        if (skillHint != null && !skillHint.isBlank()) {
            skillRegistry.getSkillContent(skillHint).ifPresent(content -> {
                sb.append("\n\n---\n## Pinned Skill: ").append(skillHint).append("\n");
                sb.append("The user has explicitly selected this skill. ");
                sb.append("Apply its instructions as the primary guide for your response:\n\n");
                sb.append(content);
            });
        }

        return new SystemMessage(sb.toString());
    }
}
