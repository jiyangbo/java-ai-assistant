package com.aiassistant.memory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

/**
 * 文件型记忆管理器
 *
 * 结构：memory-dir/{key}.json
 * 每条记忆是一个 JSON 文件，包含 key/content/tags/createdAt/updatedAt。
 * 支持 save / recall / list / search（简单文本匹配）。
 */
@Slf4j
@Service
public class MemoryManager {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Value("${A.memory-dir:${user.home}/.ai-assistant/memory}")
    private String memoryDir;

    // ── 写入记忆 ──────────────────────────────────────────────

    public void save(String key, String content, List<String> tags) {
        ensureDir();
        Path file = memoryPath(key);
        MemoryEntry entry;

        // 如果已存在则更新，否则新建
        if (Files.exists(file)) {
            entry = load(file);
            entry.content = content;
            entry.tags = tags != null ? tags : entry.tags;
            entry.updatedAt = now();
        } else {
            entry = new MemoryEntry();
            entry.key = key;
            entry.content = content;
            entry.tags = tags != null ? tags : List.of();
            entry.createdAt = now();
            entry.updatedAt = entry.createdAt;
        }

        try {
            MAPPER.writeValue(file.toFile(), entry);
            log.info("记忆已保存: {}", key);
        } catch (IOException e) {
            log.error("记忆保存失败: {}", key, e);
        }
    }

    // ── 读取记忆 ──────────────────────────────────────────────

    public Optional<MemoryEntry> recall(String key) {
        Path file = memoryPath(key);
        if (!Files.exists(file)) return Optional.empty();
        return Optional.of(load(file));
    }

    // ── 列出所有 key ──────────────────────────────────────────

    public List<String> listKeys() {
        ensureDir();
        try (Stream<Path> files = Files.list(Paths.get(memoryDir))) {
            return files
                    .filter(p -> p.toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString().replace(".json", ""))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    // ── 简单文本搜索 ──────────────────────────────────────────

    public List<MemoryEntry> search(String query) {
        ensureDir();
        String lower = query.toLowerCase();
        List<MemoryEntry> results = new ArrayList<>();
        try (Stream<Path> files = Files.list(Paths.get(memoryDir))) {
            files.filter(p -> p.toString().endsWith(".json"))
                 .forEach(p -> {
                     MemoryEntry e = load(p);
                     if (e.key.toLowerCase().contains(lower)
                             || e.content.toLowerCase().contains(lower)
                             || e.tags.stream().anyMatch(t -> t.toLowerCase().contains(lower))) {
                         results.add(e);
                     }
                 });
        } catch (IOException ignored) {}
        return results;
    }

    // ── 删除记忆 ──────────────────────────────────────────────

    public boolean delete(String key) {
        try {
            return Files.deleteIfExists(memoryPath(key));
        } catch (IOException e) {
            return false;
        }
    }

    // ── 构建注入 system prompt 的摘要 ─────────────────────────

    public String buildMemorySummary() {
        List<String> keys = listKeys();
        if (keys.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("## Persistent Memory\n");
        sb.append("The following memories are available (use `recall_memory(key)` for full content):\n");
        for (String key : keys) {
            recall(key).ifPresent(e -> {
                String preview = e.content.length() > 80
                        ? e.content.substring(0, 80) + "…"
                        : e.content;
                sb.append("- **").append(key).append("**: ").append(preview).append("\n");
            });
        }
        return sb.toString();
    }

    // ── 内部工具 ──────────────────────────────────────────────

    private Path memoryPath(String key) {
        String safe = key.replaceAll("[^a-zA-Z0-9_\\-\\u4e00-\\u9fff]", "_");
        return Paths.get(memoryDir, safe + ".json");
    }

    private void ensureDir() {
        try {
            Files.createDirectories(Paths.get(memoryDir));
        } catch (IOException ignored) {}
    }

    private MemoryEntry load(Path file) {
        try {
            return MAPPER.readValue(file.toFile(), MemoryEntry.class);
        } catch (IOException e) {
            MemoryEntry fallback = new MemoryEntry();
            fallback.key = file.getFileName().toString().replace(".json", "");
            fallback.content = "(read error: " + e.getMessage() + ")";
            fallback.tags = List.of();
            return fallback;
        }
    }

    private static String now() {
        return LocalDateTime.now().format(FMT);
    }

    // ── DTO ───────────────────────────────────────────────────

    public static class MemoryEntry {
        public String key;
        public String content;
        public List<String> tags = new ArrayList<>();
        public String createdAt;
        public String updatedAt;
    }
}