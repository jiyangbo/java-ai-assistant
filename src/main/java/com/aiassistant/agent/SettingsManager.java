package com.aiassistant.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行时设置管理器 —— 支持持久化和热更新
 *
 * 优先级：settings.json（用户保存）> application.yml 默认值
 * 设置文件存储在 {workspace-dir}/settings.json
 *
 * 分为两类：
 *   - 立即生效：react-mode、confirm-dangerous-tools、dangerous-tools、allow-shell-exec、search keys
 *   - 需重启：model-provider、api-key、base-url、model、路径配置
 */
@Slf4j
@Component
public class SettingsManager {

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    // 默认值（从 application.yml 读取）
    @Value("${A.model-provider:qwen}")                                   private String defModelProvider;
    @Value("${spring.ai.openai.api-key:}")                               private String defApiKey;
    @Value("${spring.ai.openai.base-url:}")                              private String defBaseUrl;
    @Value("${spring.ai.openai.chat.options.model:qwen3.5-plus}")        private String defModel;
    @Value("${spring.ai.anthropic.api-key:}")                            private String defAnthropicKey;
    @Value("${spring.ai.anthropic.chat.options.model:claude-opus-4-6}")  private String defAnthropicModel;
    @Value("${A.react-mode:false}")                                       private boolean defReactMode;
    @Value("${A.confirm-dangerous-tools:false}")                         private boolean defConfirmDangerous;
    @Value("${A.dangerous-tools:exec,writeFile,gitRun,deleteMemory,queryDatabase}") private String defDangerousTools;
    @Value("${A.allow-shell-exec:true}")                                 private boolean defAllowShellExec;
    @Value("${A.session-history-limit:20}")                              private int defHistoryLimit;
    @Value("${A.search.bocha-api-key:}")                                 private String defBochaKey;
    @Value("${A.search.metaso-api-key:}")                                private String defMetasoKey;
    @Value("${A.skills-dir:${user.home}/.ai-assistant/skills}")          private String defSkillsDir;
    @Value("${A.memory-dir:${user.home}/.ai-assistant/memory}")          private String defMemoryDir;
    @Value("${A.confirmation-timeout-seconds:60}")                       private int defConfirmTimeout;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Map<String, Object> live = new ConcurrentHashMap<>();
    private Path settingsFile;

    @PostConstruct
    public void init() {
        settingsFile = Paths.get(workspaceDir, "settings.json");

        // 写入 application.yml 默认值
        live.put("model-provider",            defModelProvider);
        live.put("openai-api-key",            defApiKey);
        live.put("openai-base-url",           defBaseUrl);
        live.put("openai-model",              defModel);
        live.put("anthropic-api-key",         defAnthropicKey);
        live.put("anthropic-model",           defAnthropicModel);
        live.put("react-mode",                defReactMode);
        live.put("confirm-dangerous-tools",   defConfirmDangerous);
        live.put("dangerous-tools",           defDangerousTools);
        live.put("allow-shell-exec",          defAllowShellExec);
        live.put("session-history-limit",     defHistoryLimit);
        live.put("bocha-api-key",             defBochaKey);
        live.put("metaso-api-key",            defMetasoKey);
        live.put("skills-dir",               defSkillsDir);
        live.put("memory-dir",               defMemoryDir);
        live.put("confirmation-timeout-seconds", defConfirmTimeout);

        // 用持久化文件覆盖默认值
        if (Files.exists(settingsFile)) {
            try {
                Map<String, Object> saved = MAPPER.readValue(settingsFile.toFile(),
                        new TypeReference<>() {});
                live.putAll(saved);
                log.info("[SettingsManager] 已加载持久化配置: {}", settingsFile);
            } catch (Exception e) {
                log.warn("[SettingsManager] 读取配置文件失败: {}", e.getMessage());
            }
        }
        log.info("[SettingsManager] 初始化完成，配置项: {}", live.size());
    }

    public Map<String, Object> getAll() {
        return new LinkedHashMap<>(live);
    }

    public void saveAll(Map<String, Object> updates) {
        live.putAll(updates);
        try {
            Files.createDirectories(settingsFile.getParent());
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(settingsFile.toFile(), live);
            log.info("[SettingsManager] 配置已保存到: {}", settingsFile);
        } catch (Exception e) {
            log.error("[SettingsManager] 配置保存失败: {}", e.getMessage());
            throw new RuntimeException("配置保存失败: " + e.getMessage());
        }
    }

    public String getString(String key, String defaultValue) {
        Object v = live.get(key);
        return v != null ? v.toString() : defaultValue;
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        Object v = live.get(key);
        if (v == null) return defaultValue;
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(v.toString());
    }

    public int getInt(String key, int defaultValue) {
        Object v = live.get(key);
        if (v == null) return defaultValue;
        if (v instanceof Number n) return n.intValue();
        try { return Integer.parseInt(v.toString()); } catch (Exception e) { return defaultValue; }
    }
}