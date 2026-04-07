package com.aiassistant.skill;

import com.aiassistant.agent.SettingsManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Skill 注册表 —— 负责发现、加载和管理所有 SKILL.md 文件
 * <p>
 * 工作原理：
 * 1. 启动时扫描 skills 目录，读取所有 SKILL.md
 * 2. 解析 frontmatter，提取 name + description（注入 System Prompt）
 * 3. 完整内容懒加载：AI 决定使用某个 Skill 时，才返回完整 SKILL.md 内容
 * 4. 支持运行时启用/禁用，状态持久化到 SettingsManager（key: skills-disabled）
 */
@Slf4j
@Service
@DependsOn("settingsManager")   // 确保 SettingsManager.init() 先于 loadSkills() 执行
public class SkillRegistry {

    @Value("${A.skills-dir:${user.home}/.ai-assistant/skills}")
    private String skillsDir;

    @Autowired
    private SettingsManager settingsManager;

    // name -> SkillEntry（内置 + 外部）
    private final Map<String, SkillEntry> skills = new ConcurrentHashMap<>();

    // 内置 Skill 名称集合（热重载时不删除，也不允许外部操作）
    private final Set<String> builtinSkillNames = ConcurrentHashMap.newKeySet();

    // 解析 frontmatter
    private static final Pattern FRONTMATTER_PATTERN = Pattern.compile("^---\\s*\\n(.*?)\\n---", Pattern.DOTALL);
    private static final Pattern NAME_PATTERN        = Pattern.compile("^name:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern DESCRIPTION_PATTERN = Pattern.compile("^description:\\s*['\"]?(.*?)['\"]?\\s*$", Pattern.MULTILINE);

    @PostConstruct
    public void loadSkills() {
        Path dir = Paths.get(skillsDir);
        if (!Files.exists(dir)) {
            log.info("Skills 目录不存在，跳过加载: {}", dir);
            loadBuiltinSkills();
            applyEnabledState();
            return;
        }

        try {
            Files.walk(dir)
                 .filter(p -> p.getFileName().toString().equals("SKILL.md"))
                 .forEach(this::loadSkillFile);
            log.info("已加载 {} 个外部 Skills: {}", skills.size(), skills.keySet());
        } catch (IOException e) {
            log.error("加载 Skills 失败", e);
        }

        loadBuiltinSkills();
        applyEnabledState();
    }

    // ── 内置 Skills ───────────────────────────────────────────────────────────

    private void loadBuiltinSkills() {
        List<String> builtins = List.of(
                "web-search", "shell", "http-fetch", "code-analysis",
                "data-processing", "git-operations", "file-management",
                "system-diagnostics", "browser-automation", "ppt-generation");
        for (String name : builtins) {
            if (skills.containsKey(name)) continue; // 外部同名 Skill 优先
            try {
                var resource = getClass().getResourceAsStream("/skills/" + name + "/SKILL.md");
                if (resource != null) {
                    String content = new String(resource.readAllBytes());
                    SkillEntry entry = parseSkillContent(content, null);
                    if (entry != null) {
                        entry.setSource("builtin");
                        skills.put(entry.getName(), entry);
                        builtinSkillNames.add(entry.getName());
                        log.debug("加载内置 Skill: {}", entry.getName());
                    }
                }
            } catch (IOException e) {
                log.warn("加载内置 Skill 失败: {}", name);
            }
        }
    }

    // ── 热重载（外部） ─────────────────────────────────────────────────────────

    /**
     * 热重载外部 Skills（由 SkillWatcher 或 API 调用）。
     * 内置 Skills 保留不动，外部 Skills 清除后重新扫描。
     */
    public synchronized void reloadExternalSkills() throws IOException {
        skills.entrySet().removeIf(e -> !builtinSkillNames.contains(e.getKey()));

        Path dir = Paths.get(skillsDir);
        if (Files.exists(dir)) {
            Files.walk(dir)
                 .filter(p -> p.getFileName().toString().equals("SKILL.md"))
                 .forEach(this::loadSkillFile);
        }

        applyEnabledState();
        log.debug("外部 Skills 重载完成，当前共 {} 个 Skills", skills.size());
    }

    private void loadSkillFile(Path path) {
        try {
            String content = Files.readString(path);
            SkillEntry entry = parseSkillContent(content, path);
            if (entry != null) {
                entry.setSource("external");
                skills.put(entry.getName(), entry);
                log.debug("加载外部 Skill: {} from {}", entry.getName(), path);
            }
        } catch (IOException e) {
            log.warn("读取 SKILL.md 失败: {}", path, e);
        }
    }

    private SkillEntry parseSkillContent(String content, Path path) {
        Matcher fmMatcher = FRONTMATTER_PATTERN.matcher(content);
        if (!fmMatcher.find()) {
            log.warn("SKILL.md 缺少 frontmatter: {}", path);
            return null;
        }
        String frontmatter = fmMatcher.group(1);

        Matcher nameMatcher = NAME_PATTERN.matcher(frontmatter);
        Matcher descMatcher = DESCRIPTION_PATTERN.matcher(frontmatter);

        if (!nameMatcher.find()) {
            log.warn("SKILL.md 缺少 name 字段: {}", path);
            return null;
        }

        String name        = nameMatcher.group(1).trim();
        String description = descMatcher.find() ? descMatcher.group(1).trim() : "No description";

        SkillEntry entry = new SkillEntry();
        entry.setName(name);
        entry.setDescription(description);
        entry.setFullContent(content);
        entry.setFilePath(path);
        entry.setContentLoaded(true);
        return entry;
    }

    // ── 启用 / 禁用 ────────────────────────────────────────────────────────────

    /**
     * 切换 Skill 的启用状态，立即生效，并持久化到 SettingsManager。
     */
    public void setSkillEnabled(String name, boolean enabled) {
        SkillEntry entry = skills.get(name);
        if (entry == null) {
            log.warn("[SkillRegistry] 找不到 Skill: {}", name);
            return;
        }
        entry.setEnabled(enabled);
        persistDisabledState();
        log.info("[SkillRegistry] Skill {} 已{}", name, enabled ? "启用" : "禁用");
    }

    /** 从 SettingsManager 读取 disabled 列表并应用到当前 skills */
    private void applyEnabledState() {
        String disabled = settingsManager.getString("skills-disabled", "");
        Set<String> disabledSet = Arrays.stream(disabled.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        skills.values().forEach(e -> e.setEnabled(!disabledSet.contains(e.getName())));
    }

    /** 将当前 disabled 集合写回 SettingsManager（触发 settings.json 持久化） */
    private void persistDisabledState() {
        String disabledStr = skills.values().stream()
                .filter(e -> !e.isEnabled())
                .map(SkillEntry::getName)
                .collect(Collectors.joining(","));
        settingsManager.saveAll(Map.of("skills-disabled", disabledStr));
    }

    // ── 删除外部 Skill ─────────────────────────────────────────────────────────

    /**
     * 删除外部 Skill：删除其目录 + 从注册表移除 + 更新 disabled 持久化。
     */
    public synchronized void deleteSkill(String name) throws IOException {
        if (builtinSkillNames.contains(name)) {
            throw new IllegalArgumentException("内置 Skill 不允许删除: " + name);
        }
        SkillEntry entry = skills.get(name);
        if (entry == null) {
            throw new IllegalArgumentException("Skill 不存在: " + name);
        }

        // 删除文件目录
        Path filePath = entry.getFilePath();
        if (filePath != null) {
            Path skillDir = filePath.getParent();
            if (skillDir != null && Files.exists(skillDir)) {
                Files.walk(skillDir)
                     .sorted(Comparator.reverseOrder())
                     .forEach(p -> {
                         try { Files.delete(p); }
                         catch (IOException ex) { log.warn("删除文件失败: {}", p); }
                     });
                log.info("[SkillRegistry] 已删除 Skill 目录: {}", skillDir);
            }
        }

        skills.remove(name);
        persistDisabledState(); // 顺便清理 disabled 列表中该 skill 的残留记录
        log.info("[SkillRegistry] Skill 已删除: {}", name);
    }

    // ── 对外查询 ───────────────────────────────────────────────────────────────

    /** 返回 skills-dir 路径（供 SkillController 写文件用） */
    public String getSkillsDir() { return skillsDir; }

    /** 是否是内置 Skill */
    public boolean isBuiltin(String name) { return builtinSkillNames.contains(name); }

    /**
     * 生成注入 System Prompt 的 Skills 列表（仅包含已启用的）
     */
    public String buildSkillsPromptSection() {
        List<SkillEntry> enabled = skills.values().stream()
                .filter(SkillEntry::isEnabled)
                .toList();
        if (enabled.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("<available_skills>\n");
        for (SkillEntry skill : enabled) {
            sb.append("  <skill>\n");
            sb.append("    <name>").append(skill.getName()).append("</name>\n");
            sb.append("    <description>").append(skill.getDescription()).append("</description>\n");
            sb.append("  </skill>\n");
        }
        sb.append("</available_skills>");
        return sb.toString();
    }

    /**
     * 获取指定 Skill 的完整内容（AI 决定使用后调用）。
     * 禁用的 Skill 返回空。
     */
    public Optional<String> getSkillContent(String name) {
        SkillEntry entry = skills.get(name);
        if (entry == null) {
            // 模糊匹配（仅匹配已启用的）
            entry = skills.values().stream()
                    .filter(SkillEntry::isEnabled)
                    .filter(s -> s.getName().toLowerCase().contains(name.toLowerCase()))
                    .findFirst().orElse(null);
        }
        if (entry == null || !entry.isEnabled()) return Optional.empty();
        return Optional.of(entry.getFullContent());
    }

    public Collection<SkillEntry> getAllSkills() { return skills.values(); }

    public boolean hasSkills() {
        return skills.values().stream().anyMatch(SkillEntry::isEnabled);
    }

    /**
     * 动态注册 Skill（运行时热加载，兼容旧接口）
     */
    public void registerSkill(String name, String description, String content) {
        SkillEntry entry = new SkillEntry();
        entry.setName(name);
        entry.setDescription(description);
        entry.setFullContent(content);
        entry.setContentLoaded(true);
        entry.setSource("external");
        skills.put(name, entry);
        log.info("动态注册 Skill: {}", name);
    }
}
