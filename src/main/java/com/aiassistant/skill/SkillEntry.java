package com.aiassistant.skill;

import lombok.Data;
import java.nio.file.Path;

/**
 * Skill 元数据 —— 对应 SKILL.md 文件头部的 YAML frontmatter
 *
 * SKILL.md 格式：
 * ---
 * name: github
 * description: "GitHub operations via gh CLI..."
 * ---
 * # GitHub Skill
 * ... 具体使用说明 ...
 */
@Data
public class SkillEntry {

    /** Skill 唯一名称，如 "github", "web-search", "shell" */
    private String name;

    /**
     * 一句话描述 —— 这是 AI 用来判断"该不该读这个 skill"的关键。
     * 必须清晰描述：什么时候用、什么时候不用。
     */
    private String description;

    /** SKILL.md 文件完整内容（包含具体使用说明） */
    private String fullContent;

    /** SKILL.md 文件路径 */
    private Path filePath;

    /**
     * 是否已加载完整内容（懒加载：AI 决定需要某个 Skill 时才读完整内容）
     */
    private boolean contentLoaded = false;

    /** 是否启用（禁用后不出现在 System Prompt，AI 不可使用） */
    private boolean enabled = true;

    /** 来源：builtin（内置）或 external（用户上传） */
    private String source = "external";
}
