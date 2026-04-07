package com.aiassistant.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import java.awt.*;
import java.io.File;
import java.net.URI;
import java.util.List;

/**
 * 应用启动后自动打开浏览器
 *
 * 按优先级依次尝试：Chrome → Firefox → Edge → 360
 * 全部找不到时降级到系统默认浏览器（Desktop API）。
 * 可通过 A.auto-open-browser=false 关闭。
 */
@Slf4j
@Component
public class BrowserLauncher implements ApplicationListener<ApplicationReadyEvent> {

    @Value("${server.port:8080}")
    private int port;

    @Value("${A.auto-open-browser:true}")
    private boolean autoOpen;

    /** 各浏览器候选路径，按 Chrome → Firefox → Edge → 360 顺序 */
    private static final List<String> BROWSER_PATHS = List.of(
            // ── Chrome ──────────────────────────────────────────
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            System.getProperty("user.home") + "\\AppData\\Local\\Google\\Chrome\\Application\\chrome.exe",
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
            "google-chrome",
            "google-chrome-stable",

            // ── Firefox ─────────────────────────────────────────
            "C:\\Program Files\\Mozilla Firefox\\firefox.exe",
            "C:\\Program Files (x86)\\Mozilla Firefox\\firefox.exe",
            "/Applications/Firefox.app/Contents/MacOS/firefox",
            "firefox",

            // ── Edge ────────────────────────────────────────────
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
            System.getProperty("user.home") + "\\AppData\\Local\\Microsoft\\Edge\\Application\\msedge.exe",
            "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            "microsoft-edge",

            // ── 360 安全浏览器 / 极速浏览器 ──────────────────────
            "C:\\Program Files (x86)\\360se6\\Application\\360se.exe",
            "C:\\Program Files\\360se6\\Application\\360se.exe",
            System.getProperty("user.home") + "\\AppData\\Local\\360se6\\Application\\360se.exe",
            "C:\\Program Files (x86)\\360\\360se6\\Application\\360se.exe",
            // 360极速浏览器
            "C:\\Program Files (x86)\\360ChromeX\\Chrome\\Application\\360chrome.exe",
            "C:\\Program Files\\360ChromeX\\Chrome\\Application\\360chrome.exe"
    );

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        if (!autoOpen) return;
        String url = "http://localhost:" + port;
        // 在独立线程中打开，不阻塞 Spring 启动流程
        Thread.ofVirtual().name("browser-launcher").start(() -> {
            try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            open(url);
        });
    }

    private void open(String url) {
        // 1. 按优先级逐一尝试已知路径
        for (String path : BROWSER_PATHS) {
            if (tryLaunch(path, url)) return;
        }

        // 2. 降级：java.awt.Desktop（打开系统默认浏览器）
        if (Desktop.isDesktopSupported()) {
            try {
                Desktop.getDesktop().browse(URI.create(url));
                log.info("已用系统默认浏览器打开: {}", url);
                return;
            } catch (Exception e) {
                log.warn("Desktop.browse 失败: {}", e.getMessage());
            }
        }

        // 3. 最后兜底：OS 命令
        tryOsCommand(url);
    }

    /**
     * 尝试启动指定浏览器路径，成功返回 true
     */
    private boolean tryLaunch(String path, String url) {
        // 绝对路径：检查文件是否存在
        if (path.contains("\\") || path.contains("/Applications/")) {
            File f = new File(path);
            if (!f.exists()) return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(path, url);
            pb.inheritIO();
            pb.start();
            log.info("已用浏览器打开: {} -> {}", path, url);
            return true;
        } catch (Exception e) {
            return false; // 文件不存在或无权限，继续尝试下一个
        }
    }

    /**
     * 操作系统命令兜底
     */
    private void tryOsCommand(String url) {
        String os = System.getProperty("os.name").toLowerCase();
        try {
            if (os.contains("win")) {
                Runtime.getRuntime().exec(new String[]{"cmd", "/c", "start", url});
            } else if (os.contains("mac")) {
                Runtime.getRuntime().exec(new String[]{"open", url});
            } else {
                Runtime.getRuntime().exec(new String[]{"xdg-open", url});
            }
            log.info("已用系统命令打开浏览器: {}", url);
        } catch (Exception e) {
            log.warn("无法自动打开浏览器，请手动访问: {}", url);
        }
    }
}