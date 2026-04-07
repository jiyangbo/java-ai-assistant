package com.aiassistant.mcp;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * MCP 管理 REST API
 * <p>
 * GET    /api/mcp/servers              — 获取所有 MCP 服务器配置（含运行时状态）
 * POST   /api/mcp/servers              — 新增 MCP 服务器
 * PUT    /api/mcp/servers/{id}         — 更新 MCP 服务器
 * DELETE /api/mcp/servers/{id}         — 删除 MCP 服务器
 * POST   /api/mcp/servers/{id}/enable  — 启用/禁用（body: {"enabled": true/false}）
 * POST   /api/mcp/servers/{id}/test    — 测试连接并返回工具列表
 * POST   /api/mcp/servers/{id}/reconnect — 手动重连
 * GET    /api/mcp/servers/{id}/tools   — 获取已缓存的工具列表
 */
@RestController
@RequestMapping("/api/mcp")
@RequiredArgsConstructor
public class McpController {

    private final McpRegistryManager registry;

    @GetMapping("/servers")
    public ResponseEntity<List<Map<String, Object>>> listServers() {
        return ResponseEntity.ok(registry.getAllWithStatus());
    }

    @PostMapping("/servers")
    public ResponseEntity<McpServerEntry> addServer(@RequestBody McpServerEntry entry) {
        return ResponseEntity.ok(registry.add(entry));
    }

    @PutMapping("/servers/{id}")
    public ResponseEntity<McpServerEntry> updateServer(
            @PathVariable("id") String id,
            @RequestBody McpServerEntry entry) {
        return ResponseEntity.ok(registry.update(id, entry));
    }

    @DeleteMapping("/servers/{id}")
    public ResponseEntity<Void> deleteServer(@PathVariable("id") String id) {
        registry.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/servers/{id}/enable")
    public ResponseEntity<McpServerEntry> setEnabled(
            @PathVariable("id") String id,
            @RequestBody Map<String, Object> body) {
        boolean enabled = Boolean.parseBoolean(String.valueOf(body.getOrDefault("enabled", "true")));
        return ResponseEntity.ok(registry.setEnabled(id, enabled));
    }

    @PostMapping("/servers/{id}/test")
    public ResponseEntity<Map<String, Object>> testConnection(@PathVariable("id") String id) {
        return ResponseEntity.ok(registry.testConnection(id));
    }

    @PostMapping("/servers/{id}/reconnect")
    public ResponseEntity<Map<String, Object>> reconnect(@PathVariable("id") String id) {
        return ResponseEntity.ok(registry.reconnect(id));
    }

    @GetMapping("/servers/{id}/tools")
    public ResponseEntity<List<Map<String, Object>>> getTools(@PathVariable("id") String id) {
        return ResponseEntity.ok(registry.getCachedTools(id));
    }

    /** 原始 SSE 诊断：直接读取 SSE 流事件 + POST 响应体，帮助排查协议兼容问题 */
    @PostMapping("/servers/{id}/diagnose")
    public ResponseEntity<Map<String, Object>> diagnose(@PathVariable("id") String id) {
        return ResponseEntity.ok(registry.diagnose(id));
    }
}
