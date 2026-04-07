package com.aiassistant.skill;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Skill 热重载监听器
 *
 * 使用 Java WatchService 监听 skills-dir 目录，
 * 检测到 SKILL.md 创建、修改、删除时自动刷新 SkillRegistry，无需重启服务。
 *
 * 只监听外部 skills-dir（用户自定义 Skills），内置 Skills 在 jar 内，不需要热重载。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SkillWatcher {

    private final SkillRegistry skillRegistry;

    @Value("${A.skills-dir:${user.home}/.ai-assistant/skills}")
    private String skillsDir;

    private WatchService watchService;
    private ExecutorService executor;
    private volatile boolean running = false;

    @PostConstruct
    public void start() {
        Path dir = Paths.get(skillsDir);
        if (!Files.exists(dir)) {
            log.info("Skills 目录不存在，跳过 Watcher: {}", dir);
            return;
        }

        try {
            watchService = FileSystems.getDefault().newWatchService();
            registerAll(dir);
            running = true;
            executor = Executors.newVirtualThreadPerTaskExecutor();
            executor.submit(this::watchLoop);
            log.info("Skill 热重载已启动，监听: {}", dir);
        } catch (IOException e) {
            log.warn("Skill Watcher 启动失败: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void stop() {
        running = false;
        try {
            if (watchService != null) watchService.close();
        } catch (IOException ignored) {}
        if (executor != null) executor.shutdownNow();
        log.info("Skill 热重载已停止");
    }

    /**
     * 递归注册目录及所有子目录到 WatchService
     */
    private void registerAll(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                dir.register(watchService,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 事件循环：阻塞等待文件系统事件
     */
    private void watchLoop() {
        while (running) {
            WatchKey key;
            try {
                key = watchService.take(); // 阻塞等待事件
            } catch (InterruptedException | ClosedWatchServiceException e) {
                break;
            }

            boolean needsReload = false;
            for (WatchEvent<?> event : key.pollEvents()) {
                WatchEvent.Kind<?> kind = event.kind();
                if (kind == StandardWatchEventKinds.OVERFLOW) continue;

                @SuppressWarnings("unchecked")
                Path changed = ((WatchEvent<Path>) event).context();
                Path fullPath = ((Path) key.watchable()).resolve(changed);

                // 只关心 SKILL.md 文件或新目录
                if (changed.toString().equals("SKILL.md")) {
                    log.info("检测到 Skill 文件变更 [{}]: {}", kind.name(), fullPath);
                    needsReload = true;
                } else if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(fullPath)) {
                    // 新增子目录时也要注册监听
                    try {
                        registerAll(fullPath);
                    } catch (IOException e) {
                        log.warn("注册新目录失败: {}", fullPath);
                    }
                }
            }

            if (needsReload) {
                reloadSkills();
            }

            boolean valid = key.reset();
            if (!valid) {
                log.warn("WatchKey 失效，停止监听");
                break;
            }
        }
    }

    /**
     * 触发 SkillRegistry 全量重新扫描外部 Skills 目录
     */
    private void reloadSkills() {
        try {
            log.info("重新加载 Skills...");
            skillRegistry.reloadExternalSkills();
            log.info("Skills 热重载完成，当前共 {} 个 Skills", skillRegistry.getAllSkills().size());
        } catch (Exception e) {
            log.error("Skills 热重载失败", e);
        }
    }
}