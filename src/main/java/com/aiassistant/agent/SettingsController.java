package com.aiassistant.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 设置 REST API
 *   GET  /api/settings  — 获取所有配置
 *   POST /api/settings  — 保存配置（立即生效项无需重启）
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsManager settingsManager;

    @GetMapping("/settings")
    public ResponseEntity<Map<String, Object>> getSettings() {
        return ResponseEntity.ok(settingsManager.getAll());
    }

    @PostMapping("/settings")
    public ResponseEntity<Map<String, Object>> saveSettings(@RequestBody Map<String, Object> body) {
        settingsManager.saveAll(body);
        return ResponseEntity.ok(settingsManager.getAll());
    }
}