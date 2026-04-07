package com.aiassistant.tool;

import com.aiassistant.memory.MemoryManager;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 持久化记忆工具 —— AI 可跨会话存取知识、用户偏好、任务结果
 */
@Component
@RequiredArgsConstructor
public class MemoryTool {

    private final MemoryManager memoryManager;

    @Tool(description = """
            Save a memory entry that persists across sessions.
            Use this to remember user preferences, important facts, task results, or any knowledge
            that should be retained for future conversations.
            The key should be descriptive (e.g. "user_preferences", "project_context", "db_schema").
            Tags are optional comma-separated labels for organization.
            """)
    public String saveMemory(
            @ToolParam(description = "Memory key (unique identifier, snake_case recommended)") String key,
            @ToolParam(description = "Content to remember") String content,
            @ToolParam(description = "Comma-separated tags for organization (optional)", required = false)
            String tags
    ) {
        List<String> tagList = (tags != null && !tags.isBlank())
                ? Arrays.stream(tags.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()
                : List.of();
        memoryManager.save(key, content, tagList);
        return "Memory saved: " + key;
    }

    @Tool(description = """
            Recall a specific memory by key. Returns the full content of the memory entry.
            Use listMemories() first if you don't know the exact key.
            """)
    public String recallMemory(
            @ToolParam(description = "Memory key to retrieve") String key
    ) {
        return memoryManager.recall(key)
                .map(e -> String.format("**%s** (updated: %s)\n\n%s\n\nTags: %s",
                        e.key, e.updatedAt, e.content,
                        e.tags.isEmpty() ? "(none)" : String.join(", ", e.tags)))
                .orElse("Memory not found: " + key);
    }

    @Tool(description = """
            List all saved memory keys with a short preview of each entry.
            Use this to discover what memories are available before recalling specific ones.
            """)
    public String listMemories() {
        List<String> keys = memoryManager.listKeys();
        if (keys.isEmpty()) return "No memories saved yet.";
        StringBuilder sb = new StringBuilder("Saved memories (" + keys.size() + " total):\n\n");
        for (String key : keys) {
            memoryManager.recall(key).ifPresent(e -> {
                String preview = e.content.length() > 100
                        ? e.content.substring(0, 100) + "…" : e.content;
                sb.append("- **").append(key).append("**");
                if (!e.tags.isEmpty()) sb.append(" [").append(String.join(", ", e.tags)).append("]");
                sb.append(": ").append(preview).append("\n");
            });
        }
        return sb.toString();
    }

    @Tool(description = """
            Search memories by keyword. Searches across key names, content, and tags.
            Returns all matching entries with full content.
            """)
    public String searchMemory(
            @ToolParam(description = "Search keyword") String query
    ) {
        List<MemoryManager.MemoryEntry> results = memoryManager.search(query);
        if (results.isEmpty()) return "No memories found matching: " + query;
        return results.stream()
                .map(e -> "**" + e.key + "** (updated: " + e.updatedAt + ")\n" + e.content)
                .collect(Collectors.joining("\n\n---\n\n"));
    }

    @Tool(description = "Delete a memory entry by key.")
    public String deleteMemory(
            @ToolParam(description = "Memory key to delete") String key
    ) {
        boolean deleted = memoryManager.delete(key);
        return deleted ? "Memory deleted: " + key : "Memory not found: " + key;
    }
}