package com.aiassistant.agent;

import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件 Token 注册表 —— 将服务器本地路径映射为安全的短 Token
 *
 * 解决问题：工具生成文件后，不在 URL 中暴露绝对路径，
 * 而是注册一个 UUID token，前端通过 /api/file/{token} 访问。
 */
@Component
public class FileRegistry {

    private final ConcurrentHashMap<String, Path> registry = new ConcurrentHashMap<>();

    /** 注册文件路径，返回 token */
    public String register(Path path) {
        String token = UUID.randomUUID().toString().replace("-", "");
        registry.put(token, path);
        return token;
    }

    /** 根据 token 查找文件路径 */
    public Optional<Path> resolve(String token) {
        return Optional.ofNullable(registry.get(token));
    }
}
