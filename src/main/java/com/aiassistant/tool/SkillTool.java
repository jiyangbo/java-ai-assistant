package com.aiassistant.tool;

import com.aiassistant.skill.SkillRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Skill 读取工具 —— 这是 Skill 系统的关键一环
 *
 * 工作流程（对应 OpenClaw 的设计）：
 *   1. System Prompt 里注入所有 Skill 的 name + description（摘要列表）
 *   2. AI 读完用户需求后，扫描列表，判断哪个 Skill 最匹配
 *   3. AI 主动调用 read_skill("github") 获取完整的 SKILL.md 内容
 *   4. AI 按照 SKILL.md 里的指引执行任务
 *
 * 这样设计的好处：
 *   - System Prompt 保持精简（只有摘要，不塞全文）
 *   - 按需加载：AI 只读真正需要的 Skill
 *   - Skill 内容随时可以更新，无需重启
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SkillTool {

    private final SkillRegistry skillRegistry;

    @Tool(description = """
            Read the full content of a skill guide (SKILL.md).
            WHEN TO USE: After scanning <available_skills> and identifying a matching skill,
            call this tool to get the complete instructions before proceeding.
            The skill content contains: detailed usage examples, best practices,
            required tools/commands, and step-by-step guidance.
            """)
    public String readSkill(
            @ToolParam(description = "Skill name to read (e.g. 'github', 'web-search', 'shell')") String name
    ) {
        log.info("AI 读取 Skill: {}", name);
        return skillRegistry.getSkillContent(name)
                .orElse("Skill not found: '" + name + "'. Available skills: "
                        + skillRegistry.getAllSkills().stream()
                        .map(s -> s.getName())
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("none"));
    }
}
