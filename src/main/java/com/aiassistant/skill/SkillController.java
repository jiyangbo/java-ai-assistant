package com.aiassistant.skill;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * Skill 管理 REST API
 * <p>
 * GET    /api/skills                  — 获取所有 Skill 列表（含 source / enabled / path）
 * POST   /api/skills/upload           — 上传 SKILL.md 或 .zip 包（含校验）
 * DELETE /api/skills/{name}           — 删除外部 Skill（内置不可删）
 * POST   /api/skills/{name}/enable    — 启用 / 禁用（body: {"enabled": true/false}）
 * POST   /api/skills/reload           — 手动触发热重载
 */
@Slf4j
@RestController
@RequestMapping("/api/skills")
@RequiredArgsConstructor
public class SkillController {

    private final SkillRegistry skillRegistry;

    // ── 校验常量 ──────────────────────────────────────────────────────────────
    private static final long    MAX_FILE_SIZE  = 10L * 1024 * 1024; // 10 MB
    private static final int     MAX_ZIP_ENTRIES = 100;
    private static final Pattern VALID_NAME     = Pattern.compile("^[a-zA-Z0-9_-]{2,50}$");
    private static final Pattern FRONTMATTER    = Pattern.compile("^---\\s*\\n(.*?)\\n---", Pattern.DOTALL);
    private static final Pattern NAME_FIELD     = Pattern.compile("^name:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern DESC_FIELD     = Pattern.compile("^description:\\s*['\"]?(.*?)['\"]?\\s*$", Pattern.MULTILINE);

    // ── API ───────────────────────────────────────────────────────────────────

    /** 获取所有 Skill 列表 */
    @GetMapping
    public List<Map<String, Object>> list() {
        return skillRegistry.getAllSkills().stream()
                .sorted(Comparator
                        .comparing((SkillEntry e) -> e.getSource().equals("builtin") ? 1 : 0)
                        .thenComparing(SkillEntry::getName))
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name",        e.getName());
                    m.put("description", e.getDescription());
                    m.put("source",      e.getSource());
                    m.put("enabled",     e.isEnabled());
                    m.put("path",        e.getFilePath() != null ? e.getFilePath().toString() : null);
                    return m;
                })
                .toList();
    }

    /** 上传 SKILL.md 或 .zip 包，包含完整校验 */
    @PostMapping("/upload")
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty())           return err("文件不能为空");
        if (file.getSize() > MAX_FILE_SIZE) return err("文件超过 10 MB 限制");

        String filename = Optional.ofNullable(file.getOriginalFilename()).orElse("").toLowerCase();
        if (!filename.endsWith(".md") && !filename.endsWith(".zip")) {
            return err("仅支持 .md 或 .zip 文件");
        }

        try {
            String              skillMd;
            Map<String, byte[]> extras = new LinkedHashMap<>();

            if (filename.endsWith(".zip")) {
                ZipResult zr = parseZip(file.getBytes());
                if (zr.error != null) return err(zr.error);
                skillMd = zr.skillMd;
                extras  = zr.extras;
            } else {
                skillMd = new String(file.getBytes(), StandardCharsets.UTF_8);
            }

            // 校验 SKILL.md 内容
            ValidationResult vr = validateSkillMd(skillMd);
            if (!vr.valid) return err(vr.error);

            // 内置 Skill 不允许覆盖
            if (skillRegistry.isBuiltin(vr.name)) {
                return err("'" + vr.name + "' 是内置 Skill，不允许覆盖");
            }

            // 写入 skills-dir/{name}/SKILL.md
            Path skillsDir = Path.of(skillRegistry.getSkillsDir());
            Path skillDir  = skillsDir.resolve(vr.name);
            Files.createDirectories(skillDir);
            Files.writeString(skillDir.resolve("SKILL.md"), skillMd, StandardCharsets.UTF_8);

            // 写入 ZIP 附带的其他文件（已做路径安全检查）
            for (Map.Entry<String, byte[]> entry : extras.entrySet()) {
                Path dest = skillDir.resolve(entry.getKey()).normalize();
                if (!dest.startsWith(skillDir)) continue; // 防路径穿越
                Files.createDirectories(dest.getParent());
                Files.write(dest, entry.getValue());
            }

            // 主动触发热重载（不依赖 WatchService 延迟）
            skillRegistry.reloadExternalSkills();
            log.info("[SkillController] 上传 Skill 成功: {}", vr.name);

            return ResponseEntity.ok(Map.of(
                    "name",    vr.name,
                    "message", "Skill \"" + vr.name + "\" 上传成功"));

        } catch (Exception e) {
            log.error("[SkillController] 上传失败", e);
            return err("上传失败: " + e.getMessage());
        }
    }

    /** 删除外部 Skill */
    @DeleteMapping("/{name}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable("name") String name) {
        if (skillRegistry.isBuiltin(name)) return err("内置 Skill 不允许删除");
        try {
            skillRegistry.deleteSkill(name);
            return ResponseEntity.ok(Map.of("name", name, "message", "Skill 已删除"));
        } catch (IllegalArgumentException e) {
            return err(e.getMessage());
        } catch (Exception e) {
            log.error("[SkillController] 删除失败: {}", name, e);
            return err("删除失败: " + e.getMessage());
        }
    }

    /** 启用 / 禁用 Skill（实时生效） */
    @PostMapping("/{name}/enable")
    public ResponseEntity<Map<String, Object>> setEnabled(
            @PathVariable("name") String name,
            @RequestBody Map<String, Object> body) {
        boolean enabled = Boolean.parseBoolean(String.valueOf(body.getOrDefault("enabled", "true")));
        skillRegistry.setSkillEnabled(name, enabled);
        return ResponseEntity.ok(Map.of("name", name, "enabled", enabled));
    }

    /** 手动触发外部 Skills 热重载 */
    @PostMapping("/reload")
    public ResponseEntity<Map<String, Object>> reload() {
        try {
            skillRegistry.reloadExternalSkills();
            long count = skillRegistry.getAllSkills().size();
            return ResponseEntity.ok(Map.of("count", count, "message", "重载完成，共 " + count + " 个 Skills"));
        } catch (Exception e) {
            log.error("[SkillController] 重载失败", e);
            return err("重载失败: " + e.getMessage());
        }
    }

    // ── 内部：ZIP 解析 ────────────────────────────────────────────────────────

    private record ZipResult(String error, String skillMd, Map<String, byte[]> extras) {
        static ZipResult fail(String e)                          { return new ZipResult(e, null, null); }
        static ZipResult ok(String md, Map<String, byte[]> ex)  { return new ZipResult(null, md, ex);  }
    }

    private ZipResult parseZip(byte[] data) throws IOException {
        String              skillMd    = null;
        String              rootPrefix = "";        // 如 "my-skill/" 或 ""
        Map<String, byte[]> extras     = new LinkedHashMap<>();
        int                 entryCount = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    return ZipResult.fail("ZIP 条目超过 " + MAX_ZIP_ENTRIES + " 个，请精简后重新上传");
                }

                String name = ze.getName().replace('\\', '/');

                // 路径安全检查
                if (name.contains("..")) {
                    return ZipResult.fail("ZIP 包含非法路径（路径穿越攻击）: " + name);
                }

                if (ze.isDirectory()) { zis.closeEntry(); continue; }

                byte[] bytes = zis.readAllBytes();
                zis.closeEntry();

                // 定位 SKILL.md（支持：根目录 或 一级子目录）
                if (skillMd == null && name.equals("SKILL.md")) {
                    skillMd    = new String(bytes, StandardCharsets.UTF_8);
                    rootPrefix = "";
                } else if (skillMd == null && name.matches("[^/]+/SKILL\\.md")) {
                    skillMd    = new String(bytes, StandardCharsets.UTF_8);
                    rootPrefix = name.substring(0, name.lastIndexOf('/') + 1);
                } else {
                    extras.put(name, bytes);
                }
            }
        }

        if (skillMd == null) {
            return ZipResult.fail("ZIP 中未找到 SKILL.md（应位于 ZIP 根目录或一级子目录）");
        }

        // 若 SKILL.md 在子目录，去掉 extras 中的路径前缀
        if (!rootPrefix.isEmpty()) {
            Map<String, byte[]> adjusted = new LinkedHashMap<>();
            final String prefix = rootPrefix;
            extras.forEach((k, v) -> {
                String rel = k.startsWith(prefix) ? k.substring(prefix.length()) : k;
                if (!rel.isBlank()) adjusted.put(rel, v);
            });
            extras = adjusted;
        }

        return ZipResult.ok(skillMd, extras);
    }

    // ── 内部：SKILL.md 内容校验 ───────────────────────────────────────────────

    private record ValidationResult(boolean valid, String error, String name) {
        static ValidationResult ok(String name)  { return new ValidationResult(true,  null,  name); }
        static ValidationResult fail(String err) { return new ValidationResult(false, err,   null); }
    }

    private ValidationResult validateSkillMd(String content) {
        if (content == null || content.isBlank()) {
            return ValidationResult.fail("SKILL.md 内容为空");
        }

        // 1. 必须有 frontmatter（--- ... ---）
        Matcher fm = FRONTMATTER.matcher(content);
        if (!fm.find()) {
            return ValidationResult.fail(
                    "缺少 frontmatter —— SKILL.md 必须以 YAML 块开头：\n---\nname: your-skill\ndescription: \"...\"\n---");
        }

        String frontmatter = fm.group(1);

        // 2. name 字段
        Matcher nm = NAME_FIELD.matcher(frontmatter);
        if (!nm.find()) {
            return ValidationResult.fail("frontmatter 缺少 'name' 字段");
        }
        String name = nm.group(1).trim();
        if (!VALID_NAME.matcher(name).matches()) {
            return ValidationResult.fail(
                    "name 格式无效：\"" + name + "\"\n仅允许字母、数字、下划线、连字符，长度 2-50");
        }

        // 3. description 字段（必须非空）
        Matcher dm = DESC_FIELD.matcher(frontmatter);
        if (!dm.find() || dm.group(1).isBlank()) {
            return ValidationResult.fail("frontmatter 缺少 'description' 字段（必须填写，AI 靠它判断何时使用该 Skill）");
        }

        // 4. 正文不能为空（frontmatter 之后至少有内容）
        String body = content.substring(fm.end()).trim();
        if (body.isBlank()) {
            return ValidationResult.fail("SKILL.md 缺少正文内容（frontmatter 后面没有任何说明）");
        }

        return ValidationResult.ok(name);
    }

    // ── 工具 ──────────────────────────────────────────────────────────────────

    private ResponseEntity<Map<String, Object>> err(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}
