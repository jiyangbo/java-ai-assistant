package com.aiassistant.mcp;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * MCP 服务器配置条目
 * 持久化存储在 {workspace-dir}/mcp-servers.json
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class McpServerEntry {

    /** 唯一标识（UUID） */
    private String id;

    /** 用户自定义名称 */
    private String name;

    /** 连接类型：sse | stdio */
    private String type = "sse";

    /** SSE 类型：服务器 URL（含 /sse 路径），例如 http://localhost:3001/sse */
    private String url;

    /** stdio 类型：可执行命令 */
    private String command;

    /** stdio 类型：命令参数 */
    private List<String> args;

    /** 是否启用 */
    private boolean enabled = true;

    /** 备注描述 */
    private String description;

    /**
     * 自定义请求头，应用于所有 HTTP 请求（SSE 连接和 POST 消息）。
     * 值支持环境变量占位符，如 ${DASHSCOPE_API_KEY}，运行时自动替换。
     * 示例：{"Authorization": "Bearer ${DASHSCOPE_API_KEY}"}
     */
    private Map<String, String> headers;
}
